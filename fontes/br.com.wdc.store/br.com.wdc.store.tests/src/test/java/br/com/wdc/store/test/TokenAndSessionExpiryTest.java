package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.junit.Test;

import br.com.wdc.store.persistence.impl.security.AccessContext;
import br.com.wdc.store.persistence.impl.security.JwtUtil;

/**
 * A session's access token expires when the session does, at the same instant: within the second of the expiry, a
 * token still taken while its session is already over would be refused as a session that ended, instead of renewed.
 */
public class TokenAndSessionExpiryTest {

    private static final String SECRET = "test-jwt-secret-of-the-store-test-environment";

    @Test
    public void theTokenAndItsSession_expireAtTheSameInstant() {
        var expiresAt = Instant.parse("2026-12-03T12:00:00Z");
        var token = JwtUtil.create("s", 1L, "jdoe", null, expiresAt, SECRET);
        var session = new AccessContext("s", 1L, "jdoe", Set.of(), null, expiresAt, "r");

        for (var now : List.of(expiresAt.minusMillis(1), expiresAt, expiresAt.plusMillis(500),
                expiresAt.plusSeconds(1))) {
            assertEquals("at " + now, session.isExpiredAt(now), JwtUtil.validate(token, SECRET, now) == null);
        }
    }
}
