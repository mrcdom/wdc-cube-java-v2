package br.com.wdc.store.test.hostile;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.LoggerFactory;

import com.google.gson.JsonParser;

import br.com.wdc.framework.commons.security.ChannelCrypto;
import br.com.wdc.framework.commons.util.Defer;
import br.com.wdc.framework.cube.remote.RemoteAppSecurity;
import br.com.wdc.framework.cube.remote.RemoteApplicationRegistry;
import br.com.wdc.framework.cube.remote.RemoteHostModule;
import br.com.wdc.store.test.util.TestEnvironment;
import br.com.wdc.store.view.remote.host.StoreApplicationImpl;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.javalin.Javalin;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.lifecycle.AfterContainer;
import net.jqwik.api.lifecycle.BeforeContainer;

/**
 * The remote channel after a valid handshake, sent messages no client of this project writes — request ids of any
 * type, events for views that exist and views that do not, with codes out of range, formData of any shape (the real
 * parameter names, with values of any type), and text that is no object or no JSON: the session still answers a valid
 * navigation, and the host logs no error.
 */
class RemoteHostileInputProperties {

    private static final String BROWSER = "7b32e816a191:0";

    private static TestEnvironment env;
    private static final Defer CLEAN_UP = new Defer();
    private static Javalin javalin;
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final ListAppender<ILoggingEvent> LOGS = new ListAppender<>();

