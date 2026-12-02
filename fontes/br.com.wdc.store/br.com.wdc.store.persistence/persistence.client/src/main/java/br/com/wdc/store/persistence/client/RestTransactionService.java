package br.com.wdc.store.persistence.client;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import br.com.wdc.framework.commons.http.HttpTransport;
import br.com.wdc.framework.commons.serialization.JsonStreamReader;
import br.com.wdc.framework.domain.exception.TransactionConflictException;
import br.com.wdc.framework.domain.transaction.AfterCommitTasks;
import br.com.wdc.framework.domain.transaction.TransactionContext;
import br.com.wdc.framework.domain.transaction.TransactionNotAllowedException;
import br.com.wdc.framework.domain.transaction.TransactionRequiredException;
import br.com.wdc.framework.domain.transaction.TransactionService;
import br.com.wdc.framework.domain.transaction.TransactionSystemException;

/**
 * Client-side (REST) implementation of {@link TransactionService} — a client-driven remote coordinator.
 *
 * <p>
 * {@code required} opens a remote transaction (<b>begin</b>, under a {@code txId} the client chose), propagates the {@code txId} (via
 * {@code HttpTransport.setTransactionIdSupplier} → {@code X-Tx-Id} header) on the block's repository calls — which
 * join the same physical transaction on the server — and finishes with <b>commit</b> (normal return, unless
 * {@code setRollbackOnly}) or <b>rollback</b> (exception). That way multiple REST writes become atomic.
 * </p>
 *
 * <p>
 * The current {@code txId} is bound to the thread ({@link ThreadLocal}); nesting {@code required} reuses the active
 * transaction (participates). Single-threaded, like the server coordinator.
 * </p>
 *
 * <p>
 * {@link #afterCommit} stores the task in the current remote transaction; it runs after the remote commit answered
 * successfully, with no remote transaction current.
 * </p>
 *
 * <p>
 * <b>A participant that fails dooms the transaction</b>, even if its caller catches the exception and carries on: the
 * owner rolls back and throws {@link TransactionSystemException} instead of returning the block's result. Only an
 * explicit {@code setRollbackOnly} rolls back without throwing. Same as the local transaction
 * ({@code TransactionServiceImpl}).
 * </p>
 *
 * <p>
 * <b>A commit whose answer is lost</b> ({@link NoResponseException}: no answer, or a gateway's 502/504 in its place)
 * may have committed, and one refused as a conflict may be being finished: the client asks the server
 * ({@code GET /api/tx/status}). Committed is a success, {@code afterCommit} tasks included; still open is rolled back
 * — and if the server refuses the rollback as being finished, the client asks again until the outcome shows —
 * otherwise it fails. Any other error the server answered is final.
 * </p>
 */
public final class RestTransactionService implements TransactionService {

    /**
     * Active remote transaction, bound to the thread. Isolation between concurrent flows relies on an
     * <b>invariant</b>: each independent user action runs on its own thread. In the backend and in JVM clients this is
     * trivial (real threads). In the browser (TeaVM, single-threaded with an event loop) it holds too <b>because</b> (1)
     * each action is dispatched on its own green thread (e.g. {@code safeAction} → {@code new Thread().start()}) and
     * (2) TeaVM's {@code ThreadLocal} is per-thread (stored by {@code currentThread().key}). So if a {@code required}
     * block suspends on an XHR and another action runs on the event loop, that action reads its own {@code CURRENT}
     * (empty) and does <b>not</b> inherit the suspended {@code txId}. <b>Careful when refactoring:</b> running actions
     * inline on the main thread or reusing threads from a pool would break this isolation.
     */
    private static final ThreadLocal<TxState> CURRENT = new ThreadLocal<>();
    /**
     * The transaction a {@code notSupported} block set aside, on this thread: a {@code requiresNew} inside the block
     * still runs beside it on the server — it would otherwise wait for the user's turn, which that one holds.
     */
    private static final ThreadLocal<TxState> SET_ASIDE = new ThreadLocal<>();
    /** How many times, and how far apart, a client asks for the outcome of a transaction the server is finishing. */
    private static final int OUTCOME_POLLS = 10;
    private static final long OUTCOME_POLL_MS = 200;
    private static final TransactionContext NO_TX = new NoTxContext();
    private static final String PARTICIPANT_FAILED = "The transaction was rolled back: a call inside it failed.";

    private final HttpTransport transport;

    public RestTransactionService(HttpTransport transport) {
        this.transport = transport;
        // The transport sends X-Tx-Id whenever there is an active remote transaction on this thread.
        transport.setTransactionIdSupplier(() -> {
            var state = CURRENT.get();
            return state != null ? state.txId : null;
        });
    }

    // :: REQUIRED

