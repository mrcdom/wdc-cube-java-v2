package br.com.wdc.store.view.remote.shell.cn1.bridge;

import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Timer;
import java.util.TimerTask;

import com.codename1.io.ConnectionRequest;
import com.codename1.io.JSONParser;
import com.codename1.io.NetworkManager;
import com.codename1.io.Preferences;
import com.codename1.io.WebSocket;
import com.codename1.io.WebSocketState;
import com.codename1.ui.CN;

/**
 * Bridge protocol client (Codename One side) — connection, scopes and event submission.
 *
 * <p>
 * The presenters run on the server (remote.host); here we only keep the map of received scopes
 * (vsid -> fields) and re-render the current screen on each push.
 * </p>
 *
 * <p>
 * Threads: the WebSocket's callbacks and the reconnection timer run on background threads; what the shell reads
 * (the scope map, the client storage, the saved address, the messages that wait) changes only on the EDT. A server
 * message is parsed where it arrives, then applied and handed to the shell ({@link Listener#onPush}) in one EDT
 * task.
 * </p>
 *
 * <p>
 * Each connection starts with the handshake of protocol {@value #PROTOCOL} ({@link Cn1Crypto}): the first message
 * is {@code {"protocol":1,"clientKey":…}} and nothing else goes out until the host answers with its
 * {@code serverKey}; both ends then hold the connection's AES-256 key, which ciphers the storage values and
 * sensitive parameters (e.g. the password). Messages submitted meanwhile wait, and go out after the bootstrap
 * message. A host that refuses the version ({@code unsupported-protocol}, close {@value #CLOSE_UNSUPPORTED_PROTOCOL})
 * leaves the session out of date: nothing more is sent and the shell is told ({@code onOutdated}).
 * </p>
 *
 * <p>
 * A connection that drops is opened again, after {@code min(2000·n, 120000)} ms for the n-th attempt in a row, on
 * the same session: the host resends every scope. A close {@value #CLOSE_SESSION_INVALID} (the session is gone)
 * first asks for a new session id, and the shell drops the views of the old one ({@link ConnectionListener}).
 * </p>
 *
 * <p>
 * Once the handshake is done, the keep-alive ({@code {"ping":true}}) goes every {@link #PING_INTERVAL_MS}: the server
 * extends the session's life and answers with the views it released ({@code releasedViews}) and, now and then, the
 * snapshot of every live one ({@code activeViews}), which the shell reconciles with the views it has mounted.
 * </p>
 */
public final class BridgeSession {

    /** BrowserPresenter's vsid (root of the navigation tree). */
    public static final String BROWSER_VSID = "7b32e816a191:0";

    /** Preference (client-only) with the last navigated path, to restore the screen on reopening. */
    private static final String INTENT_PREF = "wdc.lastIntent";

    /** How often the keep-alive goes to the server. */
    private static final long PING_INTERVAL_MS = 15000L;

    /** Connection and response timeout of {@code /api/session/init}. */
    private static final int SESSION_INIT_TIMEOUT_MS = 10000;

    /** The version of the remote protocol this client speaks. */
    public static final int PROTOCOL = 1;

    /** Close code of a host that does not speak {@link #PROTOCOL}. */
    public static final int CLOSE_UNSUPPORTED_PROTOCOL = 4002;

    /** Close code of a session id the host does not accept (forged, or the session is gone). */
    public static final int CLOSE_SESSION_INVALID = 4001;

    /**
     * Close code of a session another client took over: this one stops, as when out of date, and does not reconnect,
     * which would take the session back.
     */
    public static final int CLOSE_SESSION_REPLACED = 4004;

    /** What the shell is told about the connection, on the EDT. */
    public interface ConnectionListener {
        /** The connection dropped; the next attempt is in {@code delayMs}. */
        void onDisconnected(int attempt, long delayMs);

        /** The host no longer has the session: a new one starts, and the views of the old one are gone. */
        void onSessionReplaced();
    }

    /**
     * Push notification — on the EDT, with the vsids of the views <b>received</b> (dirty on the server),
     * <b>released</b> in this push, and the server's snapshot of every <b>active</b> view ({@code null} when the
     * message has none). The scopes of the released views and of those out of the snapshot are still in the map: the
     * shell drops ({@link #forget}) those it does not have mounted (spec §12). Each push passes its own lists (no
     * shared state), so bursts of pushes do not overwrite each other.
     */
    public interface Listener {
        void onPush(List<String> received, List<String> released, List<String> active);
    }

