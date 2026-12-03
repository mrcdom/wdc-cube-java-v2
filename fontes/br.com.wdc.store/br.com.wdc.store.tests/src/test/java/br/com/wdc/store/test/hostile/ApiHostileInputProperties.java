package br.com.wdc.store.test.hostile;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.google.gson.JsonParser;

import br.com.wdc.store.domain.product.ProductCriteria;
import br.com.wdc.store.domain.purchase.PurchaseCriteria;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemCriteria;
import br.com.wdc.store.domain.user.UserCriteria;
import br.com.wdc.store.test.util.TestEnvironment;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.Tuple;
import net.jqwik.api.lifecycle.AfterContainer;
import net.jqwik.api.lifecycle.BeforeContainer;

/**
 * Every operation of the repository API and of the remote transactions ({@code /api/tx/*}), called with bodies, path
 * ids and headers ({@code X-Tx-Id}, {@code X-Request-Id}, {@code X-Client-Id}) no client of this project sends: the
 * answer is never a server failure (5xx), and afterwards every table still reads.
 *
 * <p>
 * Without security, so that every write is open to the request and its body is read to the end.
 * </p>
 */
class ApiHostileInputProperties {

    private static TestEnvironment env;
    private static List<String[]> operations;
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @BeforeContainer
    static void start() throws Exception {
        env = new TestEnvironment(TestEnvironment.Mode.REST);
        env.start();
        operations = new ArrayList<>();
        var spec = JsonParser.parseString(Files.readString(Path.of("../../../docs/openapi.json").toAbsolutePath()
                .normalize(), StandardCharsets.UTF_8)).getAsJsonObject();
        for (var path : spec.getAsJsonObject("paths").entrySet()) {
            if (path.getKey().startsWith("/api/repo/") || path.getKey().startsWith("/api/tx/")) {
                for (var method : path.getValue().getAsJsonObject().keySet()) {
                    operations.add(new String[] { method.toUpperCase(), path.getKey() });
                }
            }
        }
    }

    @AfterContainer
    static void stop() {
        env.stop();
    }

    /** The values a header of a call may carry; {@code null} leaves the header out. */
    static final List<String> HEADER_VALUES = Arrays.asList(null, "tx-hostile-1", "tx-hostile-2",
            "00000000-0000-0000-0000-000000000000", "", "x".repeat(64), "x".repeat(65), "x".repeat(5000), "a b",
            "<script>", "\\\"quoted\\\"", "../..", "%00", "null", "-1");

    /** The clients the calls come from: the remote transactions' owners, without security. */
    static final List<String> CLIENTS = Arrays.asList(null, "hostile-client-a", "hostile-client-b");

    record Call(int operation, String id, String body, String txId, String requestId, String clientId) {
        @Override
        public String toString() {
            var op = operations.get(operation % operations.size());
            return op[0] + " " + op[1].replace("{id}", id) + " " + (body.length() > 300 ? body.substring(0, 300)
                    + "…(" + body.length() + ")" : body) + headers();
        }

        private String headers() {
            return (txId == null ? "" : " X-Tx-Id=" + shortened(txId))
                    + (requestId == null ? "" : " X-Request-Id=" + shortened(requestId))
                    + (clientId == null ? "" : " X-Client-Id=" + clientId);
        }

        private static String shortened(String value) {
            return value.length() > 40 ? value.substring(0, 40) + "…(" + value.length() + ")" : value;
        }
    }

