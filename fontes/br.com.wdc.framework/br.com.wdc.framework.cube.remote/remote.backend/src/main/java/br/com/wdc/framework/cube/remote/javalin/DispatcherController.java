package br.com.wdc.framework.cube.remote.javalin;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import org.apache.commons.lang3.StringUtils;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.ToNumberPolicy;
import com.google.gson.reflect.TypeToken;

import br.com.wdc.framework.commons.log.Log;
import br.com.wdc.framework.commons.security.ChannelCrypto;
import br.com.wdc.framework.cube.remote.CapacityExceededException;
import br.com.wdc.framework.cube.remote.RemoteAppSecurity;
import br.com.wdc.framework.cube.remote.RemoteApplication;
import br.com.wdc.framework.cube.remote.RemoteApplicationRegistry;
import br.com.wdc.framework.cube.remote.RemoteDataSecurity;
import io.javalin.config.JavalinConfig;
import io.javalin.websocket.WsCloseContext;
import io.javalin.websocket.WsConnectContext;
import io.javalin.websocket.WsContext;
import io.javalin.websocket.WsErrorContext;
import io.javalin.websocket.WsMessageContext;

/**
 * Generic WebSocket dispatcher controller for remote applications.
 * <p>
 * Each application module creates its own instance with its own registry and security.
 * Routes are registered under a configurable context path.
 */
public final class DispatcherController {

    private static final Log LOG = Log.getLogger(DispatcherController.class);

    private static final int CLOSE_SESSION_INVALID = 4001;
    private static final int CLOSE_UNSUPPORTED_PROTOCOL = 4002;
    private static final int CLOSE_CAPACITY_EXCEEDED = 4003;
    private static final int CLOSE_SESSION_REPLACED = 4004;

    /** The versions of the remote protocol this host speaks. */
    public static final int PROTOCOL = 1;

    private static final Gson GSON = new GsonBuilder()
            .serializeNulls()
            .setObjectToNumberStrategy(ToNumberPolicy.DOUBLE)
            .create();

    private static final TypeToken<Map<String, Object>> REQUEST_TYPE =
            new TypeToken<Map<String, Object>>() {};

    private final RemoteApplicationRegistry<? extends RemoteApplication> registry;
    private final RemoteAppSecurity security;

    private final ConcurrentHashMap<String, Handler> activeHandlers = new ConcurrentHashMap<>();

    public DispatcherController(RemoteApplicationRegistry<? extends RemoteApplication> registry,
                                RemoteAppSecurity security) {
        this.registry = registry;
        this.security = security;
    }

    /**
     * Registers WebSocket dispatcher routes for the given context paths.
     */
    public void configure(JavalinConfig config, String... contextPaths) {
        // Root-level dispatcher (no context prefix)
        config.routes.ws("/dispatcher/{id}", ws -> {
            ws.onConnect(this::handleConnect);
            ws.onMessage(this::handleMessage);
            ws.onClose(this::handleClose);
            ws.onError(this::handleError);
        });

        for (String ctx : contextPaths) {
            config.routes.ws("/" + ctx + "/dispatcher/{id}", ws -> {
                ws.onConnect(this::handleConnect);
                ws.onMessage(this::handleMessage);
                ws.onClose(this::handleClose);
                ws.onError(this::handleError);
            });
        }
    }

    private void handleConnect(WsConnectContext ctx) {
        try {
            String sessionId = ctx.pathParam("id");
            // The connection takes the session's handler over in the same step that finds it: a close of the previous
            // connection, coming at the same time, then sees it superseded and leaves the handler in place
            var replaced = new WsContext[1];
            Handler handler = activeHandlers.compute(sessionId, (id, current) -> {
                var taken = current != null ? current : new Handler(id, security, registry);
                replaced[0] = taken.takeOver(ctx);
                return taken;
            });
            handler.letGoOfReplaced(replaced[0]);
            handler.onConnectOpen(ctx);
            LOG.debug("WebSocket dispatcher connected for session: {}", RemoteAppSecurity.logName(sessionId));
        } catch (Exception e) {
            LOG.error("Error during WebSocket connect", e);
            try {
                ctx.closeSession();
            } catch (Exception closeErr) {
                LOG.warn("Error closing session", closeErr);
            }
        }
    }

    private void handleMessage(WsMessageContext ctx) {
        try {
            String sessionId = ctx.pathParam("id");
            Handler handler = activeHandlers.get(sessionId);
            if (handler != null) {
                handler.onMessage(ctx);
            }
        } catch (Exception e) {
            LOG.error("Error during WebSocket message", e);
        }
    }