    private final String base;     // e.g.: http://localhost:8080
    private final String wsBase;   // e.g.: ws://localhost:8080
    private final Listener listener;
    /**
     * Runs on the EDT, once, when the session stops for good: the host refused this client's protocol version, or
     * another client took the session over ({@link #isReplaced}).
     */
    private final Runnable onOutdated;
    private final ConnectionListener connectionListener;
    /** Consecutive failed attempts; back to 0 when a handshake is answered. */
    private int attempts;
    private Timer retry;

    private final Map<String, Map<String, Object>> scopes = new HashMap<>();
    private final Cn1ClientStorage clientStorage = new Cn1ClientStorage();
    /** The current connection; {@code null} between a drop and the next attempt. */
    private volatile WebSocket ws;
    private volatile String appId;
    /** This connection's key agreement, until the host answers it. */
    private Cn1Crypto.Handshake handshake;
    /** The connection key; {@code null} until the handshake is answered. */
    private volatile Cn1Crypto crypto;
    /** Whether the bootstrap message went out (EDT): until then, submitted messages wait in {@link #pending}. */
    private volatile boolean ready;
    /** Messages that wait for a connection (EDT): submitted before the bootstrap message, or whose send failed. */
    private final List<Map<String, Object>> pending = new ArrayList<>();
    private volatile boolean outdated;
    private volatile boolean replaced;
    private String uri = "";
    private long requestCounter = 0;
    private Timer pinger;

    public BridgeSession(String base, Listener listener, Runnable onOutdated, ConnectionListener connectionListener) {
        this.base = base;
        this.wsBase = "ws" + base.substring(4); // http:// -> ws:// (local environment)
        this.listener = listener;
        this.onOutdated = onOutdated;
        this.connectionListener = connectionListener;
    }

    /** Blocking (call off the EDT): performs session/init and opens the WebSocket. */
    public void connect() {
        appId = newSessionId();
        openSocket();
    }

    /** Asks the host for a new session id ({@code GET /api/session/init}); blocking. */
    private String newSessionId() {
        ConnectionRequest req = new ConnectionRequest();
        req.setUrl(base + "/api/session/init");
        req.setPost(false);
        // A failure goes to the caller (the splash with its retry, or the reconnection's backoff), not to CN1's dialog
        req.setFailSilently(true);
        req.setReadResponseForErrors(true);
        req.setTimeout(SESSION_INIT_TIMEOUT_MS);
        req.setReadTimeout(SESSION_INIT_TIMEOUT_MS);
        NetworkManager.getInstance().addToQueueAndWait(req);

        byte[] data = req.getResponseData();
        if (req.getResponseCode() != 200 || data == null) {
            throw new RuntimeException("session/init failed (HTTP " + req.getResponseCode() + ")");
        }
        Map<String, Object> init = parse(new String(data));
        String id = str(init.get("appId"));
        if (id == null) {
            throw new RuntimeException("session/init without appId");
        }
        return id;
    }

    /** Opens a connection on the current session id; its handshake comes first. */
    private void openSocket() {
        WebSocket socket = WebSocket.build(wsBase + "/dispatcher/" + appId)
                .onConnect(w -> sendHandshake(w))
                .onTextMessage((w, msg) -> {
                    if (w != ws) {
                        return; // a connection a newer one replaced
                    }
                    if (crypto == null) {
                        handleHandshakeAnswer(w, msg);
                    } else {
                        handleMessage(msg);
                    }
                })
                .onClose((w, code, reason) -> {
                    if (w != ws) {
                        return;
                    }
                    stopPinging();
                    if (code == CLOSE_UNSUPPORTED_PROTOCOL) {
                        markOutdated();
                    } else if (code == CLOSE_SESSION_REPLACED) {
                        replaced = true;
                        markOutdated();
                    } else {
                        scheduleReconnect(code == CLOSE_SESSION_INVALID);
                    }
                })
                .onError((w, ex) -> {
                    if (w != ws) {
                        return;
                    }
                    stopPinging();
                    scheduleReconnect(false);
                });
        ws = socket; // before connecting: the callbacks only listen to the current connection
        socket.connect();
    }

