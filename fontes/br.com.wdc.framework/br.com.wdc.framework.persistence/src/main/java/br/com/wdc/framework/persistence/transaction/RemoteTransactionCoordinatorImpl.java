package br.com.wdc.framework.persistence.transaction;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import br.com.wdc.framework.commons.log.Log;
import br.com.wdc.framework.domain.exception.AccessDeniedException;
import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.framework.domain.exception.TransactionConflictException;
import br.com.wdc.framework.domain.exception.TransactionLimitExceededException;
import br.com.wdc.framework.domain.transaction.AfterCommitTasks;
import br.com.wdc.framework.domain.transaction.TransactionSystemException;
import br.com.wdc.framework.domain.transaction.UnknownTransactionException;

/**
 * Remote transaction coordinator (server side), built on {@link TransactionScope}.
 *
 * <p>
 * Each {@code txId} holds a <b>suspended</b> {@link TransactionScope} (live physical transaction, with no owning
 * thread). On each request that carries the {@code txId}, {@link #resume(String, String)} reattaches the scope to the
 * current thread and {@link #suspend(String)} detaches it at the end, keeping it alive for the next one.
 * {@link #commit(String, String)}/{@link #rollback(String, String)} finish and remove it.
 * </p>
 *
 * <p>
 * Works for both {@code TransactionScope} modes: JDBC (single connection kept open) and JTA (suspend/resume on the
 * TransactionManager). The {@code afterCommit} tasks scheduled by the requests of a remote transaction run when its
 * commit succeeds, after the connection is returned.
 * </p>
 *
 * <p>
 * Transactions idle beyond the timeout, or alive beyond the maximum lifetime, are rolled back and removed, preventing
 * connection leaks (and row locks held) from clients that abandon the transaction. The sweep ({@link #reapExpired()})
 * runs on every {@link #begin(String)} and, once the host calls {@link #startReaper}, periodically: without it, a quiet
 * server would keep an abandoned transaction until the next {@code begin}.
 * </p>
 *
 * <p>
 * <b>A request using the transaction</b> is never finished under: a commit then is refused (409), and a rollback counts
 * at once — no other request joins, the outcome is recorded — but closes the connection only when that request lets
 * go of it ({@link #suspend(String)}). A commit of a transaction in which a request failed rolls it back and is refused
 * (409): the client must not believe it committed.
 * </p>
 */
public final class RemoteTransactionCoordinatorImpl implements RemoteTransactionCoordinator {

    /** Maximum idle time (ms) before a remote transaction is rolled back and removed. */
    public static final long DEFAULT_IDLE_TIMEOUT_MS = 60_000L;
    /**
     * <b>Absolute</b> lifetime (ms) since opening: beyond this the transaction is rolled back even if active, keeping a
     * client that "pings" before each idle timeout from holding a connection indefinitely.
     */
    public static final long DEFAULT_MAX_LIFETIME_MS = 600_000L; // 10 min
    /** Window (ms) during which the outcome of a finished transaction is remembered, to make commit/rollback idempotent. */
    public static final long DEFAULT_OUTCOME_RETENTION_MS = 300_000L; // 5 min
    /** Interval (ms) of the periodic sweep started by {@link #startReaper}. */
    public static final long DEFAULT_REAP_INTERVAL_MS = 15_000L;
    /** Global cap on open remote transactions (each one holds a connection) — protects the pool. */
    public static final int DEFAULT_MAX_OPEN = 128;
    /** Cap on open remote transactions per owner — keeps one client from monopolizing the pool. */
    public static final int DEFAULT_MAX_OPEN_PER_OWNER = 16;

    private final Supplier<DataSource> dataSourceSupplier;
    private final long idleTimeoutMs;
    private final long maxLifetimeMs;
    private final long outcomeRetentionMs;
    private final int maxOpen;
    private final int maxOpenPerOwner;
    private final long reapIntervalMs;
    private final ConcurrentHashMap<String, Entry> registry = new ConcurrentHashMap<>();
    /** Rolled back while a request was using them: they close when it lets go of them ({@link #suspend}). */
    private final ConcurrentHashMap<String, Entry> closingInUse = new ConcurrentHashMap<>();
    /** Index owner → number of open transactions, for {@link #hasOpenTransactionForOwner} in O(1) (null owners are left out). */
    private final ConcurrentHashMap<String, Integer> openByOwner = new ConcurrentHashMap<>();
    /** Outcome of finished transactions (txId → committed/rolledback), retained for {@code outcomeRetentionMs} for idempotency. */
    private final ConcurrentHashMap<String, Finalized> outcomes = new ConcurrentHashMap<>();

