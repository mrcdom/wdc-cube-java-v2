package br.com.wdc.store.test.fault;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonParser;

import br.com.wdc.framework.commons.security.ChannelCrypto;
import br.com.wdc.framework.commons.util.Defer;
import br.com.wdc.framework.cube.remote.RemoteAppSecurity;
import br.com.wdc.framework.cube.remote.RemoteApplicationRegistry;
import br.com.wdc.framework.cube.remote.RemoteHostModule;
import br.com.wdc.store.domain.product.ProductCriteria;
import br.com.wdc.store.domain.product.ProductRepository;
import br.com.wdc.store.domain.purchase.PurchaseCriteria;
import br.com.wdc.store.domain.purchase.PurchaseRepository;
import br.com.wdc.store.domain.purchaseitem.PurchaseItem;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemCriteria;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemRepository;
import br.com.wdc.store.test.util.HostErrorLog;
import br.com.wdc.store.test.util.RemoteChannelListener;
import br.com.wdc.store.test.util.TestEnvironment;
import br.com.wdc.store.view.remote.host.StoreApplicationImpl;
import io.javalin.Javalin;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.lifecycle.AfterContainer;
import net.jqwik.api.lifecycle.BeforeContainer;

/**
 * A signed-in user opens a product, adds it to the cart and buys it, while the connection drops right after a step is
 * sent. The client does what the browser does: it reconnects to the same session and sends the step again, with the
 * same request id. Each step takes effect once — the purchase is made once, with the quantity asked — the session
 * stays signed in, and the host logs no error.
 */
class RemoteChannelFaultProperties {

    private static final String BROWSER = "7b32e816a191:0";
    private static final String LOGIN = "c677cda52d14";
    private static final String HOME_PRODUCTS = "a1b2c3d4e5f6";
    private static final String PRODUCT = "48b693f67410";
    private static final String CART = "7eb485e5f843";
    private static final String RECEIPT = "e8d0bd8ae3bc";

