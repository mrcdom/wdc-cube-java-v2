package br.com.wdc.store.view.remote.shell.cn1.bridge;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;

import com.codename1.io.JSONParser;
import com.codename1.io.Preferences;
import com.codename1.io.Storage;
import com.codename1.io.Util;
import com.codename1.security.SecureRandom;

/**
 * Client storage for the bridge protocol — three scopes mirroring the server
 * ({@code RemoteClientStorage}) and the other shells (TeaVM/Flutter):
 * <ul>
 * <li>{@code session} — in memory (lives while the app is open);</li>
 * <li>{@code persistent} — persists across runs (CN1 {@link Preferences});</li>
 * <li>{@code persistent-secure} — persists across runs too, each value ciphered at rest.</li>
 * </ul>
 *
 * <p>
 * On the wire every value is ciphered with the connection key: {@link #bootstrap} ciphers everything for the
 * bootstrap message (the first after the handshake); received deltas are deciphered and stored via {@link #apply}.
 * Each connection agrees on a new key, which is why the wire's ciphertext is not what is stored.
 * </p>
 *
 * <p>
 * At rest, {@code session} and {@code persistent} hold plaintext; {@code persistent-secure} (the auto-login token)
 * holds each value as {@code Base64(IV ‖ AES-256-GCM ciphertext ‖ tag)} under a random key of this installation,
 * made on first use and kept in its own {@link Storage} entry, apart from the {@link Preferences} that hold the data
 * (as the browser shell keeps its key apart from its local storage). A value that does not decipher — tampered, or
 * the key is gone — reads as absent.
 * </p>
 */
public final class Cn1ClientStorage {

    public static final String SESSION = "session";
    public static final String PERSISTENT = "persistent";
    public static final String PERSISTENT_SECURE = "persistent-secure";

    private static final String PREF_PREFIX = "wdc.storage.";

    /** Where the storage keeps what outlives the app: the data and, apart from it, the at-rest key. */
    interface Backing {

        /** The stored text of {@code name}; {@code null} or empty when there is none. */
        String read(String name);

        void write(String name, String value);

        /** The 32-byte key that ciphers {@code persistent-secure} at rest, made on first use. */
        byte[] atRestKey();
    }

    private final Backing backing;
    private final Map<String, String> sessionMap = new HashMap<>();
    private final Map<String, String> persistentMap;
    private final Map<String, String> persistentSecureMap;
    /** The at-rest cipher of {@code persistent-secure}; made when a value is first read or written. */
    private Cn1Crypto atRest;

    public Cn1ClientStorage() {
        this(new DeviceBacking());
    }

    Cn1ClientStorage(Backing backing) {
        this.backing = backing;
        persistentMap = load(PERSISTENT);
        persistentSecureMap = load(PERSISTENT_SECURE);
    }

    private Map<String, String> scope(String name) {
        if (PERSISTENT.equals(name)) {
            return persistentMap;
        }
        if (PERSISTENT_SECURE.equals(name)) {
            return persistentSecureMap;
        }
        return sessionMap;
    }

    /** Applies a delta from the server: {@code value==null} removes; otherwise stores the plaintext. */
    public void apply(String scopeName, String key, String value) {
        Map<String, String> m = scope(scopeName);
        if (value == null) {
            m.remove(key);
        } else {
            m.put(key, value);
        }
        persist(scopeName);
    }

    /** The stored value of {@code key} in a scope, or {@code null}. */
    String get(String scopeName, String key) {
        return scope(scopeName).get(key);
    }

    /** Bootstrap payload: each non-empty scope, with each value ciphered with the connection key (own IV). */
    public Map<String, Object> bootstrap(Cn1Crypto crypto) {
        Map<String, Object> out = new HashMap<>();
        putScope(out, SESSION, sessionMap, crypto);
        putScope(out, PERSISTENT, persistentMap, crypto);
        putScope(out, PERSISTENT_SECURE, persistentSecureMap, crypto);
        return out;
    }

    private void putScope(Map<String, Object> out, String name, Map<String, String> m, Cn1Crypto crypto) {
        if (m.isEmpty()) {
            return;
        }
        Map<String, Object> sub = new HashMap<>();
        for (Map.Entry<String, String> e : m.entrySet()) {
            sub.put(e.getKey(), crypto.encipher(e.getValue()));
        }
        out.put(name, sub);
    }

    // -- persistence (a JSON blob per scope; session is memory only) --

    private Map<String, String> load(String scopeName) {
        Map<String, String> m = new HashMap<>();
        String json = backing.read(PREF_PREFIX + scopeName);
        if (json != null && !json.isEmpty()) {
            try {
                Map<String, Object> parsed = JSONParser.parseJSON(json);
                for (Map.Entry<String, Object> e : parsed.entrySet()) {
                    String value = e.getValue() != null ? e.getValue().toString() : null;
                    if (value != null && PERSISTENT_SECURE.equals(scopeName)) {
                        value = atRest().decipher(value);
                    }
                    if (value != null) {
                        m.put(e.getKey(), value);
                    }
                }
            } catch (Exception ignore) {
                // corrupted blob — starts empty
            }
        }
        return m;
    }

    private void persist(String scopeName) {
        if (SESSION.equals(scopeName)) {
            return; // memory only
        }
        Map<String, Object> blob = new HashMap<>();
        boolean secure = PERSISTENT_SECURE.equals(scopeName);
        for (Map.Entry<String, String> e : scope(scopeName).entrySet()) {
            blob.put(e.getKey(), secure ? atRest().encipher(e.getValue()) : e.getValue());
        }
        backing.write(PREF_PREFIX + scopeName, JSONParser.mapToJson(blob));
    }

    private Cn1Crypto atRest() {
        if (atRest == null) {
            atRest = new Cn1Crypto(backing.atRestKey());
        }
        return atRest;
    }

    /** The device's backing: the data in {@link Preferences}, the at-rest key in a {@link Storage} entry of its own. */
    private static final class DeviceBacking implements Backing {

        private static final String KEY_ENTRY = "wdc.storage.atRestKey";
        private static final int KEY_LENGTH = 32;

        @Override
        public String read(String name) {
            return Preferences.get(name, "");
        }

        @Override
        public void write(String name, String value) {
            Preferences.set(name, value);
        }

        @Override
        public byte[] atRestKey() {
            Storage storage = Storage.getInstance();
            byte[] key = readKey(storage);
            if (key == null || key.length != KEY_LENGTH) {
                key = SecureRandom.bytes(KEY_LENGTH);
                writeKey(storage, key);
            }
            return key;
        }

        private static byte[] readKey(Storage storage) {
            if (!storage.exists(KEY_ENTRY)) {
                return null;
            }
            InputStream in = null;
            try {
                in = storage.createInputStream(KEY_ENTRY);
                return Util.readInputStream(in);
            } catch (Exception e) {
                return null;
            } finally {
                Util.cleanup(in);
            }
        }

        private static void writeKey(Storage storage, byte[] key) {
            OutputStream out = null;
            try {
                out = storage.createOutputStream(KEY_ENTRY);
                out.write(key);
            } catch (Exception e) {
                // not kept: this run still ciphers with it, and the next one reads its values as absent
            } finally {
                Util.cleanup(out);
            }
        }
    }
}
