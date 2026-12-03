package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import br.com.wdc.framework.domain.exception.AccessDeniedException;
import br.com.wdc.framework.domain.exception.TransactionConflictException;
import br.com.wdc.framework.domain.transaction.TransactionSystemException;
import br.com.wdc.framework.domain.transaction.UnknownTransactionException;
import br.com.wdc.framework.persistence.transaction.JtaTransactionManager;
import br.com.wdc.framework.persistence.transaction.RemoteTransactionCoordinatorImpl;
import br.com.wdc.framework.persistence.transaction.RemoteTransactionOptions;
import br.com.wdc.framework.persistence.transaction.TransactionScope;
import br.com.wdc.framework.persistence.transaction.TransactionServiceImpl;

/**
 * The {@link RemoteTransactionCoordinatorImpl} and the {@link TransactionServiceImpl} in JDBC mode: what happens when a
 * request is using the transaction, when a call inside it failed, and when nobody comes back to it.
 */
public class RemoteTransactionCoordinatorTest {

    private static JdbcDataSource dataSource;
    private static TransactionServiceImpl service;
    private RemoteTransactionCoordinatorImpl coordinator;

    @BeforeClass
    public static void setUpClass() throws Exception {
        JtaTransactionManager.BEAN.set(null);
        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:rtx-jdbc;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        try (var conn = dataSource.getConnection(); var st = conn.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS RTX (id INT PRIMARY KEY)");
        }
        service = new TransactionServiceImpl(() -> dataSource);
    }

    @AfterClass
    public static void tearDownClass() throws Exception {
        try (var conn = dataSource.getConnection(); var st = conn.createStatement()) {
            st.execute("DROP TABLE RTX");
        }
    }

    @Before
    public void setUp() throws Exception {
        coordinator = new RemoteTransactionCoordinatorImpl(() -> dataSource);
        try (var conn = dataSource.getConnection(); var st = conn.createStatement()) {
            st.execute("DELETE FROM RTX");
        }
    }

    // :: in use by a request

    @Test
    public void aSecondRequestAtOnce_isAConflict() {
        var txId = coordinator.begin(UUID.randomUUID().toString(), "o");
        coordinator.resume(txId, "o");
        try {
            var error = onThread(() -> coordinator.resume(txId, "o"));
            assertTrue("expected a conflict, got " + error, error instanceof TransactionConflictException);
        } finally {
            coordinator.suspend(txId);
            coordinator.rollback(txId, "o");
        }
    }

    @Test
    public void aCommitWhileARequestUsesTheTransaction_isAConflict() {
        var txId = coordinator.begin(UUID.randomUUID().toString(), "o");
        coordinator.resume(txId, "o");
        try {
            insert(1);
            var error = onThread(() -> coordinator.commit(txId, "o"));
            assertTrue("expected a conflict, got " + error, error instanceof TransactionConflictException);
            insert(2); // the request goes on, on its connection
        } finally {
            coordinator.suspend(txId);
        }
        coordinator.commit(txId, "o");
        assertEquals(2, count());
    }

    /**
     * A rollback while a request uses the transaction (the client gave up on it) counts at once, but the connection
     * closes only when the request lets go of it: not under its running statement.
     */
    @Test
    public void aRollbackWhileARequestUsesTheTransaction_closesItWhenTheRequestLetsGo() {
        var txId = coordinator.begin(UUID.randomUUID().toString(), "o");
        coordinator.resume(txId, "o");
        insert(1);

        assertNull("the rollback is accepted", onThread(() -> coordinator.rollback(txId, "o")));
        assertEquals("rolledback", coordinator.status(txId, "o"));
        assertNull("no other request joins it",
                onThread(() -> assertThrows(UnknownTransactionException.class, () -> coordinator.resume(txId, "o"))));

        insert(2); // the running request still has its connection
        coordinator.suspend(txId);

        assertNull("the thread lets go of the transaction", TransactionScope.current());
        assertEquals("rolled back", 0, count());
        assertEquals(0, coordinator.stats().openNow());
        assertFalse("its owner has none open", coordinator.hasOpenTransactionForOwner("o"));
    }

    // :: owners

