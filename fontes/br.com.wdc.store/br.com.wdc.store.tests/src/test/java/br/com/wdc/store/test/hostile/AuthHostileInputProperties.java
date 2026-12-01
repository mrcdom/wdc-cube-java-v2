package br.com.wdc.store.test.hostile;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import br.com.wdc.store.domain.StoreConfig;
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
 * The sign-in endpoints called with bodies no client sends, and the repository API called with tokens nobody issued:
 * never a server failure (5xx), and a forged token never reads anything.
 */
class AuthHostileInputProperties {

    private static TestEnvironment env;
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private static int limitBefore;

    @BeforeContainer
    static void start() {
        // without the per-address limit: under it, most calls would be a 429 that never reads the body
        limitBefore = StoreConfig.getAuthRequestsPerMinute();
        StoreConfig.Internals.setAuthRequestsPerMinute(0);
        env = new TestEnvironment(TestEnvironment.Mode.REST)
                .withSecurity();
        env.start();
        env.resetDatabase();
    }

    @AfterContainer
    static void stop() {
        env.stop();
        StoreConfig.Internals.setAuthRequestsPerMinute(limitBefore);
    }

    static final List<String> AUTH = List.of("/api/auth/challenge", "/api/auth/login", "/api/auth/refresh",
            "/api/auth/logout");

    record SignIn(int endpoint, String body) {
        @Override
        public String toString() {
            return AUTH.get(endpoint) + " " + (body.length() > 200 ? body.substring(0, 200) + "…" : body);
        }
    }

    @Property(tries = 300)
    void signIn_neverAServerFailure(@ForAll("signIns") SignIn call) throws Exception {
        var response = HTTP.send(HttpRequest.newBuilder(URI.create(env.baseUrl() + AUTH.get(call.endpoint())))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(call.body()))
                .build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() >= 500 || response.statusCode() == 429) {
            // a 429 here would mean the limit was on, and the body never read
            throw new AssertionError(call + "\n  -> " + response.statusCode() + " " + response.body());
        }
    }

    @Property(tries = 300)
    void aForgedToken_readsNothing(@ForAll("authorizations") String authorization) throws Exception {
        var response = HTTP.send(HttpRequest.newBuilder(URI.create(env.baseUrl() + "/api/repo/user/fetch"))
                .header("Content-Type", "application/json")
                .header("Authorization", authorization)
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() >= 500 || response.statusCode() == 200) {
            throw new AssertionError("Authorization: " + authorization + "\n  -> " + response.statusCode() + " "
                    + response.body());
        }
    }

    @Provide
    Arbitrary<SignIn> signIns() {
        return Combinators.combine(Arbitraries.integers()
                .between(0, AUTH.size() - 1), HostileJson.bodies()).as(SignIn::new);
    }

    private static String b64(String json) {
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    @Provide
    Arbitrary<String> authorizations() {
        var claims = Arbitraries.of(
                "{\"sub\":\"1\",\"roles\":\"ADMIN\"}",
                "{\"sub\":\"1\",\"sid\":\"x\",\"exp\":99999999999}",
                "{\"userId\":1,\"userName\":\"admin\",\"roles\":[\"ADMIN\"],\"sid\":\"00000000-0000-0000-0000-000000000000\",\"exp\":99999999999}",
                "{}", "[]", "null");
        var headers = Arbitraries.of(
                "{\"alg\":\"none\",\"typ\":\"JWT\"}",
                "{\"alg\":\"HS256\",\"typ\":\"JWT\"}",
                "{\"alg\":\"RS256\"}",
                "{\"alg\":\"\"}",
                "{}");
        var signatures = Arbitraries.of("", "x", "AAAA", "-_-_", b64("signature"));
        var jwts = Combinators.combine(headers, claims, signatures)
                .as((h, c, sig) -> "Bearer " + b64(h) + "." + b64(c) + "." + sig);
        var odd = Arbitraries.of("", "Bearer", "Bearer ", "Bearer  ", "bearer x", "Basic YWRtaW46YWRtaW4=",
                "Bearer ...", "Bearer a.b", "Bearer a.b.c.d", "Bearer ç", "Bearer " + "A".repeat(20_000),
                "Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.");
        var random = HostileJson.strings()
                .filter(s -> s.chars().allMatch(c -> c >= 0x20 && c < 0x7f))
                .map(s -> "Bearer " + s);
        return Arbitraries.oneOf(jwts, odd, random);
    }
}
