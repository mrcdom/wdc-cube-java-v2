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
import br.com.wdc.store.test.util.TestEnvironment;

/**
 * Every operation the committed contract ({@code docs/openapi.json}) documents is served at that path, with that
 * method. Comparing the document with the code that generates it cannot tell a path both get wrong.
 */
public class OpenApiPathsServedTest {

    // with security, as the backend runs: the sign-in routes exist only then (the others answer 401, still served)
    @ClassRule
    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.REST)
            .withSecurity();

    @Test
    public void everyDocumentedOperationIsServed() throws Exception {
        var spec = JsonParser.parseString(Files.readString(Path.of("../../../docs/openapi.json").toAbsolutePath()
                .normalize(), StandardCharsets.UTF_8)).getAsJsonObject();
        var http = HttpClient.newHttpClient();
        var missing = new ArrayList<String>();

        for (var path : spec.getAsJsonObject("paths").entrySet()) {
            var url = env.baseUrl() + path.getKey().replace("{id}", String.valueOf(DBReset.COFFEE_MAKER_ID));
            for (var method : path.getValue().getAsJsonObject().keySet()) {
                var body = "put".equals(method)
                        ? HttpRequest.BodyPublishers.ofByteArray(new byte[] { 1 })
                        : HttpRequest.BodyPublishers.ofString("{}");
                var request = HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .method(method.toUpperCase(), "get".equals(method) ? HttpRequest.BodyPublishers.noBody() : body)
                        .build();
                var response = http.send(request, HttpResponse.BodyHandlers.ofString());
                // A 404 of the API itself carries a JSON error; one without it is a route the server does not have
                var json = response.headers().firstValue("Content-Type").orElse("").contains("json");
                if (response.statusCode() == 404 && !json || response.statusCode() == 405) {
                    missing.add(method.toUpperCase() + " " + path.getKey() + " -> " + response.statusCode());
                }
            }
        }

        assertTrue("documented but not served: " + missing, missing.isEmpty());
    }
}
