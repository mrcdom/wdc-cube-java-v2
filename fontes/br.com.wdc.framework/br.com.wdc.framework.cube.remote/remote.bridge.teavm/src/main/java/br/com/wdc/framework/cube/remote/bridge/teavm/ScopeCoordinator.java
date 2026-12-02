package br.com.wdc.framework.cube.remote.bridge.teavm;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.teavm.jso.browser.Location;
import org.teavm.jso.browser.Storage;
import org.teavm.jso.browser.Window;
import org.teavm.jso.dom.html.HTMLElement;

import br.com.wdc.framework.cube.remote.bridge.teavm.interop.Console;
import br.com.wdc.framework.cube.remote.bridge.teavm.interop.Cookies;
import br.com.wdc.framework.cube.remote.bridge.teavm.interop.WebCrypto;

/**
 * Core coordinator that manages:
 * <ul>
 * <li>WebSocket connection to remote.host (via FlushRequestContext)</li>
 * <li>Reconnection with exponential backoff (via ReconnectController)</li>
 * <li>View garbage collection (via ViewGarbageCollector)</li>
 * <li>View factory registry (viewId → view constructor)</li>
 * <li>Scope distribution (vsid → ViewScope)</li>
 * <li>Form field collection and event submission</li>
 * <li>Render scheduling via requestAnimationFrame (no recursion)</li>
 * </ul>
 */
public class ScopeCoordinator {

    public static ScopeCoordinator INSTANCE;

    /**
     * Configures and creates the singleton. Must be called once by the shell
     * before any other use, passing the sync namespace (e.g. {@code "~rt:"}).
     */
    public static void configure(String syncNamespace) {
        INSTANCE = new ScopeCoordinator(syncNamespace);
    }

    public static final String BROWSER_VID = "7b32e816a191";
    public static final String BROWSER_VSID = BROWSER_VID + ":0";

    /**
     * Browser View field, set by this client, that holds when the host refused the protocol version: the shell then
     * tells the user the page is out of date — in its own words, or {@link #OUTDATED_MESSAGE} — and its OK reloads the
     * page.
     */
    public static final String OUTDATED_FIELD = "error.outdated";
    /** Set with {@link #OUTDATED_FIELD} when the bridge stopped because another tab or window took the session over. */
    public static final String REPLACED_FIELD = "error.replaced";

    /** A default text for a shell to tell the user when the host refused the protocol version. */
    public static final String OUTDATED_MESSAGE = "This page is out of date. Reload it to continue.";

    /** localStorage key used to persist the last visited path for native shell restore. */
    private static final String STORAGE_KEY_INTENT = "session.intent";

    // -- Public fields --

    public final String id;
    public final Map<String, ViewScope> viewMap = new LinkedHashMap<>();
    public boolean isConnected = false;
    public String path = "";

    /** Session-scoped storage: in-memory, lives while the tab is open. */
    public final ClientStorage sessionStorage;
    /** Persistent-scoped storage: backed by localStorage, survives page reload. */
    public final ClientStorage persistentStorage;

    public final FlushRequestContext contextExchanger;
    public final ReconnectController reconnectController;
    public final ViewGarbageCollector viewGarbageCollector;

    // -- Private fields --

    private final Map<String, Function<String, RemoteView>> viewFactoryMap = new LinkedHashMap<>();
    private final Map<String, RemoteView> viewInstanceMap = new LinkedHashMap<>();
    private Map<String, Object> formMap = new LinkedHashMap<>();
    private String baseWebSocketUrl = "";

