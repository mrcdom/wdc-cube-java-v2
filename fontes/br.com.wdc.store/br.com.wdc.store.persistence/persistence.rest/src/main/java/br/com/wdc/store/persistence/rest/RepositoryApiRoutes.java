package br.com.wdc.store.persistence.rest;

import br.com.wdc.framework.commons.serialization.InvalidInputException;
import br.com.wdc.framework.domain.exception.AccessDeniedException;
import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.framework.domain.exception.NotFoundException;
import br.com.wdc.framework.domain.exception.TransactionConflictException;
import br.com.wdc.framework.domain.exception.TooManyRequestsException;
import br.com.wdc.framework.domain.security.AuthenticationService;
import br.com.wdc.framework.domain.security.SecurityContext;
import br.com.wdc.framework.domain.transaction.UnknownTransactionException;
import br.com.wdc.store.domain.StoreTransactions;
import br.com.wdc.store.persistence.rest.doc.RepositoryApiDocs;
import br.com.wdc.store.persistence.rest.security.SecurityFilter;
import br.com.wdc.framework.domain.transaction.TransactionService;
import io.javalin.config.JavalinConfig;
import io.javalin.http.Context;
import io.javalin.http.Handler;

/**
 * Registers all REST endpoints of the repository API in Javalin.
 * <p>
 * If the {@link AuthenticationService} is initialized (via {@code StoreRepositoryBootstrap.initializeSecurity}),
 * it automatically registers the security filter and the authentication endpoints.
 */
public final class RepositoryApiRoutes {

    private RepositoryApiRoutes() {
        // NOOP
    }

    /**
     * Configures the REST routes with a context prefix.
     * <p>
     * Allows registering the API under {@code /<context>/api/repo/...} so that SPAs served under a context reach the API
     * without CORS.
     */
    public static void configure(JavalinConfig config, String prefix) {
        ApiResponseHeaders.configure(config, prefix);

        // A request whose body the route did not read to the end (a commit, a rollback, a route that refused the
        // request first): the server cannot keep the connection, since the rest of the body may still be on its way, and
        // closes it after the response. It says so in the response, or a client sends its next request on a connection
        // that is already closing, and gets no answer
        config.routes.after(prefix + "/api/*", RepositoryApiRoutes::closeIfBodyUnread);

        var authService = AuthenticationService.BEAN.get();
        if (authService != null) {
            // Public authentication endpoints
            AuthApiController.configure(config, prefix);

            // Security filter for protected endpoints
            var securityFilter = new SecurityFilter();
            config.routes.before(prefix + "/api/repo/*", securityFilter::handle);
            config.routes.after(prefix + "/api/repo/*", ctx -> SecurityContext.CURRENT.remove());
            // Remote transaction endpoints also require authentication
            config.routes.before(prefix + "/api/tx/*", securityFilter::handle);
            config.routes.after(prefix + "/api/tx/*", ctx -> SecurityContext.CURRENT.remove());
        }

        // Exception handler for AccessDeniedException
        config.routes.exception(AccessDeniedException.class, (e, ctx) -> {
            ctx.status(403);
            ctx.json(java.util.Map.of("error", e.getMessage()));
        });

        // What was asked for does not exist (e.g. the image of a product that does not exist) → 404
        config.routes.exception(NotFoundException.class, (e, ctx) -> {
            ctx.status(404);
            ctx.json(java.util.Map.of("error", e.getMessage()));
        });

        // Uninterpretable request (e.g. an ordering name this server does not know) → 400, with the reason in the body
        config.routes.exception(InvalidRequestException.class, (e, ctx) -> {
            ctx.status(400);
            ctx.json(java.util.Map.of("error", e.getMessage()));
        });

        // A body that is not well-formed JSON (or names half of a surrogate pair), or a value of another type or out of
        // range for its field → 400: the request, not the server
        config.routes.exception(InvalidInputException.class, (e, ctx) -> {
            ctx.status(400);
            ctx.json(java.util.Map.of("error", "invalid input: " + e.getMessage()));
        });

        // Transactional state conflict (e.g. a write without X-Tx-Id while a tx is open) → 409, not 403
        config.routes.exception(TransactionConflictException.class, (e, ctx) -> {
            ctx.status(409);
            ctx.json(java.util.Map.of("error", e.getMessage()));
        });

        // A remote transaction this instance does not know (ended, reaped, or held by another instance) → 410
        config.routes.exception(UnknownTransactionException.class, (e, ctx) -> {
            ctx.status(410);
            ctx.json(java.util.Map.of("error", e.getMessage()));
        });

        // Must wait before trying again (the cap on open remote transactions, the sign-in limits) → 429, with the wait
        // in Retry-After and in the body when known
        config.routes.exception(TooManyRequestsException.class, (e, ctx) -> {
            ctx.status(429);
            var seconds = e.retryAfterSeconds();
            if (seconds == null) {
                ctx.json(java.util.Map.of("error", e.getMessage()));
            } else {
                ctx.header("Retry-After", Long.toString(seconds));
                ctx.json(java.util.Map.of("error", e.getMessage(), "retryAfter", seconds));
            }
        });

        // Entity controllers
        UserApiController.configure(config, prefix);
        ProductApiController.configure(config, prefix);
        PurchaseApiController.configure(config, prefix);
        PurchaseItemApiController.configure(config, prefix);
        TxApiController.configure(config, prefix);

        // OpenAPI document — served at GET {prefix}/openapi.json
        config.routes.get(prefix + "/openapi.json", ctx -> {
            ctx.contentType("application/json");
            ctx.result(RepositoryApiDocs.toJson(prefix));
        });
    }

