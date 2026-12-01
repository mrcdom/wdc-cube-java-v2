package br.com.wdc.store.view.vaadin;

import java.time.Duration;
import java.time.InstantSource;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.ServletException;

import com.vaadin.flow.server.VaadinServlet;
import com.vaadin.flow.server.VaadinSession;

import br.com.wdc.framework.commons.log.Log;

/**
 * The Vaadin servlet of the store: each browser session gets the cache of its applications ({@link AppCache}), whose
 * applications are released when the session ends.
 */
public class StoreVaadinServlet extends VaadinServlet {

    private static final long serialVersionUID = -2803471128093416507L;
    private static final Log LOG = Log.getLogger(StoreVaadinServlet.class);

    /** How long an application whose page went away waits for a reload of that page to take it back. */
    static final Duration RESTORE_GRACE = Duration.ofSeconds(30);

    private final transient ScheduledExecutorService executor;

    /** @param executor runs the sweeps of the applications no page took back */
    public StoreVaadinServlet(ScheduledExecutorService executor) {
        this.executor = executor;
    }

    @Override
    protected void servletInitialized() throws ServletException {
        super.servletInitialized();
        var service = this.getService();
        service.addSessionInitListener(event -> {
            var session = event.getSession();
            session.setAttribute(StoreVaadinApplication.CACHE_ATTRIBUTE, this.newCache(session));
        });
        service.addSessionDestroyListener(event -> {
            var cache = StoreVaadinApplication.cacheOf(event.getSession());
            if (cache != null) {
                cache.releaseAll();
            }
        });
    }

    private AppCache<StoreVaadinApplication> newCache(VaadinSession session) {
        return new AppCache<>(RESTORE_GRACE, InstantSource.system(),
                sweep -> this.executor.schedule(() -> sweepIn(session, sweep), RESTORE_GRACE.toMillis() + 1,
                        TimeUnit.MILLISECONDS));
    }

    /** Runs the sweep under the session's lock: releasing an application touches its views. */
    private static void sweepIn(VaadinSession session, Runnable sweep) {
        try {
            session.access(sweep::run);
        } catch (Exception caught) {
            LOG.debug("Session gone before its sweep: {}", caught.getMessage());
        }
    }
}
