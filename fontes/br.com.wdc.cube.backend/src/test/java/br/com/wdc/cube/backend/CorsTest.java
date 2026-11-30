package br.com.wdc.cube.backend;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import org.junit.After;
import org.junit.Test;

import br.com.wdc.cube.backend.BackendServer.CorsSettings;
import io.javalin.Javalin;

/**
 * CORS: an origin allowed gets the headers that let its page read the response; one not allowed gets none — the
 * browser then keeps the response from the page — but is not refused, so a request that is not a browser's reading
 * across origins still works.
 */
public class CorsTest {

    private static final List<String> HOSTS = List.of("tauri://localhost", "https://store.example.com",
            "http://localhost:8080", "*.example.org", "shop.example.net");

    private Javalin app;

    @After
    public void tearDown() {
        if (app != null) {
            app.stop();
        }
    }

    // :: which origins

    @Test
    public void allowsTheListedOrigins() {
        assertTrue(Cors.allows("https://store.example.com", HOSTS));
        assertTrue(Cors.allows("HTTPS://Store.Example.com", HOSTS));
        assertTrue(Cors.allows("http://localhost:8080", HOSTS));
        assertTrue(Cors.allows("tauri://localhost", HOSTS));
        assertTrue("a host without a scheme means https", Cors.allows("https://shop.example.net", HOSTS));
        assertTrue("*. allows the subdomains", Cors.allows("https://a.b.example.org", HOSTS));
    }

    @Test
    public void refusesTheOthers() {
        assertFalse(Cors.allows("http://store.example.com", HOSTS));
        assertFalse(Cors.allows("https://store.example.com:8443", HOSTS));
        assertFalse(Cors.allows("http://localhost:3000", HOSTS));
        assertFalse(Cors.allows("http://shop.example.net", HOSTS));
        assertFalse("the domain itself is not its subdomain", Cors.allows("https://example.org", HOSTS));
        assertFalse(Cors.allows("https://evilexample.org", HOSTS));
        assertFalse(Cors.allows("null", HOSTS));
        assertFalse(Cors.allows(null, HOSTS));
    }

    // :: over HTTP

    @Test
    public void anAllowedOrigin_getsTheHeaders() throws Exception {
        var port = start(new CorsSettings(false, HOSTS, true));

        var response = get(port, "https://store.example.com");

        assertEquals(200, response.statusCode());
        assertEquals("https://store.example.com", header(response, "Access-Control-Allow-Origin"));
        assertEquals("true", header(response, "Access-Control-Allow-Credentials"));
    }

    /** Not a 400: the request is served, without the headers that would let a page of that origin read it. */
    @Test
    public void anOriginNotAllowed_isServedWithoutTheHeaders() throws Exception {
        var port = start(new CorsSettings(false, HOSTS, true));

        var response = get(port, "https://evil.example.com");

        assertEquals(200, response.statusCode());
        assertEquals("pong", response.body());
        assertEquals(null, header(response, "Access-Control-Allow-Origin"));
    }

    @Test
    public void thePreflightOfAnAllowedOrigin_isAnswered() throws Exception {
        var port = start(new CorsSettings(false, HOSTS, true));

        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/ping"))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", "https://store.example.com")
                .header("Access-Control-Request-Method", "PUT")
                .header("Access-Control-Request-Headers", "authorization, x-tx-id")
                .build();
        HttpResponse<String> response;
        try (var http = HttpClient.newHttpClient()) {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        }

        assertTrue(String.valueOf(response.statusCode()), response.statusCode() / 100 == 2);
        assertEquals("https://store.example.com", header(response, "Access-Control-Allow-Origin"));
        assertTrue(header(response, "Access-Control-Allow-Methods").contains("PUT"));
        assertEquals("authorization, x-tx-id", header(response, "Access-Control-Allow-Headers"));
    }

    @Test
    public void allowAll_reflectsAnyOrigin() throws Exception {
        var port = start(new CorsSettings(true, List.of(), true));

        var response = get(port, "https://anywhere.example.com");

        assertEquals("https://anywhere.example.com", header(response, "Access-Control-Allow-Origin"));
    }

    // -------------------------------------------------------------------------

    private int start(CorsSettings settings) {
        var cors = new Cors(settings);
        app = Javalin.create(config -> {
            cors.configure(config);
            config.routes.get("/ping", ctx -> ctx.result("pong"));
        });
        app.start("127.0.0.1", 0);
        return app.port();
    }

    private static HttpResponse<String> get(int port, String origin) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/ping"))
                .header("Origin", origin)
                .build();
        try (var http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    private static String header(HttpResponse<?> response, String name) {
        return response.headers()
                .firstValue(name)
                .orElse(null);
    }
}