    private void handleClose(WsCloseContext ctx) {
        try {
            String sessionId = ctx.pathParam("id");
            Handler handler = activeHandlers.get(sessionId);
            if (handler != null) {
                handler.onClose(ctx, activeHandlers);
            }
        } catch (Exception e) {
            LOG.warn("Error during WebSocket close", e);
        }
    }

    private void handleError(WsErrorContext ctx) {
        try {
            String sessionId = ctx.pathParam("id");
            Handler handler = activeHandlers.get(sessionId);
            if (handler != null) {
                handler.onError(ctx);
            }
        } catch (Exception e) {
            LOG.error("Error in WebSocket error handler", e);
        }
    }

    // :: Inner handler per session

    private static final class Handler {

        private final String appId;
        private final RemoteAppSecurity security;
        private final RemoteApplicationRegistry<? extends RemoteApplication> registry;

        /** The key the current connection agreed on; {@code null} until its handshake. */
        private volatile byte[] channelKey;
        /**
         * The connection the session is on, and its id: both set when a connection takes the handler over
         * ({@code handleConnect}), cleared when that connection closes.
         */
        private volatile WsContext wsSession;
        private volatile String activeWsSessionId;

        Handler(String appId, RemoteAppSecurity security,
                RemoteApplicationRegistry<? extends RemoteApplication> registry) {
            this.appId = appId;
            this.security = security;
            this.registry = registry;
        }

        /**
         * The connection becomes the session's: until its handshake it has no key. In one step with the handshake's
         * check ({@link #handshake}), so a handshake of the connection replaced, still under way, never puts its key or
         * its socket in place of this one's.
         *
         * @return the connection it replaced, or {@code null}
         */
        synchronized WsContext takeOver(WsConnectContext ctx) {
            var previous = this.wsSession;
            this.activeWsSessionId = ctx.sessionId();
            this.wsSession = ctx;
            this.channelKey = null;
            return previous;
        }

        /**
         * The session lets go of the connection a newer one replaced: what is written goes to no dead or stale socket,
         * and with no socket the session expires as one whose client went away — unless the new connection's handshake
         * attaches it first. The replaced connection is closed with {@code 4004 session_replaced}: a page still open
         * on it (a duplicated tab) stops and tells its user, instead of staying silently frozen — and does not reconnect,
         * which would take the session back from the other.
         */
        void letGoOfReplaced(WsContext replaced) {
            if (replaced == null) {
                return;
            }
            RemoteApplication app = registry.get(appId);
            if (app != null) {
                app.detachWsSession(replaced.sessionId());
            }
            try {
                replaced.closeSession(CLOSE_SESSION_REPLACED, "session_replaced");
            } catch (Exception alreadyClosed) {
                LOG.debug("The replaced connection of session {} was closed already",
                        RemoteAppSecurity.logName(appId));
            }
        }

        void onConnectOpen(WsConnectContext ctx) {
            try {
                String sessionId = ctx.pathParam("id");
                if (StringUtils.isBlank(sessionId) || !sessionId.equals(this.appId)) {
                    LOG.warn("WebSocket connection rejected: session ID mismatch");
                    ctx.closeSession(CLOSE_SESSION_INVALID, "reload_required");
                    return;
                }

                if (!security.isSessionId(this.appId)) {
                    LOG.warn("WebSocket connection rejected: invalid session ID signature");
                    ctx.closeSession(CLOSE_SESSION_INVALID, "reload_required");
                    return;
                }

                // A new connection agrees on its own key in its first message (the key was cleared on takeOver)
                ctx.enableAutomaticPings(15, TimeUnit.SECONDS);

                LOG.debug("WebSocket connection established for session: {} (wsId: {})", RemoteAppSecurity.logName(appId),
                        this.activeWsSessionId);

            } catch (Exception e) {
                LOG.error("Error during WebSocket connection open", e);
                try {
                    ctx.closeSession();
                } catch (Exception closeError) {
                    LOG.warn("Error closing session after error", closeError);
                }
            }
        }