    /**
     * The {@code {id}} of the path, the entity's key.
     *
     * @throws InvalidRequestException (400) if it is not a whole number
     */
    static long pathId(Context ctx) {
        try {
            return Long.parseLong(ctx.pathParam("id"));
        } catch (NumberFormatException e) {
            throw new InvalidRequestException("the id in the path must be a whole number");
        }
    }

    /**
     * Wraps a <b>read</b> handler: with {@value TxApiController#TX_HEADER}, it runs in that remote transaction (it sees
     * the transaction's own writes, and does not wait on the locks the transaction holds); without it, as it is.
     */
    static Handler reading(Handler delegate) {
        return ctx -> {
            var txId = txIdOf(ctx);
            if (txId != null) {
                inRemoteTransaction(ctx, txId, delegate);
                return;
            }
            delegate.handle(ctx);
        };
    }

    /** Marks the response {@code Connection: close} when the request's body was not read to its end. */
    private static void closeIfBodyUnread(Context ctx) throws java.io.IOException {
        if (ctx.req().getContentLengthLong() != 0 && !ctx.req().getInputStream().isFinished()) {
            ctx.header("Connection", "close");
        }
    }

    /**
     * Wraps a <b>write</b> handler in a transaction ({@code TransactionService.required}), so that multiple statements
     * (e.g. purchase + items) commit/roll back atomically. On normal return it commits; on exception it rolls back and
     * rethrows the <b>original</b> exception (type preserved), so that Javalin's exception mappers keep working. If no
     * {@link TransactionService} is registered, it runs directly.
     *
     * <p>
     * With {@value TxApiController#TX_HEADER}, it runs in that remote transaction instead, without finishing it: the
     * boundary belongs to the client.
     * </p>
     *
     * <p>
     * A write runs once per {@value IdempotentWrites#HEADER}: the same request again gets the first one's answer
     * ({@link IdempotentWrites}).
     * </p>
     */
    static Handler transactional(Handler delegate) {
        return ctx -> IdempotentWrites.INSTANCE.run(ctx, TxApiController.currentOwnerKey(ctx), once -> {
            var txId = txIdOf(once);
            if (txId != null) {
                inRemoteTransaction(once, txId, delegate);
                return;
            }

            // No txId, but the requester has an open remote transaction: the X-Tx-Id header got lost on the way.
            // Reject instead of autocommitting this write outside the transaction (which would leave an orphan record,
            // breaking the block's atomicity). Server-side defense of the client's propagation.
            var coordinator = RemoteTransactions.COORDINATOR.get();
            if (coordinator != null) {
                var owner = TxApiController.currentOwnerKey(once);
                if (owner != null && coordinator.hasOpenTransactionForOwner(owner)) {
                    throw new TransactionConflictException("Write without " + TxApiController.TX_HEADER
                            + " while the requester has an open remote transaction — aborted to preserve atomicity");
                }
            }

            // No txId: per-request transaction (isolated atomic write).
            runRequired(once, delegate);
        });
    }

    private static String txIdOf(Context ctx) {
        var txId = ctx.header(TxApiController.TX_HEADER);
        return txId == null || txId.isBlank() ? null : txId;
    }

    /**
     * Client-driven remote transaction: joins the txId's transaction (resume/suspend) without finishing it — the
     * boundary (commit/rollback) belongs to the client, via {@link TxApiController}. The handler runs as a participant,
     * so a request that fails halfway dooms the transaction: what it wrote before failing is not committed by the
     * client's commit, which is refused.
     *
     * <p>
     * On a server without remote transactions the header is refused (400): the client believes it is in a transaction,
     * and the request would run outside it.
     * </p>
     */
    private static void inRemoteTransaction(Context ctx, String txId, Handler delegate) throws Exception {
        var coordinator = RemoteTransactions.COORDINATOR.get();
        if (coordinator == null) {
            throw new InvalidRequestException(
                    TxApiController.TX_HEADER + " sent to a server without remote transactions");
        }
        coordinator.resume(txId, TxApiController.currentOwnerKey(ctx));
        try {
            runRequired(ctx, delegate);
        } finally {
            coordinator.suspend(txId);
        }
    }

    /** Runs the handler in {@code required}: its own transaction, or a participant of the one resumed on the thread. */
    private static void runRequired(Context ctx, Handler delegate) throws Exception {
        var tx = StoreTransactions.BEAN.get();
        if (tx == null) {
            delegate.handle(ctx);
            return;
        }
        try {
            tx.required(t -> {
                try {
                    delegate.handle(ctx);
                } catch (RuntimeException e) {
                    throw e;
                } catch (Exception e) {
                    throw new CheckedFailure(e);
                }
            });
        } catch (CheckedFailure e) {
            throw e.checked;
        }
    }

    /** Carries a handler's checked exception through the transaction, which rethrows it as it was. */
    private static final class CheckedFailure extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final Exception checked;

        CheckedFailure(Exception checked) {
            super(checked);
            this.checked = checked;
        }
    }
}