    @BeforeContainer
    static void start() {
        env = new TestEnvironment(TestEnvironment.Mode.LOCAL);
        env.start();
        env.resetDatabase();
        var security = RemoteAppSecurity.withKey(new byte[32]);
        var registry = new RemoteApplicationRegistry<>(StoreApplicationImpl::createApp);
        StoreApplicationImpl.initialize(security, registry);
        var module = new RemoteHostModule<>(security, registry, new String[0]);
        module.start(CLEAN_UP);
        javalin = Javalin.create(module::configure).start("127.0.0.1", 0);

        // The framework's Log writes through SLF4J, or, without a factory, straight to System.err: both are watched
        LOGS.start();
        ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).addAppender(LOGS);
        ((Logger) LoggerFactory.getLogger("br.com.wdc")).addAppender(LOGS);
        ORIGINAL_ERR = System.err;
        System.setErr(new PrintStream(new OutputStream() {
            @Override
            public void write(int b) {
                ORIGINAL_ERR.write(b);
                synchronized (ERR) {
                    ERR.write(b);
                }
            }

            @Override
            public void write(byte[] b, int off, int len) {
                ORIGINAL_ERR.write(b, off, len);
                synchronized (ERR) {
                    ERR.write(b, off, len);
                }
            }
        }, true, StandardCharsets.UTF_8));
    }

    private static PrintStream ORIGINAL_ERR;
    private static final ByteArrayOutputStream ERR = new ByteArrayOutputStream();

    /** What the host logged at ERROR since the last call, through either way. */
    private static List<String> errorsLogged() {
        var errors = new ArrayList<String>();
        LOGS.list.stream()
                .filter(e -> e.getLevel().isGreaterOrEqual(Level.ERROR))
                .forEach(e -> errors.add(e.getLoggerName() + ": " + e.getFormattedMessage()
                        + (e.getThrowableProxy() == null ? "" : " — " + e.getThrowableProxy().getClassName() + ": "
                                + e.getThrowableProxy().getMessage())));
        LOGS.list.clear();
        String err;
        synchronized (ERR) {
            err = ERR.toString(StandardCharsets.UTF_8);
            ERR.reset();
        }
        err.lines()
                .filter(line -> line.startsWith("ERROR ["))
                .forEach(errors::add);
        return errors;
    }

    @AfterContainer
    static void stop() {
        System.setErr(ORIGINAL_ERR);
        ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).detachAppender(LOGS);
        ((Logger) LoggerFactory.getLogger("br.com.wdc")).detachAppender(LOGS);
        if (javalin != null) {
            javalin.stop();
        }
        CLEAN_UP.run();
        env.stop();
    }

    @Property(tries = 150)
    void theSessionSurvives_andNothingFailsOnTheHost(@ForAll boolean signedIn,
            @ForAll("messages") List<String> messages) throws Exception {
        errorsLogged();
        var base = "http://127.0.0.1:" + javalin.port();
        var init = HTTP.send(HttpRequest.newBuilder(URI.create(base + "/api/session/init"))
                .build(), HttpResponse.BodyHandlers.ofString());
        var appId = JsonParser.parseString(init.body()).getAsJsonObject().get("appId").getAsString();

        var listener = new Listener();
        var ws = HTTP.newWebSocketBuilder()
                .buildAsync(URI.create(base.replaceFirst("^http", "ws") + "/dispatcher/" + appId), listener)
                .join();
        try {
            var pair = ChannelCrypto.newKeyPair();
            ws.sendText("{\"protocol\":1,\"clientKey\":\"" + ChannelCrypto.encodePublicKey(pair.getPublic())
                    + "\"}", true).join();
            var serverKey = JsonParser.parseString(listener.next()).getAsJsonObject().get("serverKey").getAsString();
            var key = ChannelCrypto.deriveKey(pair.getPrivate(), ChannelCrypto.decodePublicKey(serverKey), appId);
            ws.sendText("{\"event\":[]}", true).join();
            listener.next();
            ws.sendText("{\"requestId\":1,\"event\":[\"" + BROWSER + ":-1\"],\"" + BROWSER
                    + "\":{\"p.path\":\"\"}}", true).join();
            listener.awaitView(LOGIN);
            var requestId = 1L;
            if (signedIn) {
                var login = listener.viewOf(LOGIN);
                ws.sendText("{\"requestId\":" + (++requestId) + ",\"event\":[\"" + login + ":1\"],\"" + login
                        + "\":{\"p.userName\":\"jdoe\",\"p.password\":\"" + ChannelCrypto.cipher(key, "jdoe")
                        + "\"}}", true).join();
                listener.awaitView(HOME);
            }

            for (var message : messages) {
                ws.sendText(resolve(message, listener.views, key, ++requestId), true).join();
            }
            listener.drain();

            ws.sendText("{\"requestId\":1000000000000,\"event\":[\"" + BROWSER + ":-1\"],\"" + BROWSER
                    + "\":{\"p.path\":\"\"}}", true).join();
            String answer;
            do {
                answer = listener.next();
            } while (answer != null && !answer.contains("\"requestId\":1000000000000"));
            if (answer == null) {
                throw new AssertionError("the session no longer answers"
                        + (listener.closed.isDone() ? " (closed: " + listener.closed.getNow(null) + ")" : ""));
            }
            var errors = errorsLogged();
            if (!errors.isEmpty()) {
                throw new AssertionError("the host logged errors: " + errors);
            }
        } finally {
            ws.abort();
        }
    }

    private static final String LOGIN = "c677cda52d14";
    private static final String HOME = "473dbdd7a36a";

    private static final Pattern VIEW = Pattern.compile("\\$V(\\d+)");
    private static final Pattern CIPHER = Pattern.compile("\\$CIPHER:([a-z0-9]*)");

    /**
     * The placeholders of a generated message, at the moment it goes: {@code $V<n>} is the n-th view the host sent so
     * far, {@code $R} the next request id, {@code $CIPHER:<text>} the text ciphered with the connection's key.
     */
    static String resolve(String message, List<String> views, byte[] key, long requestId) {
        var withViews = VIEW.matcher(message)
                .replaceAll(m -> views.isEmpty() ? "none:0"
                        : Matcher.quoteReplacement(views.get(Integer.parseInt(m.group(1)) % views.size())));
        var withCiphers = CIPHER.matcher(withViews)
                .replaceAll(m -> Matcher.quoteReplacement(ChannelCrypto.cipher(key, m.group(1))));
        return withCiphers.replace("$R", String.valueOf(requestId));
    }

    // :: Generators

    static final List<String> PARAMS = List.of("p.path", "p.productId", "p.quantity", "p.userName", "p.password",
            "p.page", "p.query", "p.purchaseId", "p.itemId", "p.id", "p.amount", "p", "", "__proto__");

    static final List<String> PATHS = List.of("", "home", "login", "cart", "product?pr-id=1",
            "product?pr-id=abc", "product?pr-id=1&sign=AAAA", "receipt?rc-id=1", "../../x", "?", "&&&", "%zz",
            "product?pr-id=" + Long.MAX_VALUE, "home?hm-page=-1", "a".repeat(5000));

    static Arbitrary<String> vsids() {
        return Arbitraries.frequencyOf(
                HostileJson.weighted(6, Arbitraries.integers()
                        .between(0, 40)
                        .map(n -> "$V" + n)),
                HostileJson.weighted(1, Arbitraries.oneOf(
                Arbitraries.of(BROWSER, "7b32e816a191:1", "a1b2c3d4e5f6:1", "a1b2c3d4e5f6:2", "a1b2c3d4e5f6:3",
                        "a1b2c3d4e5f6:4", "b3c4d5e6f7a8:5", "7eb485e5f843:3", "c8a1f0e2b7d4:5"),
                Arbitraries.strings()
                        .withChars("0123456789abcdef:")
                        .ofMaxLength(20),
                Arbitraries.of("", ":", "::", "x:y:z", "7b32e816a191", "7b32e816a191:", ":0"))));
    }

    static Arbitrary<String> codes() {
        return Arbitraries.oneOf(
                Arbitraries.integers()
                        .between(-3, 6)
                        .map(String::valueOf),
                Arbitraries.of("", "abc", "1.5", "99999999999", "-99999999999", "0x1", " 1"));
    }

    static Arbitrary<String> formData() {
        var value = Arbitraries.frequencyOf(
                HostileJson.weighted(2, Arbitraries.of(PATHS)
                        .map(HostileJson::quote)),
                HostileJson.weighted(1, Arbitraries.strings()
                        .withChars("abcdefghijklmnopqrstuvwxyz0123456789")
                        .ofMaxLength(10)
                        .map(t -> "\"$CIPHER:" + t + "\"")),
                HostileJson.weighted(5, HostileJson.values(2)));
        var entry = Combinators.combine(Arbitraries.of(PARAMS), value)
                .as((k, v) -> HostileJson.quote(k) + ":" + v);
        return Arbitraries.oneOf(
                entry.list()
                        .ofMaxSize(4)
                        .map(items -> "{" + String.join(",", items) + "}"),
                HostileJson.values(1));
    }

    static Arbitrary<String> requestIds() {
        return Arbitraries.frequencyOf(
                HostileJson.weighted(6, Arbitraries.just("$R")),
                HostileJson.weighted(1, Arbitraries.longs()
                        .between(1, 50)
                        .map(String::valueOf)),
                HostileJson.weighted(1, 
                Arbitraries.of("0", "-1", "null", "\"7\"", "1.5", "true", "[]", "{}", "1e3",
                        "99999999999999999999")));
    }

    static Arbitrary<String> structured() {
        var events = Combinators.combine(vsids(), codes())
                .as((v, c) -> HostileJson.quote(v + ":" + c))
                .list()
                .ofMaxSize(3)
                .map(items -> "[" + String.join(",", items) + "]");
        var oddEvents = Arbitraries.of("null", "\"x\"", "1", "[1,2]", "[null]", "{}", "[[]]");
        var forms = Combinators.combine(vsids(), formData())
                .as((v, f) -> HostileJson.quote(v) + ":" + f)
                .list()
                .ofMaxSize(2);
        return Combinators.combine(requestIds().injectNull(0.2), Arbitraries.oneOf(events, oddEvents)
                .injectNull(0.1), forms)
                .as((id, ev, fs) -> {
                    var parts = new ArrayList<String>();
                    if (id != null) {
                        parts.add("\"requestId\":" + id);
                    }
                    if (ev != null) {
                        parts.add("\"event\":" + ev);
                    }
                    parts.addAll(fs);
                    return "{" + String.join(",", parts) + "}";
                });
    }

    @Provide
    Arbitrary<List<String>> messages() {
        var whole = Arbitraries.frequencyOf(
                HostileJson.weighted(8, structuredWithExtras()),
                HostileJson.weighted(1, HostileJson.notJson()),
                HostileJson.weighted(1, HostileJson.values(1)));
        // within the socket's message size: above it the connection closes (1009), as the protocol has it
        return whole.filter(m -> m.getBytes(StandardCharsets.UTF_8).length < 60_000)
                .list()
                .ofMinSize(1)
                .ofMaxSize(6);
    }

    /** A message with the protocol's fields, and now and then a field of the handshake or the storage out of place. */
    static Arbitrary<String> structuredWithExtras() {
        var extras = Arbitraries.of("", "\"ping\":true", "\"ping\":\"yes\"", "\"storage\":{\"session\":1}",
                "\"storage\":\"x\"", "\"storage\":{\"persistent\":{\"cart\":\"\\ud800\"}}",
                "\"protocol\":1,\"clientKey\":\"AAAA\"", "\"protocol\":2");
        return Combinators.combine(structured(), extras)
                .as((s, extra) -> extra.isEmpty() ? s
                        : s.equals("{}") ? "{" + extra + "}" : s.substring(0, s.length() - 1) + "," + extra + "}");
    }

    private static final class Listener implements WebSocket.Listener {

        final LinkedBlockingQueue<String> messages = new LinkedBlockingQueue<>();
        final CompletableFuture<Integer> closed = new CompletableFuture<>();
        /** Every view the host sent, in the order it first came. */
        final List<String> views = new java.util.concurrent.CopyOnWriteArrayList<>();
        private final List<CharSequence> parts = new ArrayList<>();

        String next() throws InterruptedException {
            return messages.poll(5, TimeUnit.SECONDS);
        }

        void drain() {
            messages.clear();
        }

        String viewOf(String classId) {
            return views.stream()
                    .filter(v -> v.startsWith(classId + ":"))
                    .reduce((a, b) -> b)
                    .orElseThrow(() -> new AssertionError("no view of " + classId + " in " + views));
        }

        void awaitView(String classId) throws InterruptedException {
            var deadline = System.currentTimeMillis() + 5_000;
            while (views.stream().noneMatch(v -> v.startsWith(classId + ":"))) {
                if (System.currentTimeMillis() > deadline) {
                    throw new AssertionError("no view of " + classId + " came; views: " + views);
                }
                Thread.sleep(20);
            }
        }

        private void collectViews(String text) {
            var m = VIEW_ID.matcher(text);
            while (m.find()) {
                if (!views.contains(m.group(1))) {
                    views.add(m.group(1));
                }
            }
        }

        private static final Pattern VIEW_ID = Pattern.compile("\"#\":\"([0-9a-f]{12}:\\d+)\"");

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            parts.add(data);
            if (last) {
                var text = String.join("", parts);
                collectViews(text);
                messages.add(text);
                parts.clear();
            }
            ws.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
            closed.complete(statusCode);
            return null;
        }

        @Override
        public void onError(WebSocket ws, Throwable error) {
            closed.completeExceptionally(error);
        }
    }
}
