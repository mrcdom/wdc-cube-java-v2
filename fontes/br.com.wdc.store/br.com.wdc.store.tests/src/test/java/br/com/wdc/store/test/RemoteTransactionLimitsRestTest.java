package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExternalResource;

import br.com.wdc.framework.domain.exception.TooManyRequestsException;
import br.com.wdc.framework.domain.exception.TransactionConflictException;
import br.com.wdc.framework.persistence.transaction.RemoteTransactionCoordinator;
import br.com.wdc.framework.persistence.transaction.RemoteTransactionCoordinatorImpl;
import br.com.wdc.framework.persistence.transaction.RemoteTransactionOptions;
import br.com.wdc.store.domain.product.Product;
import br.com.wdc.store.domain.purchase.Purchase;
import br.com.wdc.store.domain.purchase.PurchaseCriteria;
import br.com.wdc.store.domain.purchaseitem.PurchaseItem;
import br.com.wdc.store.domain.user.User;
import br.com.wdc.store.persistence.client.RestTransactionService;
import br.com.wdc.store.persistence.rest.RemoteTransactions;
import br.com.wdc.store.scripts.sgbd.DBReset;
import br.com.wdc.store.test.util.ResetDatabaseRule;
import br.com.wdc.store.test.util.RestSession;
import br.com.wdc.store.test.util.TestEnvironment;

/**
 * A user has one remote transaction of its own at a time, whatever clients it opens them from: the next begin waits its
 * turn, in order, a little while, and past that — or past a few waiting — is refused with a 429. A transaction beside
 * an open one ({@code requiresNew}) waits for no turn, and is one at a time. An abandoned transaction frees the turn
 * once idle. The times are short here; the backend's are seconds.
 */
public class RemoteTransactionLimitsRestTest {