    @Override
    public void required(Consumer<TransactionContext> work) {
        requiredCall(toFunction(work));
    }

    @Override
    public <T> T requiredCall(Function<TransactionContext, T> work) {
        var existing = CURRENT.get();
        if (existing != null) {
            return participate(existing, work); // already in a remote transaction
        }
        return runInNewTx(work, null);
    }

    // :: REQUIRES_NEW

    @Override
    public void requiresNew(Consumer<TransactionContext> work) {
        requiresNewCall(toFunction(work));
    }

    @Override
    public <T> T requiresNewCall(Function<TransactionContext, T> work) {
        var outer = CURRENT.get();
        if (outer != null) {
            CURRENT.remove(); // suspend: inner calls do not carry the outer txId
        }
        // beside the outer one — current, or set aside by notSupported — named to the server: it does not wait for the
        // user's turn, which the outer holds
        var beside = outer != null ? outer : SET_ASIDE.get();
        try {
            return runInNewTx(work, beside != null ? beside.txId : null);
        } finally {
            if (outer != null) {
                CURRENT.set(outer);
            }
        }
    }

    // :: MANDATORY

    @Override
    public void mandatory(Consumer<TransactionContext> work) {
        mandatoryCall(toFunction(work));
    }

    @Override
    public <T> T mandatoryCall(Function<TransactionContext, T> work) {
        var state = CURRENT.get();
        if (state == null) {
            throw new TransactionRequiredException("mandatory: no active remote transaction");
        }
        return participate(state, work);
    }

    // :: SUPPORTS

    @Override
    public void supports(Consumer<TransactionContext> work) {
        supportsCall(toFunction(work));
    }

    @Override
    public <T> T supportsCall(Function<TransactionContext, T> work) {
        var state = CURRENT.get();
        return state != null ? participate(state, work) : work.apply(NO_TX);
    }

    // :: NOT_SUPPORTED

    @Override
    public void notSupported(Consumer<TransactionContext> work) {
        notSupportedCall(toFunction(work));
    }

    @Override
    public <T> T notSupportedCall(Function<TransactionContext, T> work) {
        var outer = CURRENT.get();
        var setAside = SET_ASIDE.get();
        if (outer != null) {
            CURRENT.remove(); // suspend: inner calls carry no txId
            SET_ASIDE.set(outer);
        }
        try {
            return work.apply(NO_TX);
        } finally {
            if (outer != null) {
                CURRENT.set(outer);
                if (setAside != null) {
                    SET_ASIDE.set(setAside);
                } else {
                    SET_ASIDE.remove();
                }
            }
        }
    }

    // :: NEVER

    @Override
    public void never(Consumer<TransactionContext> work) {
        neverCall(toFunction(work));
    }

    @Override
    public <T> T neverCall(Function<TransactionContext, T> work) {
        if (CURRENT.get() != null) {
            throw new TransactionNotAllowedException("never: there is an active remote transaction");
        }
        return work.apply(NO_TX);
    }

    // :: After commit

    @Override
    public void afterCommit(Runnable task) {
        var state = CURRENT.get();
        if (state != null) {
            state.afterCommit.add(task);
        } else {
            AfterCommitTasks.runAll(List.of(task));
        }
    }

    // -------------------------------------------------------------------------

    /** Runs a block that joined the current transaction: if it fails, the transaction is doomed. */
    private static <T> T participate(TxState state, Function<TransactionContext, T> work) {
        try {
            return work.apply(state);
        } catch (RuntimeException | Error e) {
            state.failed = true;
            throw e;
        }
    }

    private <T> T runInNewTx(Function<TransactionContext, T> work, String parentTxId) {
        var state = new TxState(remoteBegin(parentTxId));
        CURRENT.set(state);
        T result;
        List<Runnable> afterCommit = List.of();
        try {
            result = work.apply(state);
            if (state.isRollbackOnly()) {
                remoteRollback();
            } else {
                commit();
                afterCommit = state.afterCommit.drain();
            }
        } catch (RuntimeException | Error e) {
            remoteRollbackQuietly();
            throw e;
        } finally {
            CURRENT.remove();
        }
        if (state.failed) {
            // a participant failed and the block carried on: it was rolled back, so the result is not a success
            throw new TransactionSystemException(PARTICIPANT_FAILED);
        }
        AfterCommitTasks.runAll(afterCommit);
        return result;
    }

    /**
     * The remote commit. When its answer is lost (no answer, or a gateway's in its place) or is a conflict — the server
     * may be finishing it right now, or it rolled back — the server is asked for the outcome: committed is a success;
     * otherwise the original failure stands (and the caller rolls back what may still be open).
     */
    private void commit() {
        try {
            remoteCommit();
        } catch (NoResponseException | TransactionConflictException failed) {
            if (!"committed".equals(outcome())) {
                throw failed;
            }
        }
    }

