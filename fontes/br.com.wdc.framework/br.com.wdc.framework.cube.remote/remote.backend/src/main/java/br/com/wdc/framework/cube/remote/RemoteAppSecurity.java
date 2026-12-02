package br.com.wdc.framework.cube.remote;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

import br.com.wdc.framework.commons.codec.Base62;
import br.com.wdc.framework.commons.security.ChannelCrypto;

/**
 * What the remote host signs: session ids and the addresses it returns for the history.
 *
 * <p>
 * The signature is HMAC-SHA256 with a key only the server has, cut to 16 bytes and written in Base62. A client cannot
 * make a session id or an address of its own that the host accepts. The key comes from the configuration, so that a
 * restart, or another instance with the same key, accepts what was signed before.
 * </p>
 *
 * <p>
 * Each application module has its own instance — no shared global state.
 * </p>
 */
public final class RemoteAppSecurity {

    /** The system property that carries the key, Base64 URL-safe, at least 32 bytes. */
    public static final String SIGNING_KEY_PROPERTY = "wdc.remote.signing_key";

    private static final int SIGNATURE_LENGTH = 16;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final byte[] signingKey;

    private RemoteAppSecurity(byte[] signingKey) {
        if (signingKey == null || signingKey.length < 32) {
            throw new IllegalArgumentException("The remote signing key must have at least 32 bytes");
        }
        this.signingKey = signingKey.clone();
    }

    /** With the given key (at least 32 bytes). */
    public static RemoteAppSecurity withKey(byte[] signingKey) {
        return new RemoteAppSecurity(signingKey);
    }

    /**
     * With the key in the system property {@value #SIGNING_KEY_PROPERTY}.
     *
     * @throws IllegalStateException if it is not set
     */
    /** How many characters of a session id go to the logs. */
    static final int LOG_NAME_LENGTH = 8;

    /**
     * A session id as it goes to the logs: its first characters, enough to tell sessions apart. The whole id opens the
     * session — whoever reads it from a log could open a socket to it and take it.
     */
    public static String logName(String sessionId) {
        if (sessionId == null) {
            return "-";
        }
        return sessionId.length() <= LOG_NAME_LENGTH ? sessionId : sessionId.substring(0, LOG_NAME_LENGTH) + "…";
    }

    public static RemoteAppSecurity fromSystemProperty() {
        var encoded = System.getProperty(SIGNING_KEY_PROPERTY);
        if (encoded == null || encoded.isBlank()) {
            throw new IllegalStateException("The remote signing key is not configured (" + SIGNING_KEY_PROPERTY + ")");
        }
        return new RemoteAppSecurity(Base64.getUrlDecoder().decode(encoded.trim()));
    }

    /** A new random key, Base64 URL-safe, for the configuration. */
    public static String newEncodedKey() {
        var key = new byte[32];
        RANDOM.nextBytes(key);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(key);
    }

    // :: Session ids

    /** A new session id: 32 random bytes and their signature, {@code base62(random) + "." + signature}. */
    public String newSessionId() {
        var random = new byte[32];
        RANDOM.nextBytes(random);
        var part1 = Base62.BEAN.encodeToString(random);
        return part1 + "." + signFor(SESSION_ID, part1);
    }

    /** Whether the text is a session id this host (or one with the same key) made. */
    public boolean isSessionId(String sessionId) {
        if (sessionId == null) {
            return false;
        }
        var dot = sessionId.indexOf('.');
        if (dot <= 0 || dot != sessionId.lastIndexOf('.')) {
            return false;
        }
        return verifyFor(SESSION_ID, sessionId.substring(0, dot), sessionId.substring(dot + 1));
    }

    // :: Signatures

    /** What a session id's signature is for. */
    private static final String SESSION_ID = "session-id";
    /** What an address's signature is for. */
    private static final String ADDRESS = "address";

    /** The signature of an address the host sends ({@code uri}), which comes back to navigate. */
    public String signAddress(String address) {
        return signFor(ADDRESS, address);
    }

    /** Whether {@code signature} is the signature of the address, compared in constant time. */
    public boolean verifyAddress(String address, String signature) {
        return verifyFor(ADDRESS, address, signature);
    }

    /**
     * The signature of a text for one purpose: HMAC-SHA256 of {@code purpose + "\n" + content}, its first 16 bytes, in
     * Base62. The purpose keeps what is signed for one use from passing for another: an address the host signed is
     * never a session id.
     */
    private String signFor(String purpose, String content) {
        var mac = ChannelCrypto.hmacSha256(signingKey, (purpose + "\n" + content).getBytes(StandardCharsets.UTF_8));
        return Base62.BEAN.encodeToString(Arrays.copyOf(mac, SIGNATURE_LENGTH));
    }

    private boolean verifyFor(String purpose, String content, String signature) {
        if (content == null || signature == null) {
            return false;
        }
        var expected = signFor(purpose, content).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, signature.getBytes(StandardCharsets.UTF_8));
    }
}
