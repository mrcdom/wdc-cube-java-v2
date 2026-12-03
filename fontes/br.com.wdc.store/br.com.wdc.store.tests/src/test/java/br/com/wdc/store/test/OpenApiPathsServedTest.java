package br.com.wdc.store.test;

import static org.junit.Assert.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

import org.junit.ClassRule;
import org.junit.Test;

import com.google.gson.JsonParser;

import br.com.wdc.store.scripts.sgbd.DBReset;
import br.com.wdc.store.test.util.RestSession;
import br.com.wdc.store.test.util.TestEnvironment;

/**
 * Every operation the committed contract ({@code docs/openapi.json}) documents is served at that path, with that
 * method, and answers only statuses the contract documents for it. Comparing the document with the code that generates
 * it cannot tell a path both get wrong, nor a status neither mentions.
 */
public class OpenApiPathsServedTest {

    // with security, as the backend runs: the sign-in routes exist only then (the others answer 401, still served)
    @ClassRule
    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.REST)
            .withSecurity();

    @Test
    public void everyDocumentedOperationIsServed_andAnswersADocumentedStatus() throws Exception {
        var spec = JsonParser.parseString(Files.readString(Path.of("../../../docs/openapi.json").toAbsolutePath()
                .normalize(), StandardCharsets.UTF_8)).getAsJsonObject();
        env.resetDatabase(); // the seed's users, to sign in
        var http = HttpClient.newHttpClient();
        var admin = RestSession.signIn(env, "admin");
        var missing = new ArrayList<String>();
        var undocumented = new ArrayList<String>();

        // without a token, and as the admin (who passes the policy, so the request itself is judged)
        for (var token : new String[] { null, admin.auth().accessToken() }) {
            for (var path : spec.getAsJsonObject("paths").entrySet()) {
                var url = env.baseUrl() + path.getKey().replace("{id}", String.valueOf(DBReset.COFFEE_MAKER_ID));
                for (var operation : path.getValue().getAsJsonObject().entrySet()) {
                    var method = operation.getKey();
                    var body = "put".equals(method)
                            ? HttpRequest.BodyPublishers.ofByteArray(new byte[] { 1 })
                            : HttpRequest.BodyPublishers.ofString("{}");
                    var request = HttpRequest.newBuilder(URI.create(url))
                            .header("Content-Type", "application/json")
                            .method(method.toUpperCase(), "get".equals(method) ? HttpRequest.BodyPublishers.noBody()
                                    : body);
                    if (token != null) {
                        request.header("Authorization", "Bearer " + token);
                    }
                    var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
                    var status = response.statusCode();
                    var call = method.toUpperCase() + " " + path.getKey() + (token == null ? "" : " (admin)") + " -> "
                            + status;
                    // A 404 of the API itself carries a JSON error; one without it is a route the server does not have
                    var json = response.headers()
                            .firstValue("Content-Type")
                            .orElse("")
                            .contains("json");
                    if (status == 404 && !json || status == 405) {
                        missing.add(call);
                        continue;
                    }
                    var documented = operation.getValue()
                            .getAsJsonObject()
                            .getAsJsonObject("responses");
                    if (!documented.has(String.valueOf(status))) {
                        undocumented.add(call + " (documented: " + documented.keySet() + ")");
                    }
                }
            }
        }

        assertTrue("documented but not served: " + missing, missing.isEmpty());
        assertTrue("answered with a status the contract does not document: " + undocumented, undocumented.isEmpty());
    }
}