    /** Each owner's open transactions are counted as they open and finish: what the guard and the cap read. */
    @Test
    public void anOwnersOpenTransactions_areCountedUpAndDown() {
        var limited = new RemoteTransactionCoordinatorImpl(() -> dataSource, RemoteTransactionOptions.defaults()
                .withMaxOpenPerOwner(2));
        var first = limited.begin(UUID.randomUUID().toString(), "o");
        var second = limited.begin(UUID.randomUUID().toString(), "o");
        assertTrue(limited.hasOpenTransactionForOwner("o"));
        assertFalse(limited.hasOpenTransactionForOwner("someone else"));

        limited.commit(first, "o");
        assertTrue("one still open", limited.hasOpenTransactionForOwner("o"));
        var third = limited.begin(UUID.randomUUID().toString(), "o"); // back under the cap
        limited.rollback(second, "o");
        limited.commit(third, "o");
        assertFalse(limited.hasOpenTransactionForOwner("o"));
    }

    @Test
    public void anotherOwner_neitherReadsNorFinishesATransaction() {
        var txId = coordinator.begin(UUID.randomUUID().toString(), "o");
        assertThrows(AccessDeniedException.class, () -> coordinator.status(txId, "other"));
        assertThrows(AccessDeniedException.class, () -> coordinator.commit(txId, "other"));
        assertThrows(AccessDeniedException.class, () -> coordinator.rollback(txId, "other"));
        assertEquals("open", coordinator.status(txId, "o"));

        coordinator.commit(txId, "o");
        assertThrows("a retry of the finished one either", AccessDeniedException.class,
                () -> coordinator.commit(txId, "other"));
        assertThrows(AccessDeniedException.class, () -> coordinator.status(txId, "other"));
    }

    /**
     * A rollback of an id never begun is recorded (a begin arriving after it is refused) — up to a bound: past it, such
     * rollbacks record nothing and answer the id as unknown, so no one fills the memory with ids nobody will begin.
     */
    @Test
    public void rollbacksOfIdsNeverBegun_recordUpToABound() {
        var bounded = new RemoteTransactionCoordinatorImpl(() -> dataSource, new RemoteTransactionOptions(
                RemoteTransactionCoordinatorImpl.DEFAULT_IDLE_TIMEOUT_MS,
                RemoteTransactionCoordinatorImpl.DEFAULT_MAX_LIFETIME_MS,
                RemoteTransactionCoordinatorImpl.DEFAULT_OUTCOME_RETENTION_MS,
                RemoteTransactionCoordinatorImpl.DEFAULT_MAX_OPEN,
                RemoteTransactionCoordinatorImpl.DEFAULT_MAX_OPEN_PER_OWNER,
                RemoteTransactionCoordinatorImpl.DEFAULT_REAP_INTERVAL_MS,
                RemoteTransactionCoordinatorImpl.DEFAULT_MAX_OPEN_PER_PRINCIPAL,
                RemoteTransactionCoordinatorImpl.DEFAULT_MAX_QUEUED_PER_PRINCIPAL,
                RemoteTransactionCoordinatorImpl.DEFAULT_QUEUE_WAIT_MS,
                RemoteTransactionCoordinatorImpl.DEFAULT_MAX_NESTED_PER_TRANSACTION, 3));
        for (int i = 0; i < 3; i++) {
            bounded.rollback(UUID.randomUUID()
                    .toString(), "o");
        }
        assertThrows(UnknownTransactionException.class, () -> bounded.rollback(UUID.randomUUID()
                .toString(), "o"));
        assertEquals(3, bounded.stats()
                .retainedOutcomes());
    }

    /** A coordinator with this bound on the rollbacks of ids never begun, and this idle timeout. */
    private static RemoteTransactionCoordinatorImpl coordinator(int maxNeverBegun, long idleMs,
            java.util.function.Supplier<javax.sql.DataSource> source) {
        return new RemoteTransactionCoordinatorImpl(source, new RemoteTransactionOptions(idleMs,
                RemoteTransactionCoordinatorImpl.DEFAULT_MAX_LIFETIME_MS,
                RemoteTransactionCoordinatorImpl.DEFAULT_OUTCOME_RETENTION_MS,
                RemoteTransactionCoordinatorImpl.DEFAULT_MAX_OPEN,
                RemoteTransactionCoordinatorImpl.DEFAULT_MAX_OPEN_PER_OWNER,
                RemoteTransactionCoordinatorImpl.DEFAULT_REAP_INTERVAL_MS,
                RemoteTransactionCoordinatorImpl.DEFAULT_MAX_OPEN_PER_PRINCIPAL,
                RemoteTransactionCoordinatorImpl.DEFAULT_MAX_QUEUED_PER_PRINCIPAL,
                RemoteTransactionCoordinatorImpl.DEFAULT_QUEUE_WAIT_MS,
                RemoteTransactionCoordinatorImpl.DEFAULT_MAX_NESTED_PER_TRANSACTION, maxNeverBegun));
    }