    /**
     * After a dropped connection: waits {@code min(2000·n, 120000)} ms and opens another, with a new session id
     * first when the host no longer has this one. Once per dropped connection.
     */
    private synchronized void scheduleReconnect(final boolean newSession) {
        if (outdated || retry != null) {
            return;
        }
        ready = false; // first: from here on, what is submitted waits for the next connection
        ws = null;
        crypto = null;
        attempts++;
        final int attempt = attempts;
        final long delay = Math.min(2000L * attempt, 120000L);
        CN.callSerially(() -> connectionListener.onDisconnected(attempt, delay));
        retry = new Timer();
        retry.schedule(new TimerTask() {
            @Override
            public void run() {
                synchronized (BridgeSession.this) {
                    retry = null;
                }
                try {
                    if (newSession) {
                        appId = newSessionId();
                        // The old session's scopes go before the new connection opens, so none of its pushes is wiped
                        CN.callSeriallyAndWait(() -> {
                            scopes.clear();
                            connectionListener.onSessionReplaced();
                        });
                    }
                    openSocket();
                } catch (RuntimeException failed) {
                    scheduleReconnect(newSession);
                }
            }
        }, delay);
    }

    /** The first message of the connection: this client's version and ephemeral key, and nothing else. */
    private void sendHandshake(WebSocket w) {
        stopPinging();
        ready = false;
        crypto = null;
        handshake = Cn1Crypto.newHandshake();
        Map<String, Object> hello = new HashMap<>();
        hello.put("protocol", PROTOCOL);
        hello.put("clientKey", handshake.clientKey());
        w.send(JSONParser.mapToJson(hello));
    }

    /**
     * The host's answer to the handshake: its key, from which the connection key is derived; then (on the EDT) the
     * bootstrap message, the messages that waited, and the keep-alive. A refusal of the version leaves the session
     * out of date; any other answer closes the connection.
     */
    private void handleHandshakeAnswer(WebSocket w, String msg) {
        Map<String, Object> answer;
        try {
            answer = parse(msg);
        } catch (Exception e) {
            answer = new HashMap<>();
        }
        if ("unsupported-protocol".equals(str(answer.get("error")))) {
            markOutdated();
            return;
        }
        Object serverKey = answer.get("serverKey");
        final Cn1Crypto agreed;
        try {
            if (!(serverKey instanceof String) || handshake == null) {
                throw new IllegalArgumentException("not a handshake answer");
            }
            agreed = handshake.agree((String) serverKey, appId);
        } catch (Exception e) {
            w.close();
            return;
        } finally {
            handshake = null;
        }
        crypto = agreed;
        attempts = 0;
        CN.callSerially(() -> {
            if (outdated || ws != w) {
                return; // the connection dropped meanwhile: the next one does its own handshake
            }
            if (!trySend(w, bootstrapMessage(agreed))) {
                return;
            }
            ready = true;
            while (!pending.isEmpty() && trySend(w, pending.get(0), agreed)) {
                pending.remove(0);
            }
            startPinging();
        });
    }

    /** The host does not speak this client's protocol: nothing more goes out, and the shell is told once. */
    private void markOutdated() {
        if (outdated) {
            return;
        }
        outdated = true;
        stopPinging();
        CN.callSerially(() -> {
            pending.clear();
            if (onOutdated != null) {
                onOutdated.run();
            }
        });
    }

    /**
     * Whether the session stopped for good — the host refused this client's protocol version, or another client took
     * the session over: it does not reconnect.
     */
    public boolean isOutdated() {
        return outdated;
    }

    /** Whether the session stopped because another client took it over (close {@value #CLOSE_SESSION_REPLACED}). */
    public boolean isReplaced() {
        return replaced;
    }

    /** Sends the keep-alive on the EDT, like every other message, while the socket is open. */
    private synchronized void startPinging() {
        stopPinging();
        pinger = new Timer();
        pinger.schedule(new TimerTask() {
            @Override
            public void run() {
                CN.callSerially(() -> {
                    if (ready && !outdated) {
                        trySend(ws, "{\"ping\":true}");
                    }
                });
            }
        }, PING_INTERVAL_MS, PING_INTERVAL_MS);
    }

    private synchronized void stopPinging() {
        if (pinger != null) {
            pinger.cancel();
            pinger = null;
        }
    }

