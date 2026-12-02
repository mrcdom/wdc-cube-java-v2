package br.com.wdc.store.persistence.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.Supplier;

import br.com.wdc.framework.commons.http.HttpTransport;
import br.com.wdc.framework.commons.serialization.InputCoerceUtils;
import br.com.wdc.framework.commons.serialization.JsonStreamReader;
import okhttp3.ConnectionPool;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;

/**
 * {@link HttpTransport} implementation using OkHttp.
 *
 * <p>
 * An authenticated call refused with 401 — its access token expired — renews the session through the
 * {@linkplain #setSessionRenewer renewer} and is repeated once, with the new token; when the session cannot be renewed,
 * the refusal rises. A call that sent no token is not renewed.
 * </p>
 *
 * <p>
 * <b>A call goes once.</b> OkHttp would send a call again, on its own, when the connection it reused drops before the
 * response — but the server may have carried the call out, and a write would then be made twice (a row inserted twice,
 * in a transaction that commits). A call that got no response rises as {@link NoResponseException}, whose caller knows
 * it may have been carried out. So that a connection is not reused after the server closed it for being idle (the
 * case that retry was for), the pool keeps one idle for less time than the server does.
 * </p>
 */
public class OkHttpTransport implements HttpTransport {

    private static final MediaType JSON_MEDIA_TYPE = MediaType.parse("application/json; charset=utf-8");
    private static final MediaType BINARY_MEDIA_TYPE = MediaType.parse("application/octet-stream");
    /** How long an idle connection is kept: under the server's idle timeout (Jetty's 30 seconds). */
    private static final long IDLE_CONNECTION_SECONDS = 20;

    private final String baseUrl;
    private final OkHttpClient client;
    private final AtomicReference<Supplier<String>> accessTokenSupplier = new AtomicReference<>();
    private final AtomicReference<Supplier<String>> txIdSupplier = new AtomicReference<>();
    private final AtomicReference<Predicate<String>> sessionRenewer = new AtomicReference<>();
    /** Client session id (per instance = per app), sent in X-Client-Id to identify the owner of anonymous transactions. */
    private final String clientId = java.util.UUID.randomUUID().toString();

    public OkHttpTransport(String baseUrl) {
        this.baseUrl = baseUrl;
        this.client = new OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .connectionPool(new ConnectionPool(5, IDLE_CONNECTION_SECONDS, TimeUnit.SECONDS))
                .build();
    }

    @Override
    public void setAccessTokenSupplier(Supplier<String> tokenSupplier) {
        this.accessTokenSupplier.set(tokenSupplier);
    }

    @Override
    public void setTransactionIdSupplier(Supplier<String> txIdSupplier) {
        this.txIdSupplier.set(txIdSupplier);
    }

    @Override
    public void setSessionRenewer(Predicate<String> renewer) {
        this.sessionRenewer.set(renewer);
    }

    @Override
    public String postJson(String path, String body) {
        return send("POST", path, json(body), Auth.SESSION, null).text();
    }

    @Override
    public String postJsonNullable(String path, String body) {
        var reply = send("POST", path, json(body), Auth.SESSION, null, 404);
        return reply.status() == 404 ? null : reply.text();
    }

    @Override
    public String postJsonPublic(String path, String body) {
        return send("POST", path, json(body), Auth.NONE, null).text();
    }

    @Override
    public String postJsonWithAuth(String path, String body, String token) {
        return send("POST", path, json(body), Auth.GIVEN, token).text();
    }

    @Override
    public String getJson(String path) {
        return send("GET", path, null, Auth.NONE, null).text();
    }

    /** {@code null} for 204 (nothing there, such as a product without an image); a 404 rises as NotFoundException. */
    @Override
    public byte[] getBytes(String path) {
        var reply = send("GET", path, null, Auth.SESSION, null, 204);
        return reply.status() == 204 ? null : reply.body(); // NOSONAR S1168 — null means "no content", distinct from empty
    }

    @Override
    public boolean putBytes(String path, byte[] data) {
        var responseBody = send("PUT", path, RequestBody.create(data, BINARY_MEDIA_TYPE), Auth.SESSION, null).text();
        if (responseBody == null || responseBody.isEmpty()) {
            return false;
        }
        var reader = new JsonStreamReader(responseBody);
        reader.beginObject();
        boolean success = false;
        while (reader.hasNext()) {
            switch (reader.nextName()) {
                case "success" -> success = Boolean.TRUE.equals(InputCoerceUtils.asBoolean(reader));
                default -> reader.skipValue();
            }
        }
        reader.endObject();
        return success;
    }

    // -------------------------------------------------------------------------

    /** How a call authenticates: the session's token (renewed on 401), a token given, or none. */
    private enum Auth {
        SESSION, GIVEN, NONE
    }

    private record Reply(int status, byte[] body) {
        String text() {
            return body != null ? new String(body, StandardCharsets.UTF_8) : null;
        }
    }

    /**
     * Sends the call; a status outside 2xx rises as the server's exception ({@link HttpFailure}), except the ones
     * {@code passing} lets through. An authenticated call refused with 401 renews the session and is repeated once.
     */
    private Reply send(String method, String path, RequestBody body, Auth auth, String givenToken, int... passing) {
        var token = auth == Auth.SESSION ? sessionToken() : givenToken;
        var inSession = auth == Auth.SESSION;
        var reply = execute(method, path, body, token, inSession);
        if (reply.status() == 401 && inSession && token != null && renewSession(token)) {
            reply = execute(method, path, body, sessionToken(), true);
        }
        if (reply.status() / 100 != 2 && !passes(reply.status(), passing)) {
            throw HttpFailure.of(reply.status(), reply.text());
        }
        return reply;
    }

    /** One HTTP exchange; the remote transaction's id goes only on the session's calls (the repository API). */
    private Reply execute(String method, String path, RequestBody body, String token, boolean inSession) {
        var builder = new Request.Builder()
                .url(baseUrl + path)
                .method(method, body)
                .header("X-Client-Id", clientId)
                // the call's own id: a write the server carries out once per id, however many times it arrives
                .header("X-Request-Id", newId());
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        var txId = inSession ? supplied(txIdSupplier) : null;
        if (txId != null) {
            builder.header("X-Tx-Id", txId);
        }
        try (var response = client.newCall(builder.build())
                .execute()) {
            var responseBody = response.body();
            return new Reply(response.code(), responseBody != null ? responseBody.bytes() : null);
        } catch (IOException e) {
            throw new NoResponseException(method + " " + path, e);
        }
    }

    private boolean renewSession(String refused) {
        var renewer = sessionRenewer.get();
        return renewer != null && renewer.test(refused);
    }

    private String sessionToken() {
        return supplied(accessTokenSupplier);
    }

    private static String supplied(AtomicReference<Supplier<String>> holder) {
        var supplier = holder.get();
        return supplier != null ? supplier.get() : null;
    }

    private static boolean passes(int status, int... passing) {
        for (var each : passing) {
            if (each == status) {
                return true;
            }
        }
        return false;
    }

    private static RequestBody json(String body) {
        return RequestBody.create(body, JSON_MEDIA_TYPE);
    }
}
