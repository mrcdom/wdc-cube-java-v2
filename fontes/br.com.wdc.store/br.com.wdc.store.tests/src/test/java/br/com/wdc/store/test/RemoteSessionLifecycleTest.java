package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import br.com.wdc.framework.commons.security.ChannelCrypto;
import br.com.wdc.framework.commons.util.Defer;
import br.com.wdc.framework.cube.remote.RemoteAppSecurity;
import br.com.wdc.framework.cube.remote.RemoteApplicationRegistry;
import br.com.wdc.framework.cube.remote.RemoteHostModule;
import br.com.wdc.store.test.util.TestEnvironment;
import br.com.wdc.store.view.remote.host.StoreApplicationImpl;
import io.javalin.Javalin;

/**
 * The life of a remote session across its connections, over a real WebSocket: a session is never left held by a
 * connection that is gone, the message it is made from is answered, and a connection that takes it over gets every live
 * view, while the one it replaced is closed with {@code 4004}.
 */
public class RemoteSessionLifecycleTest {

    @ClassRule
    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.LOCAL).withSecurity();

    @org.junit.Rule
    public org.junit.rules.ExternalResource resetDb = new br.com.wdc.store.test.util.ResetDatabaseRule(env);

    private static final Defer CLEAN_UP = new Defer();
    private static RemoteApplicationRegistry<StoreApplicationImpl> registry;
    private static Javalin javalin;
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @BeforeClass
    public static void startHost() {
        var security = RemoteAppSecurity.withKey(new byte[32]);
        registry = new RemoteApplicationRegistry<>(StoreApplicationImpl::createApp);
        StoreApplicationImpl.initialize(security, registry);
        var module = new RemoteHostModule<>(security, registry, new String[0]);
        module.start(CLEAN_UP);
        javalin = Javalin.create(module::configure)
                .start("127.0.0.1", 0);
    }

    @AfterClass
    public static void stopHost() {
        if (javalin != null) {
            javalin.stop();
        }
        CLEAN_UP.run();
    }

    // :: helpers

    private static String newSessionId() throws Exception {
        var init = HTTP.send(HttpRequest.newBuilder(URI.create(base() + "/api/session/init"))
                .build(), HttpResponse.BodyHandlers.ofString());
        return JsonParser.parseString(init.body())
                .getAsJsonObject()
                .get("appId")
                .getAsString();
    }

    private static String base() {
        return "http://127.0.0.1:" + javalin.port();
    }

    private static Socket open(String appId) {
        var listener = new Socket();
        listener.ws = HTTP.newWebSocketBuilder()
                .buildAsync(URI.create(base().replaceFirst("^http", "ws") + "/dispatcher/" + appId), listener)
                .join();
        return listener;
    }

    private static void waitUntil(String what, java.util.function.BooleanSupplier condition) throws Exception {
        var until = System.currentTimeMillis() + 5_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > until) {
                fail("timed out: " + what);
            }
            Thread.sleep(20);
        }
    }

    /** A client's connection: what it receives, in order, and how it closed. */
    private static final class Socket implements WebSocket.Listener {

        WebSocket ws;
        final LinkedBlockingQueue<JsonObject> messages = new LinkedBlockingQueue<>();
        final CompletableFuture<Integer> closed = new CompletableFuture<>();
        private final List<CharSequence> parts = new ArrayList<>();

        void send(String json) {
            ws.sendText(json, true)
                    .join();
        }

        void handshake() throws Exception {
            send("{\"protocol\":1,\"clientKey\":\""
                    + ChannelCrypto.encodePublicKey(ChannelCrypto.newKeyPair()
                            .getPublic())
                    + "\"}");
            var answer = next(m -> m.has("serverKey"));
            assertNotNull("handshake answered", answer);
        }

        /** The next message that matches, within a few seconds; {@code null} if none came. */
        JsonObject next(Predicate<JsonObject> wanted) throws InterruptedException {
            var until = System.currentTimeMillis() + 5_000;
            while (System.currentTimeMillis() < until) {
                var message = messages.poll(100, TimeUnit.MILLISECONDS);
                if (message != null && wanted.test(message)) {
                    return message;
                }
            }
            return null;
        }

        void close() {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "")
                    .join();
        }

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            parts.add(data);
            if (last) {
                messages.add(JsonParser.parseString(String.join("", parts))
                        .getAsJsonObject());
                parts.clear();
            }
            socket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket socket, int statusCode, String reason) {
            closed.complete(statusCode);
            return null;
        }

        @Override
        public void onError(WebSocket socket, Throwable error) {
            closed.completeExceptionally(error);
        }
    }

    // :: tests

    /** The first request of a new page makes the session, and is answered with its id: the client stops waiting. */
    @Test
    public void theRequestASessionIsMadeFrom_isAnswered() throws Exception {
        var appId = newSessionId();
        var tab = open(appId);
        tab.handshake();

        tab.send("{\"requestId\":0,\"event\":[]}");
        var answer = tab.next(m -> m.has("requestId"));
        assertNotNull("the request the session was made from is answered", answer);
        assertEquals(0, answer.get("requestId")
                .getAsInt());
        tab.close();
    }

    /**
     * A second connection of a session opens and closes before its handshake, while the first is attached; then the first
     * closes. The session is let go of — no connection holds it — instead of being kept alive forever by the first,
     * already gone.
     */
    @Test
    public void aSessionWhoseConnectionsAreAllGone_isLetGoOf() throws Exception {
        var appId = newSessionId();
        var first = open(appId);
        first.handshake();
        first.send("{\"event\":[]}");
        waitUntil("the session is made", () -> registry.get(appId) != null);

        var second = open(appId); // takes the session over, and never says anything
        waitUntil("the first one is let go of", () -> registry.get(appId)
                .getWsSession() == null);
        second.close();

        waitUntil("the session is released", () -> registry.get(appId) == null);
    }

    /** A connection that takes a session over is attached by its handshake, and gets every live view. */
    @Test
    public void aConnectionThatTakesTheSessionOver_getsEveryLiveView() throws Exception {
        var appId = newSessionId();
        var first = open(appId);
        first.handshake();
        first.send("{\"event\":[]}");
        assertNotNull(first.next(m -> m.has("scopes")));

        var second = open(appId);
        second.handshake();
        var redraw = second.next(m -> m.has("activeViews"));
        assertNotNull("the takeover's first write lists every live view", redraw);
        assertTrue(redraw.getAsJsonArray("activeViews")
                .size() > 0);
        assertTrue("and draws them again", redraw.has("scopes"));

        var app = registry.get(appId);
        assertNotNull(app);
        assertNotNull("attached to the new connection", app.getWsSession());
        assertEquals("the replaced connection is told so, and closed", 4004, first.closed.get(5, TimeUnit.SECONDS)
                .intValue());
        second.close();
        waitUntil("released once its last connection closed", () -> registry.get(appId) == null);
        assertNull(registry.get(appId));
    }

    /**
     * The sessions of a user ended, and the user changed: the remote view signed in as that user is signed out, as an
     * action of its own, and its page gets the login. One whose user did not change stays signed in.
     */
    @Test
    public void aRemoteViewWhoseUserChanged_isSignedOut_whenTold() throws Exception {
        var appId = newSessionId();
        var tab = open(appId);
        tab.handshake();
        tab.send("{\"event\":[]}");
        waitUntil("the session is made", () -> registry.get(appId) != null);
        var app = registry.get(appId);
        var subject = new br.com.wdc.store.presentation.presenter.open.login.structs.Subject();
        subject.setId(br.com.wdc.store.scripts.sgbd.DBReset.JOHN_DOE_ID);
        subject.setNickName("John Doe");
        subject.setStamp("what jdoe was before the change");
        app.getSupport()
                .runAsAction(() -> app.setSubject(subject));

        br.com.wdc.store.view.remote.host.RemoteHostBootstrap.signOutUser(br.com.wdc.store.scripts.sgbd.DBReset.JANE_ROE_ID);
        Thread.sleep(200);
        assertNotNull("another user's notice leaves it alone", app.getSubject());

        br.com.wdc.store.view.remote.host.RemoteHostBootstrap.signOutUser(br.com.wdc.store.scripts.sgbd.DBReset.JOHN_DOE_ID);
        waitUntil("signed out", () -> app.getSubject() == null);
        assertNotNull("the page is told", tab.next(m -> m.has("uri") && m.get("uri")
                .getAsString()
                .startsWith("login")));
        tab.close();
    }
}