    /**
     * The bootstrap message, the first after the handshake: the client storage (ciphered with the connection key)
     * for the server to populate the scopes.
     */
    private String bootstrapMessage(Cn1Crypto key) {
        Map<String, Object> boot = new HashMap<>();
        boot.put("event", new ArrayList<>());
        Map<String, Object> storage = clientStorage.bootstrap(key);
        if (!storage.isEmpty()) {
            boot.put("storage", storage);
        }
        // Restores the last screen: resends the saved path as the browser's p.path (createApp → safeGo).
        String savedPath = Preferences.get(INTENT_PREF, "");
        if (savedPath != null && !savedPath.isEmpty()) {
            Map<String, Object> browserForm = new HashMap<>();
            browserForm.put("p.path", savedPath);
            boot.put(BROWSER_VSID, browserForm);
        }
        return JSONParser.mapToJson(boot);
    }

    /**
     * A server message (on the WebSocket's thread): parsed here, then applied on the EDT — the scopes, the address and
     * the storage delta — in the same task that hands it to the shell.
     */
    private void handleMessage(String msg) {
        final Map<String, Object> resp;
        try {
            resp = parse(msg);
        } catch (RuntimeException malformed) {
            return; // malformed message — ignored; the previous scopes remain
        }
        final Cn1Crypto key = crypto;
        CN.callSerially(() -> applyMessage(resp, key));
    }

    /** Applies a server message on the EDT and notifies the shell; {@code key} deciphers its storage delta. */
    private void applyMessage(Map<String, Object> resp, Cn1Crypto key) {
        Object u = resp.get("uri");
        if (u != null) {
            uri = u.toString();
            persistIntent(uri);
        }
        List<String> received = new ArrayList<>();
        Object scopesObj = resp.get("scopes");
        if (scopesObj instanceof List) {
            for (Object o : (List<?>) scopesObj) {
                if (o instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> scope = (Map<String, Object>) o;
                    Object id = scope.get("#");
                    if (id != null) {
                        scopes.put(id.toString(), scope);
                        received.add(id.toString());
                    }
                }
            }
        }
        List<String> released = vsids(resp.get("releasedViews"));
        List<String> active = resp.get("activeViews") instanceof List ? vsids(resp.get("activeViews")) : null;
        if (key != null) {
            applyStorageDelta(resp.get("storage"), key, clientStorage);
        }
        listener.onPush(received, released, active);
    }

    private static List<String> vsids(Object listObj) {
        List<String> out = new ArrayList<>();
        if (listObj instanceof List) {
            for (Object o : (List<?>) listObj) {
                if (o != null) {
                    out.add(o.toString());
                }
            }
        }
        return out;
    }

    /** Drops the scope of a view the shell let go of (EDT); the browser's scope stays. */
    public void forget(String vsid) {
        if (vsid != null && !BROWSER_VSID.equals(vsid)) {
            scopes.remove(vsid);
        }
    }

    /** Saves the last navigated path (except login) to restore the screen when reopening the app. */
    private void persistIntent(String u) {
        if (u == null || u.isEmpty() || u.contains("login")) {
            return;
        }
        Preferences.set(INTENT_PREF, u);
    }