    private ScopeCoordinator(String syncNamespace) {
        viewMap.put(BROWSER_VSID, new ViewScope(BROWSER_VSID));

        String appIdFromCookie = Cookies.get("app_id");
        if (appIdFromCookie != null && !appIdFromCookie.isEmpty()) {
            Cookies.remove("app_id");
        }

        String appId = Storage.getSessionStorage().getItem("app_id");
        if (appId == null || appId.isEmpty()) {
            appId = appIdFromCookie;
            if (appId != null && !appId.isEmpty()) {
                Storage.getSessionStorage().setItem("app_id", appId);
            } else {
                appId = generateId() + ".fake";
            }
        }
        this.id = appId;

        // syncNamespace (e.g. '~rt:') qualifies keys for WebSocket sync and isolates
        // the shell's data from other shells on the same origin.
        EncryptedLocalStorage.configure(syncNamespace);
        this.sessionStorage = new ClientStorage.SessionStorageClientStorage(syncNamespace, () -> EncryptedLocalStorage.INSTANCE);
        this.persistentStorage = new ClientStorage.LocalStorageClientStorage(
                syncNamespace, () -> EncryptedLocalStorage.INSTANCE);

        String protocol = getLocationProtocol();
        String wsProtocol = "https:".equals(protocol) ? "wss://" : "ws://";
        String host = getLocationHost();
        this.baseWebSocketUrl = wsProtocol + host;

        this.contextExchanger = new FlushRequestContext(this);
        this.reconnectController = new ReconnectController(this);
        this.viewGarbageCollector = new ViewGarbageCollector(this);
    }

    // -- Public API --

    public String getBaseWebSocketUrl() {
        return baseWebSocketUrl;
    }

    public void registerView(String viewId, Function<String, RemoteView> factory) {
        viewFactoryMap.put(viewId, factory);
    }

    public void start() {
        Console.log("App ID: " + id);

        assureContextExchangerIsConnected();

        Window.current().addEventListener("popstate", evt -> onPopState());

        String hash = getLocationHash();
        if (hash.length() > 1) {
            // Browser: hash survives F5 — use it directly.
            path = hash.substring(1);
        } else {
            // Tauri native shell: WebView always starts fresh without a hash.
            // Restore the last visited path from persistent storage so the user
            // returns to the same screen after closing and reopening the app.
            String saved = persistentStorage.get(STORAGE_KEY_INTENT);
            path = (saved != null && !saved.isEmpty()) ? saved : "/";
        }
        setFormField(BROWSER_VSID, "p.path", path);
        submit(BROWSER_VSID, -1);
    }

    public void assureContextExchangerIsConnected() {
        contextExchanger.open(reconnectController.url);
    }

    // -- Storage --

    /**
     * Builds the bootstrap {@code storage} map sent once the connection agreed on its key.
     * All values are ciphered asynchronously with that key. Calls {@code onDone} when complete
     * (whether or not any storage was produced). If there is no connection key,
     * or all scopes are empty, calls {@code onDone} immediately.
     */
    public void buildBootstrapStorage(Runnable onDone) {
        if (!DataSecurity.hasKey()) {
            onDone.run();
            return;
        }

        var sessionEntries    = sessionStorage.all();
        var persistentEntries = persistentStorage.all();
        var secureEntries     = persistentStorage.secure().all();

        int total = sessionEntries.size() + persistentEntries.size() + secureEntries.size();
        if (total == 0) {
            onDone.run();
            return;
        }

        var sessionMap    = new LinkedHashMap<String, String>();
        var persistentMap = new LinkedHashMap<String, String>();
        var secureMap     = new LinkedHashMap<String, String>();
        int[] remaining   = {total};

        Runnable checkDone = () -> {
            remaining[0]--;
            if (remaining[0] == 0) {
                var out = new LinkedHashMap<String, Object>();
                if (!sessionMap.isEmpty())    out.put("session",           sessionMap);
                if (!persistentMap.isEmpty()) out.put("persistent",        persistentMap);
                if (!secureMap.isEmpty())     out.put("persistent-secure", secureMap);
                contextExchanger.pendingStorage = out.isEmpty() ? null : out;
                onDone.run();
            }
        };

        cipherEntries(sessionEntries,    sessionMap,    checkDone);
        cipherEntries(persistentEntries, persistentMap, checkDone);
        cipherEntries(secureEntries,     secureMap,     checkDone);
    }

