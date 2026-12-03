package br.com.wdc.store.persistence.rest;

import java.util.Map;

import br.com.wdc.framework.commons.serialization.InputCoerceUtils;
import br.com.wdc.framework.commons.serialization.JsonStreamReader;
import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.framework.domain.security.SecurityContext;
import br.com.wdc.framework.persistence.transaction.RemoteTransactionCoordinator;
import br.com.wdc.store.persistence.rest.doc.Doc;
import br.com.wdc.store.persistence.rest.security.SecurityEnforcer;
import io.javalin.config.JavalinConfig;
import io.javalin.http.Context;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.HeaderParameter;
import io.swagger.v3.oas.models.responses.ApiResponses;

/**
 * Endpoints of the <b>client-driven remote transaction</b>: {@code begin}/{@code commit}/{@code rollback}.
 *
 * <p>
 * The client opens a transaction under an id of its own ({@code begin} with {@code txId}), sends the {@code txId} in the {@value #TX_HEADER} header
 * on subsequent calls, reads and writes (which join the same physical transaction on the server) and finishes with
 * {@code commit} or {@code rollback}.
 * </p>
 *
 * <p>
 * <b>Security:</b> the endpoints require authentication (filter on {@code /api/tx/*}). Ownership of the transaction is
 * held by the {@link RemoteTransactionCoordinator} itself: the user's identity (id) is passed as {@code ownerKey} on
 * {@code begin} and revalidated by the coordinator on resume/commit/rollback — another user cannot use it. There is no
 * ownership state here (the whole lifecycle, incl. the reaper, belongs to the coordinator).
 * </p>
 */
public final class TxApiController {

    public static final String TX_HEADER = "X-Tx-Id";

    /**
     * Opaque identifier of the client context that demarcates transactions — a browser tab, an app instance — generated
     * by the client and sent on every call. With the user, it is the owner of the remote transactions: two tabs of one
     * user each own theirs.
     */
    public static final String CLIENT_HEADER = "X-Client-Id";

    private TxApiController() {
        // NOOP
    }

    public static void configure(JavalinConfig config, String prefix) {
        config.routes.post(prefix + "/api/tx/begin", TxApiController::begin);
        config.routes.post(prefix + "/api/tx/commit", TxApiController::commit);
        config.routes.post(prefix + "/api/tx/rollback", TxApiController::rollback);
        config.routes.get(prefix + "/api/tx/status", TxApiController::status);
    }

    /** The operations of {@code /api/tx/*} in the API's document. */
    public static void openApi(OpenAPI api, String prefix) {
        api.path(prefix + "/api/tx/begin", new PathItem().post(new Operation()
                .addTagsItem("transaction")
                .summary("Begin a remote transaction under the id the client chose")
                .description("The same begin again is the transaction already open. An id another client holds, or one"
                        + " already finished, is refused (409). A user has one transaction at a time: another begin"
                        + " waits its turn, and gives up with 429.")
                .security(Doc.BEARER)
                .requestBody(Doc.body("#/components/schemas/TxBeginRequest"))
                .responses(new ApiResponses()
                        .addApiResponse("200", Doc.ok("#/components/schemas/TxBeginResponse"))
                        .addApiResponse("400", Doc.badRequest())
                        .addApiResponse("401", Doc.unauthorized())
                        .addApiResponse("403", Doc.forbidden())
                        .addApiResponse("409", Doc.conflict())
                        .addApiResponse("429", Doc.tooManyRequests()))));
        api.path(prefix + "/api/tx/commit", new PathItem().post(finishing("Commit the remote transaction")));
        api.path(prefix + "/api/tx/rollback", new PathItem().post(finishing(
                "Roll back the remote transaction (one never begun is recorded as rolled back)")));
        api.path(prefix + "/api/tx/status", new PathItem().get(new Operation()
                .addTagsItem("transaction")
                .summary("The state of a remote transaction: open, committed, rolledback or unknown")
                .description("Tells a client whose commit got no answer whether it was carried out.")
                .security(Doc.BEARER)
                .addParametersItem(txIdHeader())
                .responses(new ApiResponses()
                        .addApiResponse("200", Doc.ok("#/components/schemas/TxStatus"))
                        .addApiResponse("400", Doc.badRequest())
                        .addApiResponse("401", Doc.unauthorized())
                        .addApiResponse("403", Doc.forbidden()))));
    }

    private static Operation finishing(String summary) {
        return new Operation()
                .addTagsItem("transaction")
                .summary(summary)
                .security(Doc.BEARER)
                .addParametersItem(txIdHeader())
                .responses(new ApiResponses()
                        .addApiResponse("200", Doc.ok("#/components/schemas/TxStatus"))
                        .addApiResponse("400", Doc.badRequest())
                        .addApiResponse("401", Doc.unauthorized())
                        .addApiResponse("403", Doc.forbidden())
                        .addApiResponse("409", Doc.conflict())
                        .addApiResponse("410", Doc.gone()));
    }

