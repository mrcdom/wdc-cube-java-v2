package br.com.wdc.store.view.remote.shell.cn1.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.codename1.impl.javase.JavaSEPort;
import com.codename1.io.JSONParser;
import com.codename1.io.Util;
import com.codename1.security.SecureRandom;
import com.codename1.ui.Display;

/**
 * {@link Cn1ClientStorage} at rest, on an in-memory backing: {@code persistent-secure} is ciphered under the
 * installation's key and read back, a value that does not decipher reads as absent; and the server's storage delta
 * ({@link BridgeSession#applyStorageDelta}), parsed as it arrives ({@link BridgeSession#parse}), removes a key whose
 * value is {@code null}.
 */
class Cn1ClientStorageTest {

    private static final String TOKEN_PREF = "wdc.storage." + Cn1ClientStorage.PERSISTENT_SECURE;

    @BeforeAll
    static void installCodenameOnePort() throws Exception {
        System.setProperty("java.awt.headless", "true");
        JavaSEPort port = new JavaSEPort();
        Util.setImplementation(port); // Cipher, SecureRandom
        Field displayImpl = Display.class.getDeclaredField("impl"); // Base64 asks the display for its Simd
        displayImpl.setAccessible(true);
        displayImpl.set(null, port);
    }

    /** Preferences and the at-rest key in memory, as the device keeps them apart. */
    private static final class MemoryBacking implements Cn1ClientStorage.Backing {

        final Map<String, String> prefs = new HashMap<>();
        byte[] key;

        @Override
        public String read(String name) {
            return prefs.get(name);
        }

        @Override
        public void write(String name, String value) {
            prefs.put(name, value);
        }

        @Override
        public byte[] atRestKey() {
            if (key == null) {
                key = SecureRandom.bytes(32);
            }
            return key;
        }
    }

    @Test
    void aSecureValueIsCipheredAtRestAndReadBack() throws Exception {
        MemoryBacking backing = new MemoryBacking();
        new Cn1ClientStorage(backing).apply(Cn1ClientStorage.PERSISTENT_SECURE, "authToken", "token-123");

        String stored = backing.prefs.get(TOKEN_PREF);
        assertNotNull(stored);
        assertFalse(stored.contains("token-123"), stored);
        Object sealed = JSONParser.parseJSON(stored).get("authToken");
        assertEquals("token-123", new Cn1Crypto(backing.key).decipher((String) sealed));

        assertEquals("token-123", new Cn1ClientStorage(backing).get(Cn1ClientStorage.PERSISTENT_SECURE, "authToken"));
    }

    @Test
    void aPersistentValueStaysPlain() {
        MemoryBacking backing = new MemoryBacking();
        new Cn1ClientStorage(backing).apply(Cn1ClientStorage.PERSISTENT, "cart", "[1,2]");

        assertTrue(backing.prefs.get("wdc.storage." + Cn1ClientStorage.PERSISTENT).contains("[1,2]"));
        assertNull(backing.key, "the at-rest key is made only for persistent-secure");
        assertEquals("[1,2]", new Cn1ClientStorage(backing).get(Cn1ClientStorage.PERSISTENT, "cart"));
    }

    @Test
    void aTamperedSecureValueReadsAsAbsent() throws Exception {
        MemoryBacking backing = new MemoryBacking();
        Cn1ClientStorage storage = new Cn1ClientStorage(backing);
        storage.apply(Cn1ClientStorage.PERSISTENT_SECURE, "authToken", "token-123");
        storage.apply(Cn1ClientStorage.PERSISTENT_SECURE, "other", "kept");

        Map<String, Object> blob = JSONParser.parseJSON(backing.prefs.get(TOKEN_PREF));
        String sealed = (String) blob.get("authToken");
        int at = sealed.length() / 2;
        char flipped = sealed.charAt(at) == 'A' ? 'B' : 'A';
        blob.put("authToken", sealed.substring(0, at) + flipped + sealed.substring(at + 1));
        backing.prefs.put(TOKEN_PREF, JSONParser.mapToJson(blob));

        Cn1ClientStorage reread = new Cn1ClientStorage(backing);
        assertNull(reread.get(Cn1ClientStorage.PERSISTENT_SECURE, "authToken"));
        assertEquals("kept", reread.get(Cn1ClientStorage.PERSISTENT_SECURE, "other"));
    }

    @Test
    void aSecureValueUnderAnotherKeyReadsAsAbsent() {
        MemoryBacking backing = new MemoryBacking();
        new Cn1ClientStorage(backing).apply(Cn1ClientStorage.PERSISTENT_SECURE, "authToken", "token-123");

        backing.key = SecureRandom.bytes(32); // the key entry was lost: a new one was made
        assertNull(new Cn1ClientStorage(backing).get(Cn1ClientStorage.PERSISTENT_SECURE, "authToken"));
    }

    @Test
    void parsingKeepsNullValues() {
        Map<String, Object> resp = BridgeSession.parse("{\"storage\":{\"persistent-secure\":{\"authToken\":null}}}");
        @SuppressWarnings("unchecked")
        Map<String, Object> storage = (Map<String, Object>) resp.get("storage");
        @SuppressWarnings("unchecked")
        Map<String, Object> secure = (Map<String, Object>) storage.get(Cn1ClientStorage.PERSISTENT_SECURE);
        assertTrue(secure.containsKey("authToken"));
        assertNull(secure.get("authToken"));
    }

    @Test
    void aNullDeltaRemovesTheKey() {
        Cn1Crypto connection = new Cn1Crypto(SecureRandom.bytes(32));
        MemoryBacking backing = new MemoryBacking();
        Cn1ClientStorage storage = new Cn1ClientStorage(backing);

        String signIn = "{\"storage\":{\"persistent-secure\":{\"authToken\":\"" + connection.encipher("token-123")
                + "\"}}}";
        BridgeSession.applyStorageDelta(BridgeSession.parse(signIn).get("storage"), connection, storage);
        assertEquals("token-123", storage.get(Cn1ClientStorage.PERSISTENT_SECURE, "authToken"));

        String signOut = "{\"storage\":{\"persistent-secure\":{\"authToken\":null}}}";
        BridgeSession.applyStorageDelta(BridgeSession.parse(signOut).get("storage"), connection, storage);
        assertNull(storage.get(Cn1ClientStorage.PERSISTENT_SECURE, "authToken"));
        assertNull(new Cn1ClientStorage(backing).get(Cn1ClientStorage.PERSISTENT_SECURE, "authToken"),
                "the removal is persisted: the next start does not sign the user back in");
        assertTrue(storage.bootstrap(connection).isEmpty());
    }
}