    private static void cipherEntries(Map<String, String> entries, Map<String, String> out, Runnable checkDone) {
        for (var entry : entries.entrySet()) {
            var key   = entry.getKey();
            var value = entry.getValue();
            DataSecurity.cipher(value, ciphered -> {
                if (!ciphered.isEmpty()) {
                    out.put(key, ciphered);
                }
                checkDone.run();
            });
        }
    }

    /**
     * Applies a storage delta received from the server.
     * Null/empty values mean removal; non-empty values are deciphered and stored.
     */
    @SuppressWarnings("unchecked")
    public void applyStorageDelta(Map<String, Object> delta) {
        applyScope((Map<String, Object>) delta.get("session"),           sessionStorage);
        applyScope((Map<String, Object>) delta.get("persistent"),        persistentStorage);
        applyScope((Map<String, Object>) delta.get("persistent-secure"), persistentStorage.secure());
    }

    private static void applyScope(Map<String, Object> scope, ClientStorage storage) {
        if (scope == null) return;
        for (var entry : scope.entrySet()) {
            var key     = entry.getKey();
            var ciphered = entry.getValue();
            if (!(ciphered instanceof String s) || s.isEmpty()) {
                storage.remove(key);
            } else {
                DataSecurity.decipher(s, plaintext -> {
                    if (!plaintext.isEmpty()) {
                        storage.set(key, plaintext);
                    }
                });
            }
        }
    }

    /**
     * Persists the current navigation path to {@link #persistentStorage} so that
     * native shells (Tauri desktop/mobile) can restore it on next launch.
     * <p>
     * Login paths are intentionally excluded — the server will redirect there
     * automatically if the session is not valid.
     */
    void persistUri(String u) {
        if (u == null || u.isEmpty() || u.startsWith("/login")) return;
        persistentStorage.set(STORAGE_KEY_INTENT, u);
    }

    // -- Protocol version --

    /** Whether the host refused this client's protocol version (the page is out of date). */
    public boolean isOutdated() {
        return contextExchanger.isOutdated();
    }

    /**
     * Shows that the page must be reloaded: sets {@link #OUTDATED_FIELD} on the Browser View — and
     * {@link #REPLACED_FIELD} when another tab or window took the session over — whose view is created if the host
     * never sent its scope (a refusal comes before any scope).
     */
    void showOutdated(boolean replaced) {
        var scope = viewMap.get(BROWSER_VSID);
        var values = scope.getValues();
        values.remove("error.cause");
        values.remove("error.numAttempt");
        values.remove("error.delay");
        values.put(OUTDATED_FIELD, true);
        values.put(REPLACED_FIELD, replaced);
        ensureViewInstance(BROWSER_VSID);
        scope.forceUpdate();
    }

    // -- Scope application --

    /**
     * Applies the scopes the host sent. A view is created when its scope first arrives — which may be in a later
     * message than the one where its parent started pointing at it ({@code "contentViewId"}): the parent, drawn then
     * without it, is drawn again once the view exists.
     */
    @SuppressWarnings("unchecked")
    public void applyScopes(List<?> scopeList) {
        List<String> created = null;
        for (int i = 0, len = scopeList.size(); i < len; i++) {
            var item = scopeList.get(i);
            if (item instanceof Map<?, ?> scopeMap) {
                var map = (Map<String, Object>) scopeMap;
                var vsidObj = map.get("#");
                if (vsidObj instanceof String vsid) {
                    ViewScope viewScope = viewMap.computeIfAbsent(vsid, ViewScope::new);

                    if (ensureViewInstance(vsid)) {
                        if (created == null) {
                            created = new ArrayList<>();
                        }
                        created.add(vsid);
                    }

                    viewScope.setValues(map);
                }
            }
        }
        if (created != null) {
            redrawReferrers(created);
        }
    }