    private static final Log LOG = Log.getLogger(RemoteTransactionCoordinatorImpl.class.getSimpleName());

    // Observability counters (cumulative totals since startup).
    private final AtomicLong begunCount = new AtomicLong();
    private final AtomicLong committedCount = new AtomicLong();
    private final AtomicLong rolledBackCount = new AtomicLong();
    private final AtomicLong reapedCount = new AtomicLong();
    private final AtomicLong rejectedByLimitCount = new AtomicLong();

    public RemoteTransactionCoordinatorImpl(Supplier<DataSource> dataSourceSupplier) {
        this(dataSourceSupplier, RemoteTransactionOptions.defaults());
    }

    public RemoteTransactionCoordinatorImpl(Supplier<DataSource> dataSourceSupplier, RemoteTransactionOptions options) {
        this.dataSourceSupplier = dataSourceSupplier;
        this.idleTimeoutMs = options.idleTimeoutMs();
        this.maxLifetimeMs = options.maxLifetimeMs();
        this.outcomeRetentionMs = options.outcomeRetentionMs();
        this.maxOpen = options.maxOpen();
        this.maxOpenPerOwner = options.maxOpenPerOwner();
        this.reapIntervalMs = options.reapIntervalMs();
    }

    @Override
    public String begin(String txId, String ownerKey) {
        if (txId == null || txId.isEmpty() || txId.length() > MAX_TX_ID_LENGTH || !TX_ID.matcher(txId).matches()) {
            throw new InvalidRequestException("A transaction id is 1 to " + MAX_TX_ID_LENGTH
                    + " letters, digits or '-'");
        }
        reapExpired(); // reclaims expired transactions before checking the caps
        if (alreadyBegun(txId, ownerKey)) {
            return txId;
        }
        enforceLimits(ownerKey);
        TransactionScope scope;
        try {
            scope = TransactionScope.beginNew(dataSource()); // CURRENT = scope (owner)
            TransactionScope.suspend(); // detaches from the thread; the scope stays alive
        } catch (Exception e) {
            throw new TransactionSystemException("Failed to open the remote transaction", e);
        }
        var entry = new Entry(scope, ownerKey);
        if (outcomes.containsKey(txId) || registry.putIfAbsent(txId, entry) != null) {
            // the same id began (or finished) meanwhile, from another request: this one's transaction is not needed
            rollbackQuietly(entry);
            if (alreadyBegun(txId, ownerKey)) {
                return txId;
            }
            throw new TransactionConflictException("Remote transaction id already finished: " + txId);
        }
        trackOwner(ownerKey);
        begunCount.incrementAndGet();
        LOG.debug("remote tx opened: {} (owner={}, open={})", txId, ownerKey, registry.size());
        return txId;
    }

    private static final Pattern TX_ID = Pattern.compile("[A-Za-z0-9-]+");

    /**
     * Whether the id is the owner's transaction already open — the same begin again. An id another owner holds, or one
     * already finished, is refused.
     */
    private boolean alreadyBegun(String txId, String ownerKey) {
        var open = registry.get(txId);
        if (open != null) {
            if (!Objects.equals(open.owner, ownerKey)) {
                throw new TransactionConflictException("Remote transaction id in use: " + txId);
            }
            return true;
        }
        if (outcomes.containsKey(txId)) {
            throw new TransactionConflictException("Remote transaction id already finished: " + txId);
        }
        return false;
    }

    @Override
    public void resume(String txId, String ownerKey) {
        var entry = require(txId);
        verifyOwner(entry.owner, ownerKey);
        synchronized (entry) {
            if (entry.finished) {
                throw unknown(txId);
            }
            if (!entry.inUse.compareAndSet(false, true)) {
                throw new TransactionConflictException("Remote transaction in use by another request: " + txId);
            }
        }
        try {
            TransactionScope.resume(entry.scope);
            entry.touch();
        } catch (RuntimeException e) {
            entry.inUse.set(false);
            throw e;
        }
    }