        void onMessage(WsMessageContext ctx) {
            try {
                String jsonRequest = ctx.message();

                if (!ctx.sessionId().equals(this.activeWsSessionId)) {
                    return; // a connection a newer one replaced
                }

                Map<String, Object> request = parseRequest(jsonRequest);
                if (request.isEmpty()) {
                    return;
                }

                if (this.channelKey == null) {
                    handshake(ctx, request);
                    return;
                }

                long started = System.nanoTime();
                boolean failed = true;
                try {
                    var existing = registry.get(appId);
                    RemoteApplication app = getOrCreateApp(existing, request);
                    processRequest(app, request, app != existing);
                    failed = false;
                } finally {
                    registry.messageHandled(System.nanoTime() - started, failed);
                }

            } catch (CapacityExceededException e) {
                LOG.warn("WebSocket rejected (capacity exceeded) for session: {}", RemoteAppSecurity.logName(this.appId));
                try {
                    ctx.closeSession(CLOSE_CAPACITY_EXCEEDED, "capacity_exceeded");
                } catch (Exception closeErr) {
                    LOG.warn("Error closing session after capacity rejection", closeErr);
                }
            } catch (Exception e) {
                LOG.error("Unexpected error in WebSocket message handler", e);
            }
        }

        void onClose(WsCloseContext ctx, ConcurrentHashMap<String, Handler> handlers) {
            try {
                ctx.disableAutomaticPings();

                String closingWsId = ctx.sessionId();
                // Leaves the handlers only while this is still the session's connection, in one step with the check: a
                // reconnection taking the handler over at the same time is either before it (and the close is
                // ignored) or after it (and gets a handler of its own)
                var closedActive = new boolean[1];
                handlers.computeIfPresent(appId, (id, current) -> {
                    if (current != this || !closingWsId.equals(this.activeWsSessionId)) {
                        return current;
                    }
                    closedActive[0] = true;
                    this.activeWsSessionId = null;
                    this.wsSession = null;
                    return null;
                });
                if (!closedActive[0]) {
                    LOG.debug("Ignoring close for superseded WebSocket session: {} (active: {})", closingWsId,
                            this.activeWsSessionId);
                    return;
                }

                RemoteApplication app = registry.get(appId);
                if (app != null) {
                    // the application lets go of this connection only: one a reconnection attached meanwhile stays.
                    // It may hold none already — this connection closed before its handshake, after replacing the one
                    // attached — and is released all the same: its client is gone
                    app.detachWsSession(closingWsId);
                    if ((!app.isAuthenticated() || registry.isImmediateRelease()) && registry.releaseIfIdle(app)) {
                        LOG.debug("Released session on disconnect: {}", RemoteAppSecurity.logName(appId));
                    }
                }
                LOG.debug("WebSocket connection closed for session: {}", RemoteAppSecurity.logName(appId));

            } catch (Exception e) {
                LOG.warn("Error during WebSocket close", e);
            }
        }

        /**
         * Whether the error is the network's: the socket's input or output failing ({@code IOException} — a closed
         * channel, a broken pipe, a reset), alone or as the cause of another.
         */
        static boolean isDisconnection(Throwable error) {
            for (var e = error; e != null; e = e.getCause() == e ? null : e.getCause()) {
                if (e instanceof IOException) {
                    return true;
                }
            }
            return false;
        }

        void onError(WsErrorContext ctx) {
            try {
                ctx.disableAutomaticPings();
                Throwable error = ctx.error();

                // An error of the connection itself: the network dropped it (routine), or the client broke the protocol
                // (a frame too large, invalid UTF-8) or went quiet past the idle timeout. Nothing failed in the session,
                // and its user, once reconnected, gets no alert; the connection closes and its close lets go of it
                if (isDisconnection(error)) {
                    LOG.debug("WebSocket closed abruptly for session {}: {}", RemoteAppSecurity.logName(appId),
                            error.getMessage());
                } else {
                    LOG.warn("WebSocket error for session {}: {}", RemoteAppSecurity.logName(appId), error.toString());
                }
            } catch (Exception e) {
                LOG.error("Error in WebSocket error handler", e);
            }
        }

        /**
         * The message as the protocol defines it: one JSON object, whose {@code event}, when present, is a list of
         * strings. Anything else is the client's mistake, discarded with one line in the log — not a failure of this
         * host, and nothing the user did.
         */
        private Map<String, Object> parseRequest(String jsonRequest) {
            Map<String, Object> request;
            try {
                request = GSON.fromJson(jsonRequest, REQUEST_TYPE.getType());
            } catch (RuntimeException parseError) {
                return discarded("not a JSON object: " + firstLine(parseError.getMessage()));
            }
            if (request == null) {
                return discarded("not a JSON object");
            }
            var event = request.get("event");
            if (event != null && !(event instanceof List<?> items && items.stream().allMatch(String.class::isInstance))) {
                return discarded("its event is not a list of strings");
            }
            return request;
        }