    /**
     * The outcome of the current transaction, as the server knows it. Still open, it is rolled back here — if the server
     * takes the rollback, it was open, and is rolled back now; if it refuses it as being finished, the server is in the
     * middle of the commit, and is asked again, a few times, until the outcome shows.
     */
    private String outcome() {
        var status = remoteStatusQuietly();
        if (!"open".equals(status)) {
            return status;
        }
        try {
            remoteRollback();
            return "rolledback";
        } catch (TransactionConflictException beingFinished) {
            for (int i = 0; i < OUTCOME_POLLS; i++) {
                pause(OUTCOME_POLL_MS);
                status = remoteStatusQuietly();
                if (!"open".equals(status)) {
                    return status;
                }
            }
            return status;
        } catch (RuntimeException noAnswer) {
            return status;
        }
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** The server's state of the current transaction ({@code open}, {@code committed}, ...); {@code null} with no answer. */
    private String remoteStatusQuietly() {
        try {
            var bytes = transport.getBytes("/api/tx/status"); // authenticated, and carries X-Tx-Id
            if (bytes == null) {
                return null;
            }
            var reader = new JsonStreamReader(new String(bytes, StandardCharsets.UTF_8));
            reader.beginObject();
            String status = null;
            while (reader.hasNext()) {
                if ("status".equals(reader.nextName())) {
                    status = reader.nextString();
                } else {
                    reader.skipValue();
                }
            }
            reader.endObject();
            return status;
        } catch (RuntimeException noAnswer) {
            return null;
        }
    }

    /**
     * Opens the remote transaction under an id this client chose. When the begin gets no answer — or a gateway's in its
     * place — the server may have opened it: it is rolled back by that id (on a server where it never arrived, the id is
     * recorded as rolled back, and a begin arriving late is refused), and the block fails.
     */
    private String remoteBegin(String parentTxId) {
        var chosen = transport.newId();
        var body = parentTxId == null ? "{\"txId\":\"" + chosen + "\"}"
                : "{\"txId\":\"" + chosen + "\",\"parentTxId\":\"" + parentTxId + "\"}";
        String response;
        try {
            response = transport.postJson("/api/tx/begin", body);
        } catch (NoResponseException lost) {
            CURRENT.set(new TxState(chosen));
            try {
                remoteRollbackQuietly();
            } finally {
                CURRENT.remove();
            }
            throw lost;
        }
        var reader = new JsonStreamReader(response);
        reader.beginObject();
        var txId = (String) null;
        while (reader.hasNext()) {
            if ("txId".equals(reader.nextName())) {
                txId = reader.nextString();
            } else {
                reader.skipValue();
            }
        }
        reader.endObject();
        if (!chosen.equals(txId)) {
            throw new TransactionSystemException("begin answered another transaction id: " + txId);
        }
        return txId;
    }

    /** The txId goes in the X-Tx-Id header (transport), since CURRENT is still set during commit/rollback. */
    private void remoteCommit() {
        transport.postJson("/api/tx/commit", "{}");
    }

    private void remoteRollback() {
        transport.postJson("/api/tx/rollback", "{}");
    }

    private void remoteRollbackQuietly() {
        try {
            remoteRollback();
        } catch (RuntimeException ignore) {
            // best effort: the work's original exception is the one that matters
        }
    }

    private static <T> Function<TransactionContext, T> toFunction(Consumer<TransactionContext> work) {
        return tx -> {
            work.accept(tx);
            return null;
        };
    }

    /** Handle of an active remote transaction. */
    private static final class TxState implements TransactionContext {
        final String txId;
        final AfterCommitTasks afterCommit = new AfterCommitTasks();
        /** Rollback requested: rolled back without throwing. */
        boolean rollbackOnly;
        /** Doomed by a participant that failed: rolled back, and the owner throws. */
        boolean failed;

        TxState(String txId) {
            this.txId = txId;
        }

        @Override
        public void setRollbackOnly() {
            this.rollbackOnly = true;
        }

        @Override
        public boolean isRollbackOnly() {
            return rollbackOnly || failed;
        }

        @Override
        public boolean isActive() {
            return true;
        }
    }

    /** Handle passed when there is no transaction (supports/notSupported/never without an active tx). */
    private static final class NoTxContext implements TransactionContext {
        @Override
        public void setRollbackOnly() {
            throw new IllegalStateException("setRollbackOnly: no active remote transaction in this scope");
        }

        @Override
        public boolean isRollbackOnly() {
            return false;
        }

        @Override
        public boolean isActive() {
            return false;
        }
    }
}