    @Property(tries = 300)
    void neverAServerFailure_andTheTablesStillRead(@ForAll("calls") List<Call> calls) throws Exception {
        env.resetDatabase();
        for (var call : calls) {
            var op = operations.get(call.operation() % operations.size());
            var path = op[1].replace("{id}", URLEncoder.encode(call.id(), StandardCharsets.UTF_8));
            var builder = HttpRequest.newBuilder(URI.create(env.baseUrl() + path))
                    .header("Content-Type", "application/json");
            if (call.txId() != null) {
                builder.header("X-Tx-Id", call.txId());
            }
            if (call.requestId() != null) {
                builder.header("X-Request-Id", call.requestId());
            }
            if (call.clientId() != null) {
                builder.header("X-Client-Id", call.clientId());
            }
            var request = switch (op[0]) {
                case "GET" -> builder.GET();
                case "PUT" -> builder.PUT(HttpRequest.BodyPublishers.ofString(call.body()));
                default -> builder.method(op[0], HttpRequest.BodyPublishers.ofString(call.body()));
            };
            var response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 500) {
                throw new AssertionError(call + "\n  -> " + response.statusCode() + " " + response.body());
            }
        }
        // what a call left open is finished, so no transaction holds a connection into the next try
        for (var clientId : CLIENTS) {
            for (var txId : HEADER_VALUES) {
                if (clientId != null && txId != null && !txId.isEmpty() && txId.length() <= 64) {
                    HTTP.send(HttpRequest.newBuilder(URI.create(env.baseUrl() + "/api/tx/rollback"))
                            .header("X-Client-Id", clientId)
                            .header("X-Tx-Id", txId)
                            .POST(HttpRequest.BodyPublishers.ofString("{}"))
                            .build(), HttpResponse.BodyHandlers.discarding());
                }
            }
        }
        // whatever was accepted, every table still reads, through the API and on the server
        env.productRepo().fetch(new ProductCriteria());
        env.userRepo().fetch(new UserCriteria());
        env.purchaseRepo().fetch(new PurchaseCriteria());
        env.purchaseItemRepo().fetch(new PurchaseItemCriteria());
    }

    /** A value of each JSON type, and texts no field of this API reads. */
    static final List<String> WRONG_VALUES = List.of("true", "false", "0", "-1", "1.5", "1e400", "\"\"", "\"x\"",
            "\"2026-13-45T99:00:00Z\"", "\"1\"", "[]", "[1]", "{}", "{\"id\":\"x\"}", "null");

    /**
     * Every field of every entity written through the API (the schemas of {@code docs/openapi.json}), with each value
     * of the wrong type: what the generated calls may take hundreds of tries to hit, each one on its own. The id is
     * that of a row the seed holds, so an update reads its body to the end.
     */
    @Example
    void everyFieldWithEveryWrongValue_isNeverAServerFailure() throws Exception {
        env.resetDatabase();
        var spec = JsonParser.parseString(Files.readString(Path.of("../../../docs/openapi.json").toAbsolutePath()
                .normalize(), StandardCharsets.UTF_8)).getAsJsonObject();
        var schemas = spec.getAsJsonObject("components")
                .getAsJsonObject("schemas");
        var failures = new ArrayList<String>();
        for (var path : spec.getAsJsonObject("paths").entrySet()) {
            if (!path.getKey().endsWith("/insert") && !path.getKey().endsWith("/update")) {
                continue;
            }
            var ref = path.getValue()
                    .getAsJsonObject()
                    .getAsJsonObject("post")
                    .getAsJsonObject("requestBody")
                    .getAsJsonObject("content")
                    .getAsJsonObject("application/json")
                    .getAsJsonObject("schema")
                    .get("$ref")
                    .getAsString();
            var fields = schemas.getAsJsonObject(ref.substring(ref.lastIndexOf('/') + 1))
                    .getAsJsonObject("properties")
                    .keySet();
            for (var field : fields) {
                for (var value : WRONG_VALUES) {
                    var body = field.equals("id") ? "{\"id\":" + value + "}"
                            : "{\"id\":1,\"" + field + "\":" + value + "}";
                    var response = HTTP.send(HttpRequest.newBuilder(URI.create(env.baseUrl() + path.getKey()))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(body))
                            .build(), HttpResponse.BodyHandlers.ofString());
                    if (response.statusCode() >= 500) {
                        failures.add("POST " + path.getKey() + " " + body + " -> " + response.statusCode());
                    }
                }
            }
        }
        if (!failures.isEmpty()) {
            throw new AssertionError(String.join("\n", failures));
        }
    }

    @Provide
    Arbitrary<List<Call>> calls() {
        var ids = Arbitraries.oneOf(
                Arbitraries.longs()
                        .between(1, 6)
                        .map(String::valueOf),
                Arbitraries.of("0", "-1", "abc", "1.5", "99999999999999999999", "9223372036854775807", " 1",
                        "1e3", "null", "%00", "ç"));
        var headers = Arbitraries.frequencyOf(
                Tuple.of(3, Arbitraries.just((String) null)),
                Tuple.of(2, Arbitraries.of(HEADER_VALUES)),
                Tuple.of(1, Arbitraries.strings()
                        .withCharRange(' ', '~')
                        .ofMaxLength(80)));
        // a begin names its transaction in the body, with one of the same values the headers carry
        var bodies = Arbitraries.frequencyOf(
                Tuple.of(4, HostileJson.bodies()),
                Tuple.of(1, Arbitraries.of(HEADER_VALUES)
                        .map(txId -> txId == null ? "{\"txId\":null}" : "{\"txId\":\"" + txId + "\"}")));
        return Combinators.combine(Arbitraries.integers()
                .between(0, 1000), ids, bodies, headers, headers, Arbitraries.of(CLIENTS))
                .as(Call::new)
                .list()
                .ofMinSize(1)
                .ofMaxSize(4);
    }
}
