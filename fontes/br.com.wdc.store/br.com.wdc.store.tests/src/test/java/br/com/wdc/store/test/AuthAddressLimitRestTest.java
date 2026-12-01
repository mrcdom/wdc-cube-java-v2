package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.ExternalResource;
import org.junit.rules.RuleChain;

import br.com.wdc.store.domain.StoreConfig;
import br.com.wdc.store.persistence.client.AuthJson;
import br.com.wdc.store.test.util.TestEnvironment;

/**
 * The limit per address on {@code /api/auth}, at the endpoints themselves: past it, the challenge, the login and the
 * refresh from one address get 429 with the wait, whatever they carry.
 */
public class AuthAddressLimitRestTest {

    private static final int LIMIT = 3;

    /** The limit is read once, when the routes are configured: it is set before the server starts. */
    private static final ExternalResource LOW_LIMIT = new ExternalResource() {
        private int before;

        @Override
        protected void before() {
            before = StoreConfig.getAuthRequestsPerMinute();
            StoreConfig.Internals.setAuthRequestsPerMinute(LIMIT);
        }

        @Override
        protected void after() {
            StoreConfig.Internals.setAuthRequestsPerMinute(before);
        }
    };

    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.REST).withSecurity();

    @ClassRule
    public static RuleChain classRules = RuleChain.outerRule(LOW_LIMIT)
            .around(env);

    private static HttpResponse<String> post(String path, String body) throws Exception {
        try (var http = HttpClient.newHttpClient()) {
            return http.send(HttpRequest.newBuilder(URI.create(env.baseUrl() + path))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    @Test
    public void pastTheLimit_everyAuthEndpointWaits() throws Exception {
        for (int i = 0; i < LIMIT; i++) {
            var answer = post("/api/auth/challenge", AuthJson.challengeRequest("jdoe"));
            assertTrue("within the limit: " + answer.statusCode(), answer.statusCode() != 429);
        }
        for (var call : new String[][] { { "/api/auth/challenge", AuthJson.challengeRequest("jdoe") },
                { "/api/auth/login", AuthJson.loginRequest("jdoe", "AAAA", "nonce") },
                { "/api/auth/refresh", AuthJson.refreshRequest("token") } }) {
            var refused = post(call[0], call[1]);
            assertEquals(call[0], 429, refused.statusCode());
            var wait = Long.parseLong(refused.headers()
                    .firstValue("Retry-After")
                    .orElseThrow());
            assertTrue(call[0] + " waits: " + wait, wait > 0 && wait <= 60);
        }
    }
}