    @ClassRule
    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.REST).withSecurity();

    @Rule
    public ExternalResource resetDb = new ResetDatabaseRule(env);

    private static final long QUEUE_WAIT_MS = 2_000;
    private static final long IDLE_MS = 600;

    private RemoteTransactionCoordinator before;
    private RemoteTransactionCoordinatorImpl coordinator;
    private ScheduledExecutorService sweeper;
    private AutoCloseable reaper;

    @Before
    public void shortTimes() throws Exception {
        before = RemoteTransactions.COORDINATOR.get();
        sweeper = Executors.newSingleThreadScheduledExecutor();
        useIdleTimeout(IDLE_MS);
    }

    /** A coordinator of short waits, swept often, with this idle timeout. */
    private void useIdleTimeout(long idleMs) throws Exception {
        if (reaper != null) {
            reaper.close();
        }
        coordinator = new RemoteTransactionCoordinatorImpl(env::dataSource, RemoteTransactionOptions.defaults()
                .withQueueWaitMs(QUEUE_WAIT_MS)
                .withIdleTimeoutMs(idleMs));
        RemoteTransactions.COORDINATOR.set(coordinator);
        reaper = coordinator.startReaper(sweeper, 100);
    }

    @After
    public void backToTheEnvironments() throws Exception {
        reaper.close();
        sweeper.shutdownNow();
        RemoteTransactions.COORDINATOR.set(before);
    }

    // :: helpers

    private static String begin(RestSession tab) {
        return begin(tab, null);
    }

    private static String begin(RestSession tab, String parentTxId) {
        var txId = UUID.randomUUID()
                .toString();
        tab.transport()
                .postJson("/api/tx/begin", parentTxId == null ? "{\"txId\":\"" + txId + "\"}"
                        : "{\"txId\":\"" + txId + "\",\"parentTxId\":\"" + parentTxId + "\"}");
        return txId;
    }

    private static void finish(RestSession tab, String txId, boolean commit) {
        tab.transport()
                .setTransactionIdSupplier(() -> txId);
        try {
            tab.transport()
                    .postJson(commit ? "/api/tx/commit" : "/api/tx/rollback", "{}");
        } finally {
            tab.transport()
                    .setTransactionIdSupplier(() -> null);
        }
    }

    private static CompletableFuture<String> beginLater(RestSession tab) {
        return CompletableFuture.supplyAsync(() -> begin(tab), Executors.newVirtualThreadPerTaskExecutor());
    }

    private static Purchase purchaseOf(Long userId) {
        return new Purchase()
                .withUser(new User()
                        .withId(userId))
                .withItems(new ArrayList<>(List.of(new PurchaseItem()
                        .withProduct(new Product()
                                .withId(DBReset.WILSON_BALL_ID))
                        .withAmount(1))));
    }

    private static void waitUntil(String what, java.util.function.BooleanSupplier condition)
            throws InterruptedException {
        var until = System.currentTimeMillis() + 5_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > until) {
                fail("timed out: " + what);
            }
            Thread.sleep(20);
        }
    }

    // :: requiresNew

    /** Inside the tab's transaction, a requiresNew runs at once: it does not wait for the turn its outer one holds. */
    @Test
    public void aRequiresNew_insideTheTabsTransaction_runsWithoutWaiting() {
        var jdoe = RestSession.signIn(env, "jdoe");
        var tx = new RestTransactionService(jdoe.transport());
        var started = System.currentTimeMillis();

        tx.required(outer -> {
            assertTrue(jdoe.purchases()
                    .insert(purchaseOf(DBReset.JOHN_DOE_ID)));
            tx.requiresNew(inner -> assertTrue(jdoe.purchases()
                    .insert(purchaseOf(DBReset.JOHN_DOE_ID))));
            assertTrue(jdoe.purchases()
                    .insert(purchaseOf(DBReset.JOHN_DOE_ID)));
        });

        assertTrue("no wait for a turn", System.currentTimeMillis() - started < QUEUE_WAIT_MS);
        assertEquals(3, jdoe.purchases()
                .count(new PurchaseCriteria()));
        assertEquals(0, coordinator.stats()
                .openNow());
    }

    /**
     * A requiresNew inside a notSupported block — itself inside the tab's transaction — still runs beside that one: it
     * does not wait for the turn its own outer transaction holds.
     */
    @Test
    public void aRequiresNew_insideANotSupportedBlock_runsWithoutWaiting() {
        var jdoe = RestSession.signIn(env, "jdoe");
        var tx = new RestTransactionService(jdoe.transport());
        var started = System.currentTimeMillis();

        tx.required(outer -> tx.notSupported(none -> tx.requiresNew(inner -> assertTrue(jdoe.purchases()
                .insert(purchaseOf(DBReset.JOHN_DOE_ID))))));

        assertTrue("no wait for a turn", System.currentTimeMillis() - started < QUEUE_WAIT_MS);
        assertEquals(1, jdoe.purchases()
                .count(new PurchaseCriteria()));
    }

    /** One requiresNew at a time beside a transaction: a second one while the first is open is refused (409). */
    @Test
    public void aSecondRequiresNew_atTheSameTime_isRefused() {
        var jdoe = RestSession.signIn(env, "jdoe");
        var outer = begin(jdoe);
        var inner = begin(jdoe, outer);

        assertThrows(TransactionConflictException.class, () -> begin(jdoe, outer));

        finish(jdoe, inner, true);
        var next = begin(jdoe, outer); // the first one over: another may run beside it
        finish(jdoe, next, false);
        finish(jdoe, outer, false);
        assertEquals(0, coordinator.stats()
                .openNow());
    }

    // :: the user's turn

    /** The begins of a user's other tabs wait their turn, in the order they came. */
    @Test
    public void theBeginsOfAUsersOtherTabs_waitTheirTurn_inOrder() throws Exception {
        var tabA = RestSession.signIn(env, "jdoe");
        var tabB = RestSession.signIn(env, "jdoe");
        var tabC = RestSession.signIn(env, "jdoe");
        var first = begin(tabA);

        var order = new CopyOnWriteArrayList<String>();
        var b = beginLater(tabB).thenApply(txId -> {
            order.add("B");
            return txId;
        });
        waitUntil("B waits", () -> coordinator.stats()
                .rejectedByLimit() == 0 && !b.isDone());
        Thread.sleep(150);
        var c = beginLater(tabC).thenApply(txId -> {
            order.add("C");
            return txId;
        });
        Thread.sleep(150);
        assertTrue("both wait while A holds the turn", !b.isDone() && !c.isDone());

        finish(tabA, first, false);
        var bTx = b.get(5, TimeUnit.SECONDS);
        assertTrue("C still waits for B", !c.isDone());
        finish(tabB, bTx, false);
        var cTx = c.get(5, TimeUnit.SECONDS);
        finish(tabC, cTx, false);

        assertEquals(List.of("B", "C"), order);
    }

    /** Past a few begins waiting, the next is refused at once; a begin that waits too long is refused too. */
    @Test
    public void aFullQueue_orALongWait_isA429_withTheWait() throws Exception {
        useIdleTimeout(60_000); // the holder's transaction stays: nobody gets the turn
        var holder = RestSession.signIn(env, "jdoe");
        var held = begin(holder);
        var waiting = new ArrayList<CompletableFuture<String>>();
        var tabs = new ArrayList<RestSession>();
        for (int i = 0; i < RemoteTransactionCoordinatorImpl.DEFAULT_MAX_QUEUED_PER_PRINCIPAL; i++) {
            var tab = RestSession.signIn(env, "jdoe");
            tabs.add(tab);
            waiting.add(beginLater(tab));
        }
        Thread.sleep(300);

        var refused = assertThrows(TooManyRequestsException.class, () -> begin(RestSession.signIn(env, "jdoe")));
        assertNotNull(refused.retryAfterSeconds());
        assertTrue(refused.retryAfterSeconds() > 0);

        // none of them gets the turn while it is held: past the wait, each is refused in turn
        for (var each : waiting) {
            var thrown = assertThrows(java.util.concurrent.ExecutionException.class, () -> each.get(5,
                    TimeUnit.SECONDS));
            assertTrue(String.valueOf(thrown.getCause()), thrown.getCause() instanceof TooManyRequestsException);
        }
        finish(holder, held, false);
    }

    /** A tab that opened a transaction and went away frees the turn once it is idle: the next begin gets it. */
    @Test
    public void anAbandonedTabsTransaction_freesTheTurn_onceIdle() throws Exception {
        var gone = RestSession.signIn(env, "jdoe");
        begin(gone); // and never comes back

        var next = RestSession.signIn(env, "jdoe");
        var started = System.currentTimeMillis();
        var txId = begin(next);
        assertTrue("within the wait", System.currentTimeMillis() - started < QUEUE_WAIT_MS);
        finish(next, txId, false);
        assertEquals(1, coordinator.stats()
                .reaped());
    }

    /**
     * A user who opens transactions from as many clients as it likes holds its one connection, and its other begins
     * wait or are refused: another user goes on — signs in and buys.
     */
    @Test
    public void aUserVaryingItsClients_doesNotStopAnotherUser() throws Exception {
        useIdleTimeout(60_000);
        var greedy = new ArrayList<CompletableFuture<String>>();
        var greedyTabs = new ArrayList<RestSession>();
        var first = RestSession.signIn(env, "jdoe");
        var held = begin(first);
        for (int i = 0; i < 12; i++) {
            var tab = RestSession.signIn(env, "jdoe");
            greedyTabs.add(tab);
            greedy.add(beginLater(tab));
        }
        Thread.sleep(300);
        assertEquals("one transaction of the greedy user's own", 1, coordinator.stats()
                .openNow());

        var jroe = RestSession.signIn(env, "jroe");
        var tx = new RestTransactionService(jroe.transport());
        tx.required(t -> assertTrue(jroe.purchases()
                .insert(purchaseOf(DBReset.JANE_ROE_ID))));
        assertEquals(1, jroe.purchases()
                .count(new PurchaseCriteria()));

        finish(first, held, false);
        for (int i = 0; i < greedy.size(); i++) {
            try {
                var txId = greedy.get(i)
                        .get(10, TimeUnit.SECONDS);
                // it got the turn when the one before let go of it: it lets go of it in turn
                finish(greedyTabs.get(i), txId, false);
            } catch (java.util.concurrent.ExecutionException refused) {
                assertTrue(String.valueOf(refused.getCause()),
                        refused.getCause() instanceof TooManyRequestsException);
            }
        }
    }
}