    /**
     * The bound counts the rollbacks of ids never begun only: the outcomes of transactions that ran — however many
     * finished lately — do not keep a client that lost a begin's answer from having its id recorded.
     */
    @Test
    public void theBoundCountsOnlyTheIdsNeverBegun() {
        var bounded = coordinator(3, RemoteTransactionCoordinatorImpl.DEFAULT_IDLE_TIMEOUT_MS, () -> dataSource);
        for (int i = 0; i < 5; i++) {
            var txId = bounded.begin(UUID.randomUUID()
                    .toString(), "o");
            bounded.commit(txId, "o");
        }

        var lost = UUID.randomUUID()
                .toString();
        bounded.rollback(lost, "o");
        assertEquals("recorded", "rolledback", bounded.status(lost, "o"));
        assertThrows("a begin arriving late is refused", TransactionConflictException.class, () -> bounded.begin(lost,
                "o"));
    }

    /** A transaction beside another (requiresNew) has none beside it: a user cannot chain them to hold the pool. */
    @Test
    public void aTransactionBesideAnother_hasNoneBesideIt() {
        var outer = coordinator.begin(UUID.randomUUID()
                .toString(), "o", "user:1", null);
        var beside = coordinator.begin(UUID.randomUUID()
                .toString(), "o", "user:1", outer);

        assertThrows(TransactionConflictException.class, () -> coordinator.begin(UUID.randomUUID()
                .toString(), "o", "user:1", beside));

        coordinator.rollback(beside, "o");
        coordinator.rollback(outer, "o");
        assertEquals(0, coordinator.stats()
                .openNow());
    }

    /**
     * The outer transaction waits for the one beside it, however long that runs: it is not idle then, nor right after —
     * its idle time starts when the one beside it ends.
     */
    @Test
    public void theOuterTransaction_isNotIdleRightAfterTheOneBesideItEnds() throws Exception {
        var shortIdle = coordinator(10, 300, () -> dataSource);
        var outer = shortIdle.begin(UUID.randomUUID()
                .toString(), "o", "user:1", null);
        var beside = shortIdle.begin(UUID.randomUUID()
                .toString(), "o", "user:1", outer);
        Thread.sleep(500); // the one beside it works past the idle timeout

        shortIdle.commit(beside, "o");
        shortIdle.reapExpired();

        assertEquals("open", shortIdle.status(outer, "o"));
        shortIdle.rollback(outer, "o");
    }

    /**
     * A commit that fails may or may not have been applied: its outcome is recorded as undetermined — the status says
     * unknown, a retry is refused, and the id is never begun again.
     */
    @Test
    public void aCommitThatFails_leavesItsOutcomeUndetermined() {
        var failing = coordinator(10, RemoteTransactionCoordinatorImpl.DEFAULT_IDLE_TIMEOUT_MS,
                () -> FailingConnections.of(dataSource, true, false));
        var txId = failing.begin(UUID.randomUUID()
                .toString(), "o");

        assertThrows(TransactionSystemException.class, () -> failing.commit(txId, "o"));

        assertEquals("unknown", failing.status(txId, "o"));
        assertThrows(TransactionConflictException.class, () -> failing.commit(txId, "o"));
        assertThrows(TransactionConflictException.class, () -> failing.begin(txId, "o"));
    }

    /**
     * Neither the commit nor the rollback went through: the transaction is still pending on the connection. It is
     * aborted, not given back with its auto-commit restored — which would commit it.
     */
    @Test
    public void aConnectionNeitherCommittedNorRolledBack_isAborted() throws Exception {
        var connections = FailingConnections.of(dataSource, true, true);
        var scope = TransactionScope.beginNew(connections);
        insert(42);

        assertThrows(Exception.class, scope::close);

        assertEquals("aborted", 1, FailingConnections.aborted.get());
        assertEquals("its auto-commit never restored", 0, FailingConnections.autoCommitRestored.get());
        assertEquals("nothing applied", 0, count());
    }