    private static HeaderParameter txIdHeader() {
        return (HeaderParameter) new HeaderParameter()
                .name(TX_HEADER)
                .required(true)
                .description("The id the transaction was begun under")
                .schema(new StringSchema());
    }

    /**
     * Opens the transaction under the id the client chose ({@code {"txId": "<uuid>"}}): a begin whose answer is lost
     * leaves no transaction the client cannot name and roll back.
     */
    private static void begin(Context ctx) {
        SecurityEnforcer.requireAuthenticated();
        var request = BeginRequest.of(ctx.body());
        var txId = coordinator().begin(request.txId(), currentOwnerKey(ctx), currentPrincipal(ctx),
                request.parentTxId());
        ctx.json(Map.of("txId", txId));
    }

    /** {@code {"txId": "<uuid>", "parentTxId": "<the open one, for a requiresNew>"}}. */
    private record BeginRequest(String txId, String parentTxId) {

        static BeginRequest of(String body) {
            var reader = new JsonStreamReader(body == null || body.isBlank() ? "{}" : body);
            String txId = null;
            String parentTxId = null;
            reader.beginObject();
            while (reader.hasNext()) {
                switch (reader.nextName()) {
                    case "txId" -> txId = InputCoerceUtils.asString(reader);
                    case "parentTxId" -> parentTxId = InputCoerceUtils.asString(reader);
                    default -> reader.skipValue();
                }
            }
            reader.endObject();
            if (txId == null) {
                throw new InvalidRequestException("Missing txId: the client names the transaction it begins");
            }
            return new BeginRequest(txId, parentTxId);
        }
    }

    /**
     * Who a transaction counts against: the user, whatever client (tab, app) opens it — {@code "user:<id>"}; without
     * security, the client ({@code "anon:<client>"}); {@code null} when there is neither. A user has its one transaction
     * at a time, and the begins of its other clients wait their turn: varying {@value #CLIENT_HEADER} does not open more.
     */
    static String currentPrincipal(Context ctx) {
        var sc = SecurityContext.CURRENT.get();
        if (sc != null) {
            return "user:" + sc.userId();
        }
        var clientId = ctx.header(CLIENT_HEADER);
        return clientId != null && !clientId.isBlank() ? "anon:" + clientId.trim() : null;
    }

    private static void commit(Context ctx) {
        coordinator().commit(txIdHeader(ctx), currentOwnerKey(ctx));
        ctx.json(Map.of("status", "committed"));
    }

    private static void rollback(Context ctx) {
        coordinator().rollback(txIdHeader(ctx), currentOwnerKey(ctx));
        ctx.json(Map.of("status", "rolledback"));
    }

    /** Queries the state of a transaction (open/committed/rolledback/unknown) — disambiguates a lost response. */
    private static void status(Context ctx) {
        ctx.json(Map.of("status", coordinator().status(txIdHeader(ctx), currentOwnerKey(ctx))));
    }

    /**
     * Opaque transaction owner key for the current requester: the client context ({@value #CLIENT_HEADER}) that
     * demarcates, within the user's namespace.
     * <ul>
     * <li>authenticated → {@code "user:<id>:<client>"}, or {@code "user:<id>"} from a client that sends no
     * {@value #CLIENT_HEADER} — another user's transaction stays out of reach even with its ids;</li>
     * <li>no user (security disabled) → {@code "anon:<client>"}, or {@code null} without the header (each write its
     * own transaction).</li>
     * </ul>
     * The key correlates requests with a transaction, and keeps one client from finishing another's; what each
     * request may do is the security's to decide, per request. Used by begin/commit/rollback/status and by the
     * {@code transactional} decorator (resume, and the guard against a write outside the client's open transaction).
     */
    static String currentOwnerKey(Context ctx) {
        var clientId = ctx.header(CLIENT_HEADER);
        var client = clientId != null && !clientId.isBlank() ? clientId.trim() : null;
        var sc = SecurityContext.CURRENT.get();
        if (sc != null) {
            return client != null ? "user:" + sc.userId() + ":" + client : "user:" + sc.userId();
        }
        return client != null ? "anon:" + client : null;
    }

    private static String txIdHeader(Context ctx) {
        var txId = ctx.header(TX_HEADER);
        if (txId == null || txId.isBlank()) {
            throw new InvalidRequestException("Missing " + TX_HEADER + " header");
        }
        return txId;
    }

    private static RemoteTransactionCoordinator coordinator() {
        var c = RemoteTransactions.COORDINATOR.get();
        if (c == null) {
            throw new IllegalStateException("Remote transaction coordinator not initialized");
        }
        return c;
    }
}