    private static TestEnvironment env;
    private static final Defer CLEAN_UP = new Defer();
    private static Javalin javalin;
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final HostErrorLog ERRORS = new HostErrorLog();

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
        ERRORS.start();
    }

    @AfterContainer
    static void stop() {
        ERRORS.stop();
        if (javalin != null) {
            javalin.stop();
        }
        CLEAN_UP.run();
        env.stop();
    }

    enum Drop {
        /** The step goes and its answer comes back. */
        NONE,
        /** The connection drops as soon as the step is sent. */
        AT_ONCE,
        /** The connection drops a moment after the step is sent, while the host may be carrying it out. */
        A_MOMENT_LATER
    }

    @Property(tries = 150)
    void eachStepTakesEffectOnce(@ForAll("drops") List<Drop> drops, @ForAll @IntRange(min = 1, max = 5) int quantity,
            @ForAll @IntRange(min = 0, max = 15) int lateMillis) throws Exception {
        ERRORS.take();
        var productId = ProductRepository.BEAN.get()
                .fetch(new ProductCriteria(), 1)
                .getFirst()
                .id();
        var purchasesBefore = PurchaseRepository.BEAN.get()
                .count(new PurchaseCriteria());
        var story = new ArrayList<String>();

        var base = "http://127.0.0.1:" + javalin.port();
        var init = HTTP.send(HttpRequest.newBuilder(URI.create(base + "/api/session/init"))
                .build(), HttpResponse.BodyHandlers.ofString());
        var appId = JsonParser.parseString(init.body())
                .getAsJsonObject()
                .get("appId")
                .getAsString();
        var conn = Connection.open(base, appId);
        try {
            long requestId = 0;
            conn.send("{\"requestId\":" + (++requestId) + ",\"event\":[\"" + BROWSER + ":-1\"],\"" + BROWSER
                    + "\":{\"p.path\":\"\"}}");
            conn.listener.awaitView(LOGIN);
            var login = conn.listener.viewOf(LOGIN);
            conn.send("{\"requestId\":" + (++requestId) + ",\"event\":[\"" + login + ":1\"],\"" + login
                    + "\":{\"p.userName\":\"jdoe\",\"p.password\":\"" + ChannelCrypto.cipher(conn.key, "jdoe")
                    + "\"}}");
            conn.listener.awaitView(HOME_PRODUCTS);

            record Step(String name, String target, int code, String form, String expect) {
            }
            var steps = List.of(
                    new Step("open the product", HOME_PRODUCTS, 1, "{\"p.productId\":" + productId + "}", PRODUCT),
                    new Step("add " + quantity + " to the cart", PRODUCT, 2, "{\"p.quantity\":" + quantity + "}",
                            CART),
                    new Step("buy", CART, 1, "{}", RECEIPT));
            for (int i = 0; i < steps.size(); i++) {
                var step = steps.get(i);
                var drop = i < drops.size() ? drops.get(i) : Drop.NONE;
                var view = conn.listener.viewOf(step.target());
                var message = "{\"requestId\":" + (++requestId) + ",\"event\":[\"" + view + ":" + step.code()
                        + "\"],\"" + view + "\":" + step.form() + "}";
                story.add(step.name() + " (drop: " + drop + ")");
                conn.send(message);
                if (drop != Drop.NONE) {
                    if (drop == Drop.A_MOMENT_LATER) {
                        Thread.sleep(lateMillis);
                    }
                    conn.ws.abort();
                    conn = Connection.open(base, appId);
                    conn.send(message); // what the browser does with a step it got no answer to
                }
                try {
                    conn.listener.awaitView(step.expect());
                } catch (AssertionError none) {
                    throw new AssertionError("after '" + step.name() + "' no view of " + step.expect() + " came (session " + appId.substring(0, 6) + ")"
                            + "\nsteps: " + story + "\nviews: " + conn.listener.views + "\nmessages: "
                            + conn.listener.messages);
                }
            }

            var problems = new ArrayList<String>();
            var purchases = PurchaseRepository.BEAN.get()
                    .count(new PurchaseCriteria()) - purchasesBefore;
            if (purchases != 1) {
                problems.add(purchases + " purchases made, not 1");
            } else {
                var latest = PurchaseRepository.BEAN.get()
                        .fetch(new PurchaseCriteria()
                                .withOrderBy(PurchaseCriteria.OrderBy.MOST_RECENT_PURCHASE_FIRST), 1)
                        .getFirst();
                var items = PurchaseItemRepository.BEAN.get()
                        .fetch(new PurchaseItemCriteria()
                                .withPurchaseId(latest.id()))
                        .stream()
                        .map(PurchaseItem::amount)
                        .reduce(Integer::sum)
                        .orElse(null);
                if (items == null || items != quantity) {
                    problems.add("bought " + items + ", not " + quantity);
                }
            }
            var errors = ERRORS.take();
            if (!errors.isEmpty()) {
                problems.add("the host logged errors: " + errors);
            }
            if (!problems.isEmpty()) {
                throw new AssertionError(String.join("\n", problems) + "\nsteps: " + story);
            }
        } finally {
            conn.ws.abort();
        }
    }

    @Provide
    Arbitrary<List<Drop>> drops() {
        return Arbitraries.of(Drop.class)
                .list()
                .ofSize(3);
    }

    /** One connection of the session: its handshake done, with the key it agreed on. */
    private record Connection(WebSocket ws, RemoteChannelListener listener, byte[] key) {

        static Connection open(String base, String appId) throws Exception {
            var listener = new RemoteChannelListener();
            var ws = HTTP.newWebSocketBuilder()
                    .buildAsync(URI.create(base.replaceFirst("^http", "ws") + "/dispatcher/" + appId), listener)
                    .join();
            var pair = ChannelCrypto.newKeyPair();
            ws.sendText("{\"protocol\":1,\"clientKey\":\"" + ChannelCrypto.encodePublicKey(pair.getPublic()) + "\"}",
                    true)
                    .join();
            var answer = listener.next();
            if (answer == null) {
                throw new AssertionError("the host did not answer the handshake of a reconnection"
                        + (listener.closed.isDone() ? " (closed: " + listener.closed.handle((c, e) -> c != null ? c
                                : e).getNow(null) + ")" : " (still open)") + "\n" + hostThreads());
            }
            var serverKey = JsonParser.parseString(answer)
                    .getAsJsonObject()
                    .get("serverKey")
                    .getAsString();
            var key = ChannelCrypto.deriveKey(pair.getPrivate(), ChannelCrypto.decodePublicKey(serverKey), appId);
            ws.sendText("{\"event\":[]}", true)
                    .join();
            return new Connection(ws, listener, key);
        }

        /** Where the host's threads are, for a host that stopped answering. */
        static String hostThreads() {
            var out = new StringBuilder();
            Thread.getAllStackTraces().forEach((thread, frames) -> {
                if (java.util.Arrays.stream(frames).anyMatch(f -> f.getClassName().startsWith("br.com.wdc.framework"))) {
                    out.append(thread.getName()).append(" ").append(thread.getState()).append('\n');
                    for (var f : frames) {
                        out.append("    at ").append(f).append('\n');
                    }
                }
            });
            return out.toString();
        }

        void send(String message) {
            ws.sendText(message, true)
                    .join();
        }
    }
}