    /** A task after the commit that throws — an {@code Error} included — does not keep the following ones from running. */
    @Test
    public void anAfterCommitTaskThatThrowsAnError_doesNotStopTheOthers() {
        var ran = new java.util.ArrayList<String>();

        br.com.wdc.framework.domain.transaction.AfterCommitTasks.runAll(java.util.List.of(() -> {
            throw new AssertionError("failed");
        }, () -> ran.add("second")));

        assertEquals(java.util.List.of("second"), ran);
    }

    /**
     * A rollback that arrives while another one is undoing the same transaction (a request's, or the sweep's) is
     * answered as done: a rollback is what happens. A commit at that moment is still a conflict.
     */
    @Test
    public void aRollbackWhileAnotherRollsTheTransactionBack_isDone() throws Exception {
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var slow = coordinator(10, RemoteTransactionCoordinatorImpl.DEFAULT_IDLE_TIMEOUT_MS,
                () -> SlowRollbacks.of(dataSource, entered, release));
        var txId = slow.begin(UUID.randomUUID()
                .toString(), "o");
        var first = new AtomicReference<Throwable>();
        var thread = new Thread(() -> {
            try {
                slow.rollback(txId, "o");
            } catch (Throwable t) {
                first.set(t);
            }
        });
        thread.start();
        try {
            assertTrue("the first rollback reaches the connection",
                    entered.await(5, java.util.concurrent.TimeUnit.SECONDS));

            slow.rollback(txId, "o");
            assertThrows(TransactionConflictException.class, () -> slow.commit(txId, "o"));
        } finally {
            release.countDown();
            thread.join(5_000);
        }
        assertNull(first.get());
        assertEquals("rolledback", slow.status(txId, "o"));
    }

    /** Connections whose rollback waits to be released, once it tells that it was reached. */
    private static final class SlowRollbacks {
        static javax.sql.DataSource of(javax.sql.DataSource real, java.util.concurrent.CountDownLatch entered,
                java.util.concurrent.CountDownLatch release) {
            return (javax.sql.DataSource) java.lang.reflect.Proxy.newProxyInstance(
                    RemoteTransactionCoordinatorTest.class.getClassLoader(), new Class<?>[] { javax.sql.DataSource.class },
                    (proxy, method, args) -> {
                        var result = method.invoke(real, args);
                        if (!method.getName()
                                .equals("getConnection")) {
                            return result;
                        }
                        var connection = (java.sql.Connection) result;
                        return java.lang.reflect.Proxy.newProxyInstance(
                                RemoteTransactionCoordinatorTest.class.getClassLoader(),
                                new Class<?>[] { java.sql.Connection.class }, (c, m, a) -> {
                                    if (m.getName()
                                            .equals("rollback") && a == null) {
                                        entered.countDown();
                                        release.await(5, java.util.concurrent.TimeUnit.SECONDS);
                                    }
                                    try {
                                        return m.invoke(connection, a);
                                    } catch (java.lang.reflect.InvocationTargetException e) {
                                        throw e.getCause();
                                    }
                                });
                    });
        }
    }

    /** Connections whose commit (and rollback) fail; they tell whether they were aborted, or got auto-commit back. */
    private static final class FailingConnections {
        static final java.util.concurrent.atomic.AtomicInteger aborted = new java.util.concurrent.atomic.AtomicInteger();
        static final java.util.concurrent.atomic.AtomicInteger autoCommitRestored =
                new java.util.concurrent.atomic.AtomicInteger();

        static javax.sql.DataSource of(javax.sql.DataSource real, boolean commitFails, boolean rollbackFails) {
            aborted.set(0);
            autoCommitRestored.set(0);
            return (javax.sql.DataSource) java.lang.reflect.Proxy.newProxyInstance(
                    RemoteTransactionCoordinatorTest.class.getClassLoader(), new Class<?>[] { javax.sql.DataSource.class },
                    (proxy, method, args) -> {
                        var result = method.invoke(real, args);
                        if (!method.getName()
                                .equals("getConnection")) {
                            return result;
                        }
                        var connection = (java.sql.Connection) result;
                        return java.lang.reflect.Proxy.newProxyInstance(
                                RemoteTransactionCoordinatorTest.class.getClassLoader(),
                                new Class<?>[] { java.sql.Connection.class }, (c, m, a) -> {
                                    switch (m.getName()) {
                                    case "commit" -> {
                                        if (commitFails) {
                                            throw new java.sql.SQLException("commit failed");
                                        }
                                    }
                                    case "rollback" -> {
                                        if (rollbackFails && a == null) {
                                            throw new java.sql.SQLException("rollback failed");
                                        }
                                    }
                                    case "setAutoCommit" -> {
                                        if (Boolean.TRUE.equals(a[0])) {
                                            autoCommitRestored.incrementAndGet();
                                        }
                                    }
                                    case "abort" -> aborted.incrementAndGet();
                                    default -> {
                                        // as the real one
                                    }
                                    }
                                    try {
                                        return m.invoke(connection, a);
                                    } catch (java.lang.reflect.InvocationTargetException e) {
                                        throw e.getCause();
                                    }
                                });
                    });
        }
    }

