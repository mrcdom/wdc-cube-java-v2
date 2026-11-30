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
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.lifecycle.AfterContainer;
import net.jqwik.api.lifecycle.BeforeContainer;

/**
 * Every operation of the repository API, called with bodies and path ids no client of this project sends: the answer
 * is never a server failure (5xx), and afterwards every table still reads.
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
            if (path.getKey().startsWith("/api/repo/")) {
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

    record Call(int operation, String id, String body) {
        @Override
        public String toString() {
            var op = operations.get(operation % operations.size());
            return op[0] + " " + op[1].replace("{id}", id) + " " + (body.length() > 300 ? body.substring(0, 300)
                    + "…(" + body.length() + ")" : body);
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
        // whatever was accepted, every table still reads, through the API and on the server
        env.productRepo().fetch(new ProductCriteria());
        env.userRepo().fetch(new UserCriteria());
        env.purchaseRepo().fetch(new PurchaseCriteria());
        env.purchaseItemRepo().fetch(new PurchaseItemCriteria());
    }

    @Provide
    Arbitrary<List<Call>> calls() {
        var ids = Arbitraries.oneOf(
                Arbitraries.longs()
                        .between(1, 6)
                        .map(String::valueOf),
                Arbitraries.of("0", "-1", "abc", "1.5", "99999999999999999999", "9223372036854775807", " 1",
                        "1e3", "null", "%00", "ç"));
        return Combinators.combine(Arbitraries.integers()
                .between(0, 1000), ids, HostileJson.bodies())
                .as(Call::new)
                .list()
                .ofMinSize(1)
                .ofMaxSize(4);
    }
}