        private Map<String, Object> discarded(String why) {
            LOG.warn("Discarded a WebSocket message of session {}: {}", RemoteAppSecurity.logName(this.appId), why);
            return Collections.emptyMap();
        }

        private static String firstLine(String text) {
            if (text == null) {
                return "";
            }
            var end = text.indexOf('\n');
            var line = end < 0 ? text : text.substring(0, end);
            return line.length() > 200 ? line.substring(0, 200) + "…" : line;
        }

        /**
         * The first message of a connection (protocol 1): {@code {"protocol": 1, "clientKey": "<P-256 key>"}}. The
         * answer carries the host's key, and both ends derive the connection's key. A message with another version,
         * or none, is answered with {@code unsupported-protocol}, and the connection is closed.
         */
        private void handshake(WsMessageContext ctx, Map<String, Object> request) {
            var protocol = request.get("protocol") instanceof Number n ? n.intValue() : null;
            var clientKey = request.get("clientKey") instanceof String k ? k : null;
            if (protocol == null || protocol != PROTOCOL || clientKey == null) {
                LOG.warn("WebSocket refused: unsupported protocol {} for session: {}", protocol,
                        RemoteAppSecurity.logName(this.appId));
                ctx.send("{\"error\":\"unsupported-protocol\",\"protocols\":[" + PROTOCOL + "]}");
                ctx.closeSession(CLOSE_UNSUPPORTED_PROTOCOL, "unsupported_protocol");
                return;
            }

            byte[] key;
            String serverKey;
            try {
                var peer = ChannelCrypto.decodePublicKey(clientKey);
                var own = ChannelCrypto.newKeyPair();
                key = ChannelCrypto.deriveKey(own.getPrivate(), peer, this.appId);
                serverKey = ChannelCrypto.encodePublicKey(own.getPublic());
            } catch (IllegalArgumentException invalidKey) {
                LOG.warn("WebSocket refused: invalid client key for session: {}", RemoteAppSecurity.logName(this.appId));
                ctx.closeSession(CLOSE_SESSION_INVALID, "reload_required");
                return;
            }

            RemoteApplication app;
            synchronized (this) {
                // A connection a newer one replaced while this handshake was under way: its key and its socket stay
                // out — the newer connection's handshake agrees on its own
                if (!ctx.sessionId().equals(this.activeWsSessionId)) {
                    return;
                }
                this.channelKey = key;
                ctx.send("{\"protocol\":" + PROTOCOL + ",\"serverKey\":\"" + serverKey + "\"}");

                app = registry.get(appId);
                if (app != null) {
                    app.getDataSecurity().useKey(key);
                    app.setWsSession(this.wsSession);
                    app.resetForReconnect();
                }
            }
            if (app != null) {
                registry.arrived(appId);
            }
        }

        /** The session the message goes to: {@code existing}, or one made from the message. */
        private RemoteApplication getOrCreateApp(RemoteApplication existing, Map<String, Object> request) {
            RemoteApplication app = existing;
            if (app != null && app.isReleased()) {
                // let go of while this connection was coming (it moved to another instance meanwhile): made anew
                registry.remove(appId, app);
                app = null;
            }

            if (app == null) {
                request.put(RemoteDataSecurity.CHANNEL_KEY, this.channelKey);
                app = registry.getOrCreate(appId, request);
                app.getDataSecurity().useKey(this.channelKey);
                app.setWsSession(this.wsSession);
            }
            // An application that already exists got its connection in the handshake (#handshake). A message is not
            // what attaches it: one of a connection a reconnection replaced, still being handled, would put the dead
            // connection back in place of the live one, and the answers would go to it.
            app.extendLife();

            return app;
        }

        /** Carries the request out — or, when the session was made from it, answers it ({@code sendCreationResponse}). */
        private void processRequest(RemoteApplication app, Map<String, Object> request, boolean madeFromIt) {
            try {
                if (madeFromIt) {
                    app.sendCreationResponse(request);
                    return;
                }
                app.sendResponse(request);
            } catch (Exception processingError) {
                LOG.error("Error processing WebSocket message", processingError);
                app.alertUnexpectedError(LOG, processingError.getMessage(), processingError);
            }
        }
    }
}
