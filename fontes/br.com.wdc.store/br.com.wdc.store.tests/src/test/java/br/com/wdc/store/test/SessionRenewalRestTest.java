package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExternalResource;

import br.com.wdc.framework.domain.exception.BusinessException;
import br.com.wdc.store.domain.user.UserCodec;
import br.com.wdc.store.domain.user.UserCriteria;
import br.com.wdc.store.persistence.client.AuthJson;
import br.com.wdc.store.persistence.client.HttpUserRepository;
import br.com.wdc.store.persistence.client.OkHttpTransport;
import br.com.wdc.store.persistence.client.RestAuthClient;
import br.com.wdc.store.persistence.impl.security.JwtUtil;
import br.com.wdc.store.test.util.ResetDatabaseRule;
import br.com.wdc.store.test.util.TestEnvironment;

/** The JVM client's session: renewed when the access token expires, and revoked on logout. */
public class SessionRenewalRestTest {

    private static final String SECRET = "test-jwt-secret-of-the-store-test-environment";

    @ClassRule
    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.REST).withSecurity();

    @Rule
    public ExternalResource resetDb = new ResetDatabaseRule(env);

    /** An access token that expired: the transport renews the session and repeats the call once. */
    @Test
    public void anExpiredAccessToken_isRenewedAndTheCallRepeated() {
        var transport = new OkHttpTransport(env.baseUrl());
        var auth = new RestAuthClient(transport);
        auth.login("admin", "admin");
        var token = new AtomicReference<>(expired(auth.accessToken()));
        var renewals = new AtomicInteger();
        transport.setAccessTokenSupplier(token::get);
        transport.setSessionRenewer(() -> {
            renewals.incrementAndGet();
            if (!auth.renew()) {
                return false;
            }
            token.set(auth.accessToken());
            return true;
        });
        var users = new HttpUserRepository(transport, new UserCodec());

        assertTrue(users.count(new UserCriteria()) > 0);
        assertEquals(1, renewals.get());
        assertEquals(auth.accessToken(), token.get());
    }

    /** A session that cannot be renewed: the refusal rises, after a single attempt. */
    @Test
    public void aSessionThatCannotBeRenewed_failsOnce() {
        var transport = new OkHttpTransport(env.baseUrl());
        var auth = new RestAuthClient(transport);
        auth.login("admin", "admin");
        var expired = expired(auth.accessToken());
        auth.logout();
        var renewals = new AtomicInteger();
        transport.setAccessTokenSupplier(() -> expired);
        transport.setSessionRenewer(() -> {
            renewals.incrementAndGet();
            return auth.renew();
        });
        var users = new HttpUserRepository(transport, new UserCodec());

        var e = assertThrows(BusinessException.class, () -> users.count(new UserCriteria()));
        assertTrue(e.getMessage(), e.getMessage().contains("401"));
        assertEquals(1, renewals.get());
    }

    /** RestAuthClient.logout revokes the session: its refresh token no longer renews it. */
    @Test
    public void logout_revokesTheRefreshToken() throws Exception {
        var auth = new RestAuthClient(new OkHttpTransport(env.baseUrl()));
        auth.login("jdoe", "jdoe");
        var refreshToken = auth.refreshToken();
        assertNotNull(refreshToken);

        auth.logout();

        assertEquals(401, refresh(refreshToken).statusCode());
    }

    @Test
    public void withoutLogout_theRefreshTokenRenews() throws Exception {
        var auth = new RestAuthClient(new OkHttpTransport(env.baseUrl()));
        auth.login("jdoe", "jdoe");

        assertEquals(200, refresh(auth.refreshToken()).statusCode());
    }

    // -------------------------------------------------------------------------

    /** The same session's access token, already expired. */
    private static String expired(String accessToken) {
        var claims = JwtUtil.validate(accessToken, SECRET);
        return JwtUtil.create(claims.sessionId(), claims.userId(), claims.userName(), Duration.ofSeconds(-60), SECRET);
    }

    private static HttpResponse<String> refresh(String refreshToken) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(env.baseUrl() + "/api/auth/refresh"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(AuthJson.refreshRequest(refreshToken)))
                .build();
        try (var http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }
}