    @Override
    public void suspend(String txId) {
        var found = registry.get(txId);
        var entry = found != null ? found : closingInUse.get(txId);
        try {
            // always: even without an entry, the thread must not keep the scope bound
            TransactionScope.suspend();
        } finally {
            if (entry != null) {
                entry.touch();
                boolean closeNow;
                synchronized (entry) {
                    entry.inUse.set(false);
                    closeNow = entry.finished && closingInUse.remove(txId, entry);
                }
                if (closeNow) {
                    // rolled back while this request was using it: closes now, already let go of by the thread
                    rollbackQuietly(entry);
                }
            }
        }
    }

    @Override
    public void commit(String txId, String ownerKey) {
        finish(txId, ownerKey, false);
    }

    @Override
    public void rollback(String txId, String ownerKey) {
        finish(txId, ownerKey, true);
    }

    @Override
    public String status(String txId, String ownerKey) {
        var entry = registry.get(txId);
        if (entry != null) {
            verifyOwner(entry.owner, ownerKey);
            return "open";
        }
        var prior = outcomes.get(txId);
        if (prior != null) {
            verifyOwner(prior.owner, ownerKey);
            return prior.committed ? "committed" : "rolledback";
        }
        return "unknown";
    }

    @Override
    public boolean exists(String txId) {
        return txId != null && registry.containsKey(txId);
    }

    @Override
    public boolean hasOpenTransactionForOwner(String ownerKey) {
        return ownerKey != null && openByOwner.containsKey(ownerKey);
    }

    @Override
    public RemoteTransactionStats stats() {
        return new RemoteTransactionStats(registry.size(), openByOwner.size(), outcomes.size(), begunCount.get(),
                committedCount.get(), rolledBackCount.get(), reapedCount.get(), rejectedByLimitCount.get());
    }

    // -------------------------------------------------------------------------

    /**
     * Rejects the opening if a cap is reached. A <b>soft</b> bound: under high concurrency it may be slightly exceeded
     * (non-atomic check), acceptable for protecting the pool — the goal is to limit, not to count exactly.
     */
    private void enforceLimits(String ownerKey) {
        if (registry.size() >= maxOpen) {
            rejectedByLimitCount.incrementAndGet();
            LOG.warn("GLOBAL cap on remote transactions reached ({}) — opening rejected", maxOpen);
            throw new TransactionLimitExceededException(
                    "Global limit of open remote transactions reached (" + maxOpen + ")");
        }
        if (ownerKey != null && openByOwner.getOrDefault(ownerKey, 0) >= maxOpenPerOwner) {
            rejectedByLimitCount.incrementAndGet();
            LOG.warn("PER-OWNER cap on remote transactions reached ({}) — owner={}", maxOpenPerOwner, ownerKey);
            throw new TransactionLimitExceededException(
                    "Per-owner limit of open remote transactions reached (" + maxOpenPerOwner + ")");
        }
    }

    /** Records +1 open transaction for the owner (ignores null owners). */
    private void trackOwner(String owner) {
        if (owner != null) {
            openByOwner.merge(owner, 1, Integer::sum);
        }
    }

    /** Records -1 transaction for the owner, removing the entry when it reaches zero (ignores null owners). */
    private void untrackOwner(String owner) {
        if (owner != null) {
            openByOwner.computeIfPresent(owner, (k, count) -> count <= 1 ? null : count - 1);
        }
    }