    /** Draws again each view whose scope points at one of the views just created ({@code "<field>ViewId(s)"}). */
    private void redrawReferrers(List<String> created) {
        for (var scope : viewMap.values()) {
            if (created.contains(scope.getVsid())) {
                continue; // drawn with its own values
            }
            for (var entry : scope.getValues().entrySet()) {
                var key = entry.getKey();
                var value = entry.getValue();
                boolean refers = key.endsWith("ViewId") && value instanceof String id && created.contains(id)
                        || key.endsWith("ViewIds") && value instanceof List<?> ids && ids.stream().anyMatch(created::contains);
                if (refers) {
                    scope.forceUpdate();
                    break;
                }
            }
        }
    }

    /** @return whether the view was created now */
    private boolean ensureViewInstance(String vsid) {
        if (viewInstanceMap.containsKey(vsid))
            return false;

        int colonIdx = vsid.indexOf(':');
        String viewId = colonIdx > 0 ? vsid.substring(0, colonIdx) : vsid;

        var factory = viewFactoryMap.get(viewId);
        if (factory == null) {
            Console.warn("No view factory for viewId: " + viewId);
            return false;
        }

        var view = factory.apply(vsid);
        viewInstanceMap.put(vsid, view);

        var scope = viewMap.get(vsid);
        if (scope != null) {
            scope.setForceUpdate(view::forceUpdate);
        }

        viewGarbageCollector.mount(vsid);
        return true;
    }

    // -- Form fields and event submission --

    /** A value that goes out ciphered with the key of the connection it goes on (a password). */
    public void setSecretFormField(String vsid, String fieldName, String fieldValue) {
        setFormField(vsid, fieldName, new SecretValue(fieldValue));
    }

    @SuppressWarnings("unchecked")
    public void setFormField(String vsid, String fieldName, Object fieldValue) {
        Map<String, Object> formData = (Map<String, Object>) formMap.computeIfAbsent(vsid, k -> new LinkedHashMap<>());
        formData.put(fieldName, fieldValue);
    }

    public void submit(String vsid, int eventId) {
        Map<String, Object> oldFormMap = this.formMap;
        this.formMap = new LinkedHashMap<>();
        boolean silent = BROWSER_VSID.equals(vsid);
        contextExchanger.submit(oldFormMap, vsid, eventId, silent);
    }

    public void submitSilent(String vsid, int eventId) {
        Map<String, Object> oldFormMap = this.formMap;
        this.formMap = new LinkedHashMap<>();
        contextExchanger.submit(oldFormMap, vsid, eventId, true);
    }

    // -- View tree access --

    public RemoteView getViewInstance(String vsid) {
        return vsid != null ? viewInstanceMap.get(vsid) : null;
    }

    public ViewScope getViewScope(String vsid) {
        return vsid != null ? viewMap.get(vsid) : null;
    }

    public HTMLElement getViewElement(String vsid) {
        var view = getViewInstance(vsid);
        return view != null ? view.getElement() : null;
    }

    public boolean isSubmitting() {
        var scope = viewMap.get(BROWSER_VSID);
        if (scope != null) {
            return scope.getBoolean("submitting");
        }
        return false;
    }

    // -- Browser navigation --

    private void onPopState() {
        String hash = getLocationHash();
        if (hash.startsWith("#") && hash.length() > 1) {
            String newPath = hash.substring(1);
            if (!newPath.equals(path)) {
                path = newPath;
                setFormField(BROWSER_VSID, "p.path", newPath);
                submit(BROWSER_VSID, -2);
            }
        }
    }

    // -- JS interop --

    private static String getLocationProtocol() {
        return Location.current().getProtocol();
    }

    private static String getLocationHost() {
        return Location.current().getHost();
    }

    private static String getLocationHash() {
        var hash = Location.current().getHash();
        return hash != null ? hash : "";
    }

    private static String generateId() {
        var bytes = WebCrypto.getRandomBytes(16);
        var sb = new StringBuilder(32);
        for (var b : bytes) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }
}