    @Test
    public void suspend_alwaysLetsGoOfTheThread() {
        var txId = coordinator.begin(UUID.randomUUID().toString(), "o");
        coordinator.resume(txId, "o");
        onThread(() -> coordinator.rollback(txId, "o"));

        coordinator.suspend(txId);
        coordinator.suspend("no-such-transaction");

        assertNull(TransactionScope.current());
    }

    // :: a call inside the transaction failed

    /** A request failed inside the transaction: its commit rolls back and says so (409), instead of answering success. */
    @Test
    public void theCommitOfADoomedTransaction_rollsBackAndIsAConflict() {
        var txId = coordinator.begin(UUID.randomUUID().toString(), "o");
        coordinator.resume(txId, "o");
        try {
            service.required(tx -> {
                insert(1);
                throw new IllegalStateException("the request failed halfway");
            });
        } catch (IllegalStateException expected) {
            // the request answered its error
        } finally {
            coordinator.suspend(txId);
        }

        assertThrows(TransactionConflictException.class, () -> coordinator.commit(txId, "o"));
        assertEquals("rolledback", coordinator.status(txId, "o"));
        assertEquals(0, count());
    }

    /** Locally too: a participant that failed and was caught dooms the transaction, and its owner throws. */
    @Test
    public void aParticipantThatFails_doomsTheLocalTransaction() {
        var ran = new AtomicReference<String>();
        assertThrows(TransactionSystemException.class, () -> service.required(outer -> {
            try {
                service.required(inner -> {
                    insert(1);
                    throw new IllegalStateException("boom");
                });
            } catch (IllegalStateException caughtAndIgnored) {
                // the caller carries on
            }
            assertTrue(outer.isRollbackOnly());
            service.afterCommit(() -> ran.set("after commit"));
        }));

        assertEquals(0, count());
        assertNull("no afterCommit for a rollback", ran.get());
        assertNull(TransactionScope.current());
    }

    @Test
    public void setRollbackOnly_rollsBackWithoutThrowing() {
        service.required(tx -> {
            insert(1);
            tx.setRollbackOnly();
        });
        assertEquals(0, count());
    }

    // :: abandoned

    /** The sweep runs on its own, not only when someone opens another transaction. */
    @Test
    public void theReaper_sweepsAbandonedTransactionsOnItsOwn() throws Exception {
        var quick = new RemoteTransactionCoordinatorImpl(() -> dataSource,
                RemoteTransactionOptions.defaults()
                        .withIdleTimeoutMs(50L));
        var executor = Executors.newSingleThreadScheduledExecutor();
        try (var reaper = quick.startReaper(executor, 20L)) {
            var txId = quick.begin(UUID.randomUUID().toString(), "o");
            var deadline = System.currentTimeMillis() + 5_000L;
            while (quick.exists(txId) && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L);
            }
            assertFalse("the abandoned transaction was rolled back", quick.exists(txId));
            assertEquals("rolledback", quick.status(txId, "o"));
        } finally {
            executor.shutdownNow();
        }
    }

    // -------------------------------------------------------------------------

    private static void insert(int id) {
        try (var ps = TransactionScope.current()
                .connection()
                .prepareStatement("INSERT INTO RTX (id) VALUES (?)")) {
            ps.setInt(1, id);
            ps.executeUpdate();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static int count() {
        try (var conn = dataSource.getConnection();
                var st = conn.createStatement();
                var rs = st.executeQuery("SELECT COUNT(*) FROM RTX")) {
            rs.next();
            return rs.getInt(1);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** Runs on another thread — another request — and returns what it threw, or {@code null}. */
    private static Throwable onThread(Runnable task) {
        var error = new AtomicReference<Throwable>();
        var thread = new Thread(() -> {
            try {
                task.run();
            } catch (Throwable t) {
                error.set(t);
            }
        });
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        return error.get();
    }
}