    private void finish(String txId, String ownerKey, boolean rollback) {
        var entry = registry.get(txId);
        if (entry != null) {
            verifyOwner(entry.owner, ownerKey);
            Finish action;
            synchronized (entry) {
                if (entry.finished) {
                    action = Finish.ALREADY; // another thread finished it → treat as a retry
                } else if (entry.inUse.get()) {
                    // A request is using the transaction now (the client gave up on it by timeout, for example).
                    // Closing the connection under its running statement would make it fail in some arbitrary way: the
                    // commit is refused, and the rollback counts as the outcome now but closes when the request lets go.
                    if (!rollback) {
                        throw new TransactionConflictException(
                                "Remote transaction in use by a request: " + txId + "; try again");
                    }
                    entry.finished = true;
                    closingInUse.put(txId, entry);
                    action = Finish.DEFERRED;
                } else {
                    // finished, but still in the registry until its outcome is recorded: meanwhile the status says
                    // open, never unknown — the answer a client that lost the commit's response decides by
                    entry.finished = true;
                    action = Finish.NOW;
                }
            }
            switch (action) {
                case NOW -> {
                    untrackOwner(entry.owner);
                    try {
                        closeAndRecord(txId, entry, rollback);
                    } finally {
                        registry.remove(txId, entry);
                    }
                    return;
                }
                case DEFERRED -> {
                    untrackOwner(entry.owner);
                    outcomes.put(txId, new Finalized(false, entry.owner));
                    registry.remove(txId, entry);
                    rolledBackCount.incrementAndGet();
                    LOG.debug("remote tx rolled back while in use; it closes when the request lets go: {}", txId);
                    return;
                }
                case ALREADY -> {
                    if (!outcomes.containsKey(txId)) {
                        // another request is finishing it right now: its outcome is not known yet
                        throw new TransactionConflictException("Remote transaction being finished: " + txId
                                + "; try again");
                    }
                    // falls to the retry path
                }
            }
        }
        finishAlreadyFinalized(txId, ownerKey, rollback);
    }

    /** Closes the scope (commit/rollback) and records the outcome for idempotency. */
    private void closeAndRecord(String txId, Entry entry, boolean rollback) {
        if (!rollback && entry.scope.isRollbackOnly()) {
            // Commit requested, but a request failed inside the transaction (or it was marked for rollback): roll back
            // and say so, instead of answering success to whoever believes they committed.
            closeAndRecord(txId, entry, true);
            throw new TransactionConflictException("Transaction " + txId
                    + " rolled back: a request inside it failed (or it was marked for rollback)");
        }
        try {
            if (rollback) {
                entry.scope.setRollbackOnly();
            }
            TransactionScope.resume(entry.scope);
            entry.scope.close(); // owner: commit (or rollback if marked) and close the connection
        } catch (Exception e) {
            throw new TransactionSystemException("Failed to finish the remote transaction " + txId, e);
        }
        outcomes.put(txId, new Finalized(!rollback, entry.owner));
        (rollback ? rolledBackCount : committedCount).incrementAndGet();
        AfterCommitTasks.runAll(entry.scope.takeAfterCommit());
        LOG.debug("remote tx finished ({}): {} (open={})", rollback ? "rollback" : "commit", txId,
                registry.size());
    }

    /** Retry path: the transaction is no longer open. Idempotent if the previous outcome matches the request. */
    private void finishAlreadyFinalized(String txId, String ownerKey, boolean rollback) {
        var prior = outcomes.get(txId);
        if (prior == null && rollback && ownerKey != null) {
            // A rollback of an id never begun here: the client rolls back a begin whose answer it lost, and the begin
            // never arrived — or has not yet. The id is recorded as rolled back, so a begin arriving late is refused
            // instead of opening a transaction nobody will finish.
            prior = outcomes.putIfAbsent(txId, new Finalized(false, ownerKey));
            if (prior == null) {
                return;
            }
        }
        if (prior == null) {
            throw unknown(txId);
        }
        verifyOwner(prior.owner, ownerKey);
        if (prior.committed != !rollback) {
            throw new TransactionConflictException("Transaction " + txId + " already finished as "
                    + (prior.committed ? "committed" : "rolledback") + "; the opposite outcome is not accepted");
        }
        // same outcome already applied → successful no-op (previous response lost)
    }

    /** {@link #startReaper(ScheduledExecutorService, long)} at the configured interval. */
    public AutoCloseable startReaper(ScheduledExecutorService executor) {
        return startReaper(executor, reapIntervalMs);
    }

