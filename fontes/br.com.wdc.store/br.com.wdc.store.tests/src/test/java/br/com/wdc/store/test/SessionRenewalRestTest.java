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
        transport.setSessionRenewer(refused -> {
            renewals.incrementAndGet();
            if (!auth.renew(refused)) {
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
        transport.setSessionRenewer(refused -> {
            renewals.incrementAndGet();
            return auth.renew(refused);
        });
        var users = new HttpUserRepository(transport, new UserCodec());

        var e = assertThrows(BusinessException.class, () -> users.count(new UserCriteria()));
        assertTrue(e.getMessage(), e.getMessage().contains("401"));
        assertEquals(1, renewals.get());
    }

    /** A sign-in's access token, and a renewal's, expire with the session, to the second. */
    @Test
    public void theAccessToken_expiresWithTheSession() {
        var auth = new RestAuthClient(new OkHttpTransport(env.baseUrl()));
        auth.login("jdoe", "jdoe");
        assertEquals(auth.getExpiresAtEpochSecond(), JwtUtil.validate(auth.accessToken(), SECRET)
                .expiresAt()
                .getEpochSecond());

        auth.refresh();
        assertEquals(auth.getExpiresAtEpochSecond(), JwtUtil.validate(auth.accessToken(), SECRET)
                .expiresAt()
                .getEpochSecond());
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

    /**
     * Calls refused together with the same expired token renew the session once: the others find the new token and are
     * repeated with it — none renews with the refresh token already spent, and fails.
     */
    @Test
    public void callsRefusedTogether_renewTheSessionOnce() throws Exception {
        for (int round = 0; round < 5; round++) {
            var transport = new OkHttpTransport(env.baseUrl());
            var auth = new RestAuthClient(transport);
            auth.login("admin", "admin");
            var spent = auth.refreshToken();
            expire(auth);
            transport.setAccessTokenSupplier(auth::accessToken);
            transport.setSessionRenewer(auth::renew);
            var users = new HttpUserRepository(transport, new UserCodec());

            var start = new java.util.concurrent.CountDownLatch(1);
            try (var pool = java.util.concurrent.Executors.newFixedThreadPool(4)) {
                var calls = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
                for (int i = 0; i < 4; i++) {
                    calls.add(pool.submit(() -> {
                        start.await();
                        return users.count(new UserCriteria());
                    }));
                }
                start.countDown();
                for (var call : calls) {
                    assertTrue(call.get() > 0);
                }
            }
            assertEquals("renewed once: the first refresh token is spent", 401, refresh(spent).statusCode());
        }
    }

    /**
     * A renewal by the transport keeps the renewed refresh token where a sign-in keeps it: a session restored later
     * (the app started again) uses the live one, not the one spent.
     */
    @Test
    public void aRenewalByTheTransport_keepsTheNewRefreshToken() throws Exception {
        var transport = new OkHttpTransport(env.baseUrl());
        var storage = new br.com.wdc.framework.commons.storage.InMemoryClientStorage();
        var service = new br.com.wdc.store.persistence.client.RestAuthenticationService(transport, storage);
        var challenge = service.challenge("admin");
        var response = new br.com.wdc.framework.domain.security.Scram(
                new br.com.wdc.framework.domain.security.JceCryptoProvider()).respond("admin", "admin", challenge);
        assertNotNull(service.login("admin", response.proof(), challenge.nonce()));
        var signedIn = storage.secure()
                .get("auth.refreshToken");

        var client = (RestAuthClient) field(service, "authClient");
        expire(client);
        assertTrue(new HttpUserRepository(transport, new UserCodec()).count(new UserCriteria()) > 0);

        var kept = storage.secure()
                .get("auth.refreshToken");
        assertNotNull(kept);
        assertTrue("the renewed one", !kept.equals(signedIn));
        assertEquals(client.refreshToken(), kept);
        assertNotNull("a later start restores the session with it", service.tryRestore());
    }

    // -------------------------------------------------------------------------

    /** The client's access token becomes its own, already expired: its next call is refused with 401. */
    private static void expire(RestAuthClient auth) throws Exception {
        var setTokens = RestAuthClient.class.getDeclaredMethod("setTokens", String.class, String.class, String.class,
                long.class);
        setTokens.setAccessible(true);
        setTokens.invoke(auth, expired(auth.accessToken()), auth.refreshToken(), auth.publicKeyBase64(),
                auth.getExpiresAtEpochSecond());
    }

    private static Object field(Object owner, String name) throws Exception {
        var field = owner.getClass()
                .getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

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
