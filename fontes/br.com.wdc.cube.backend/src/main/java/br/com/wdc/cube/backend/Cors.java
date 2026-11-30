package br.com.wdc.cube.backend;

import java.util.List;
import java.util.Locale;

import br.com.wdc.cube.backend.BackendServer.CorsSettings;
import io.javalin.config.JavalinConfig;
import io.javalin.http.Context;
import io.javalin.http.HandlerType;

/**
 * The server's CORS: a page of an allowed origin gets the headers that let it read the responses; one of another origin
 * gets none — its browser then keeps the response from it — but the request is served, as the specification has it,
 * rather than refused. (Javalin's CORS plugin answers 400 to an origin it does not list.) A request from a page this
 * server served is not cross-origin and carries no {@code Origin} here ({@link SameOriginFilter}).
 *
 * <p>
 * The allowed origins ({@code server.cors.allowedHosts}): an origin as the browser sends it ({@code scheme://host[:port]},
 * {@code tauri://localhost}); a host without a scheme means {@code https}; {@code *.example.org} allows the subdomains of
 * {@code example.org} (on https), not the domain itself. With {@code allowAll}, any origin is reflected.
 * </p>
 */
public final class Cors {

    private static final String ALLOWED_METHODS = "GET, POST, PUT, PATCH, DELETE, OPTIONS";

    private final CorsSettings settings;

    public Cors(CorsSettings settings) {
        this.settings = settings;
    }

    public void configure(JavalinConfig config) {
        config.routes.before(this::addHeaders);
        // the preflight: answered here, for any path, before routing (which would answer 404 to an OPTIONS)
        config.routes.before(ctx -> {
            if (ctx.method() == HandlerType.OPTIONS && ctx.header("Access-Control-Request-Method") != null) {
                ctx.status(204);
                ctx.skipRemainingHandlers();
            }
        });
    }

    private void addHeaders(Context ctx) {
        var origin = ctx.header("Origin");
        if (origin == null || !(settings.allowAll() ? !"null".equals(origin) : allows(origin, settings.allowedHosts()))) {
            return;
        }
        ctx.header("Access-Control-Allow-Origin", origin);
        ctx.header("Vary", "Origin");
        if (settings.allowCredentials()) {
            ctx.header("Access-Control-Allow-Credentials", "true");
        }
        if (ctx.method() == HandlerType.OPTIONS) {
            ctx.header("Access-Control-Allow-Methods", ALLOWED_METHODS);
            var requested = ctx.header("Access-Control-Request-Headers");
            if (requested != null) {
                ctx.header("Access-Control-Allow-Headers", requested);
            }
            ctx.header("Access-Control-Max-Age", "600");
        }
    }

    /** Whether {@code origin} is one of the {@code allowed} (see the class for their forms). */
    static boolean allows(String origin, List<String> allowed) {
        if (origin == null || "null".equals(origin)) {
            return false;
        }
        var sent = origin.toLowerCase(Locale.ROOT);
        for (var entry : allowed) {
            var listed = entry.trim()
                    .toLowerCase(Locale.ROOT);
            if (listed.startsWith("*.")) {
                var domain = listed.substring(1); // ".example.org"
                var host = sent.startsWith("https://") ? sent.substring("https://".length()) : null;
                if (host != null && host.endsWith(domain) && host.length() > domain.length() && host.indexOf(':') < 0) {
                    return true;
                }
            } else if (sent.equals(listed.contains("://") ? listed : "https://" + listed)) {
                return true;
            }
        }
        return false;
    }
}