    /**
     * Sweeps expired transactions every {@code intervalMs} on {@code executor}, until the returned handle is closed. The
     * host calls it once at startup, with an executor it already has, and closes the handle at shutdown. A failing
     * sweep goes to the log and the next one still runs.
     */
    public AutoCloseable startReaper(ScheduledExecutorService executor, long intervalMs) {
        if (intervalMs <= 0) {
            throw new IllegalArgumentException("reap interval must be positive: " + intervalMs);
        }
        var task = executor.scheduleWithFixedDelay(() -> {
            try {
                reapExpired();
            } catch (RuntimeException e) {
                LOG.warn("remote transaction sweep failed", e);
            }
        }, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
        return () -> task.cancel(false);
    }

    /**
     * Rolls back and removes the transactions idle past the idle timeout or alive past the maximum lifetime; one in use
     * by a request is left alone. Runs on every {@link #begin(String)} and periodically through {@link #startReaper}.
     */
    public void reapExpired() {
        var now = System.currentTimeMillis();
        if (!registry.isEmpty()) {
            var idleDeadline = now - idleTimeoutMs;
            for (var e : registry.entrySet()) {
                var entry = e.getValue();
                var idleExpired = entry.lastUsedAt < idleDeadline;
                var lifetimeExpired = (now - entry.createdAt) >= maxLifetimeMs;
                if ((idleExpired || lifetimeExpired) && claimExpired(entry)) {
                    untrackOwner(entry.owner);
                    rollbackQuietly(entry);
                    outcomes.put(e.getKey(), new Finalized(false, entry.owner)); // reaped = rolledback (disambiguates the retry)
                    registry.remove(e.getKey(), entry); // only now: until the outcome exists, the status says open
                    reapedCount.incrementAndGet();
                    LOG.info("abandoned remote tx rolled back ({}): {} owner={}",
                            lifetimeExpired ? "lifetime" : "idle", e.getKey(), entry.owner);
                }
            }
        }
        if (!outcomes.isEmpty()) {
            var outcomeDeadline = now - outcomeRetentionMs;
            outcomes.entrySet().removeIf(en -> en.getValue().at < outcomeDeadline);
        }
    }

    /** Takes the transaction for the reaper, unless it finished or a request is using it. */
    private boolean claimExpired(Entry entry) {
        synchronized (entry) {
            if (entry.finished || entry.inUse.get()) {
                return false;
            }
            entry.finished = true;
            return true;
        }
    }

    private static void rollbackQuietly(Entry entry) {
        try {
            entry.scope.setRollbackOnly();
            TransactionScope.resume(entry.scope);
            entry.scope.close();
        } catch (Exception ignore) {
            // best effort — abandoned transaction
        }
    }

    private Entry require(String txId) {
        var entry = registry.get(txId);
        if (entry == null) {
            throw unknown(txId);
        }
        return entry;
    }

    private static UnknownTransactionException unknown(String txId) {
        return new UnknownTransactionException("Unknown or expired remote transaction: " + txId);
    }

    /** If the transaction has an owner (non-null key at begin), requires the operation to present the same key. */
    private static void verifyOwner(String owner, String requesterKey) {
        if (owner != null && !owner.equals(requesterKey)) {
            throw new AccessDeniedException("Remote transaction does not belong to the requester");
        }
    }

    private DataSource dataSource() {
        var ds = dataSourceSupplier != null ? dataSourceSupplier.get() : null;
        if (ds == null) {
            throw new TransactionSystemException("DataSource not initialized for the remote coordinator");
        }
        return ds;
    }

    private static final class Entry {
        final TransactionScope scope;
        /** Opaque owner key (e.g. user id). {@code null} = transaction with no owner (security disabled). */
        final String owner;
        final AtomicBoolean inUse = new AtomicBoolean(false);
        /** Finished (or with a deferred rollback): accepts no more requests. Touched only under the entry's lock. */
        boolean finished;
        final long createdAt = System.currentTimeMillis();
        volatile long lastUsedAt = System.currentTimeMillis();

        Entry(TransactionScope scope, String owner) {
            this.scope = scope;
            this.owner = owner;
        }

        void touch() {
            this.lastUsedAt = System.currentTimeMillis();
        }
    }

    private enum Finish {
        NOW, DEFERRED, ALREADY
    }

    /** Retained outcome of a finished transaction, to make commit/rollback idempotent. */
    private static final class Finalized {
        final boolean committed;
        final String owner;
        final long at = System.currentTimeMillis();

        Finalized(boolean committed, String owner) {
            this.committed = committed;
            this.owner = owner;
        }
    }
}