    /**
     * Applies the server's storage deltas: deciphers the values with the connection key and stores them, or removes
     * the key when the value is {@code null} or empty (spec §14).
     */
    static void applyStorageDelta(Object storageObj, Cn1Crypto key, Cn1ClientStorage clientStorage) {
        if (!(storageObj instanceof Map)) {
            return;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> delta = (Map<String, Object>) storageObj;
        applyStorageScope(Cn1ClientStorage.SESSION, delta.get(Cn1ClientStorage.SESSION), key, clientStorage);
        applyStorageScope(Cn1ClientStorage.PERSISTENT, delta.get(Cn1ClientStorage.PERSISTENT), key, clientStorage);
        applyStorageScope(Cn1ClientStorage.PERSISTENT_SECURE, delta.get(Cn1ClientStorage.PERSISTENT_SECURE), key,
                clientStorage);
    }

    private static void applyStorageScope(String storageScope, Object entriesObj, Cn1Crypto key,
            Cn1ClientStorage clientStorage) {
        if (!(entriesObj instanceof Map)) {
            return;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> m = (Map<String, Object>) entriesObj;
        for (Map.Entry<String, Object> e : m.entrySet()) {
            Object v = e.getValue();
            if (v instanceof String && !((String) v).isEmpty()) {
                String plain = key.decipher((String) v);
                if (plain != null) {
                    clientStorage.apply(storageScope, e.getKey(), plain);
                }
            } else {
                clientStorage.apply(storageScope, e.getKey(), null); // null/empty = removal
            }
        }
    }

    /**
     * vsid of the current screen: starts from the browser and <b>walks down the {@code contentViewId}
     * chain to the leaf</b>. The server nests the screens (browser → root → home → product/cart/receipt),
     * so the "current" screen is the deepest view without {@code contentViewId}.
     */
    public String currentScreenVsid() {
        Map<String, Object> browser = scopes.get(BROWSER_VSID);
        if (browser == null) {
            return null;
        }
        String vsid = str(browser.get("contentViewId"));
        for (int depth = 0; depth < 16 && vsid != null; depth++) {
            Map<String, Object> scope = scopes.get(vsid);
            String next = scope != null ? str(scope.get("contentViewId")) : null;
            if (next == null) {
                break;
            }
            vsid = next;
        }
        return vsid;
    }

    public Map<String, Object> scope(String vsid) {
        return vsid != null ? scopes.get(vsid) : null;
    }

    public Map<String, Map<String, Object>> allScopes() {
        return scopes;
    }

    public String uri() {
        return uri;
    }

    /** classId is the vsid prefix before the ':'. */
    public static String classIdOf(String vsid) {
        if (vsid == null) {
            return null;
        }
        int i = vsid.indexOf(':');
        return i > 0 ? vsid.substring(0, i) : vsid;
    }

    /**
     * Submits an event to the server (on the EDT); while there is no connection to send it on (before the bootstrap
     * message, or once the connection dropped), it waits.
     */
    public void submit(String vsid, int eventCode, Map<String, Object> form) {
        if (outdated) {
            return;
        }
        long id = ++requestCounter;
        Map<String, Object> msg = new HashMap<>();
        msg.put("requestId", id);
        List<String> ev = new ArrayList<>();
        ev.add(vsid + ":" + eventCode);
        msg.put("event", ev);
        msg.put(vsid, form != null ? form : new HashMap<>());
        if (!ready || !trySend(ws, msg, crypto)) {
            pending.add(msg); // goes out on the next connection, after its bootstrap message
        }
    }

    /** Sends a message on {@code w}, its secrets ciphered with {@code key}; {@code false} when it did not go out. */
    private static boolean trySend(WebSocket w, Map<String, Object> msg, Cn1Crypto key) {
        if (key == null) {
            return false;
        }
        return trySend(w, JSONParser.mapToJson(cipherSecrets(msg, key)));
    }

    /**
     * Sends a text on {@code w} when it is open; {@code false} when it did not go out (no connection, or it closed
     * meanwhile: {@code WebSocket.send} throws when the connection is not open).
     */
    private static boolean trySend(WebSocket w, String text) {
        if (w == null || w.getReadyState() != WebSocketState.OPEN) {
            return false;
        }
        try {
            w.send(text);
            return true;
        } catch (IllegalStateException closed) {
            return false;
        }
    }

    /**
     * The message as it goes out: each {@link SecretValue} of its form ciphered with the key of the connection it goes
     * on — the current one, which the message waited for if it was submitted while the connection was down.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> cipherSecrets(Map<String, Object> msg, Cn1Crypto key) {
        Map<String, Object> out = new HashMap<>(msg);
        for (Map.Entry<String, Object> entry : msg.entrySet()) {
            if (entry.getValue() instanceof Map) {
                Map<String, Object> form = new HashMap<>((Map<String, Object>) entry.getValue());
                for (Map.Entry<String, Object> field : form.entrySet()) {
                    if (field.getValue() instanceof SecretValue) {
                        field.setValue(key.encipher(((SecretValue) field.getValue()).text));
                    }
                }
                out.put(entry.getKey(), form);
            }
        }
        return out;
    }

    // -- util --

    /**
     * Parses a JSON object keeping its {@code null} values: a {@code null} in a storage delta removes the key (spec
     * §14), and Codename One's parser drops them unless asked to keep them.
     */
    static Map<String, Object> parse(String json) {
        try {
            JSONParser parser = new JSONParser();
            parser.setIncludeNullsInstance(true);
            Map<String, Object> parsed = parser.parseJSON(new InputStreamReader(
                    new ByteArrayInputStream(json.getBytes("UTF-8")), "UTF-8"));
            if (parsed == null) {
                throw new IllegalArgumentException("Not a JSON object");
            }
            return parsed;
        } catch (Exception e) {
            throw new RuntimeException("Invalid JSON", e);
        }
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }
}
