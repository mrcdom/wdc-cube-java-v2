package br.com.wdc.store.view.vaadin;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import br.com.wdc.framework.commons.log.Log;
import br.com.wdc.store.view.vaadin.util.IntentSigner;

/**
 * The applications of one browser session, each under the signature of the location its tab shows: a reloaded page
 * (F5) finds its application again by the signature in its address and goes on with the same presenters (signed-in
 * user, cart).
 * <p>
 * An application is restored only when the whole signed location verifies with its own key, and only while no page
 * holds it: a duplicated tab, or a link opened while the original tab is open, starts an application of its own. An
 * application whose page went away is kept for {@link #grace} and released after it, unless a page took it back; the
 * ones left when the session ends are released with it ({@link #releaseAll}).
 */
public final class AppCache<A extends AppCache.Cached> {

    private static final Log LOG = Log.getLogger(AppCache.class);

    /** What the cache needs from an application. */
    public interface Cached {

        /** Whether {@code signedLocation} was signed by this application. */
        boolean verify(String signedLocation);

        /** Lets go of the application: its presenters and views. */
        void release();
    }

    private static final class Entry<A> {
        final A app;
        String signature;
        /** When its page went away; {@code null} while a page holds it. */
        Instant detachedAt;

        Entry(A app) {
            this.app = app;
        }
    }

    private final Duration grace;
    private final InstantSource clock;
    private final Consumer<Runnable> afterGrace;

    private final Map<String, Entry<A>> bySignature = new HashMap<>();
    private final Map<A, Entry<A>> byApp = new IdentityHashMap<>();

    /**
     * @param grace      how long an application whose page went away waits for a page to take it back
     * @param clock      the time
     * @param afterGrace runs a task once {@code grace} has passed (it sweeps what expired meanwhile)
     */
    public AppCache(Duration grace, InstantSource clock, Consumer<Runnable> afterGrace) {
        this.grace = grace;
        this.clock = clock;
        this.afterGrace = afterGrace;
    }

    /**
     * Keeps {@code app} under {@code signature}: the one its tab's address now shows. A new entry is held by the page
     * that navigated; an entry already kept keeps its state, so a navigation after its page went away does not hold it.
     */
    public void put(String signature, A app) {
        this.releaseExpired();
        synchronized (this) {
            var entry = this.byApp.computeIfAbsent(app, Entry::new);
            if (entry.signature != null) {
                this.bySignature.remove(entry.signature, entry);
            }
            entry.signature = signature;
            var replaced = this.bySignature.put(signature, entry);
            if (replaced != null && replaced != entry) {
                // two applications cannot show the same signature: each one signs with its own key
                this.byApp.remove(replaced.app);
            }
        }
    }

    /**
     * The application that signed {@code signedLocation}, now held by the page asking; {@code null} when there is none,
     * when the location does not verify with its key, or when another page still holds it.
     */
    public A restore(String signedLocation) {
        this.releaseExpired();
        var signature = IntentSigner.extractSignature(signedLocation);
        if (signature == null) {
            return null;
        }
        synchronized (this) {
            var entry = this.bySignature.get(signature);
            if (entry == null) {
                return null;
            }
            if (!entry.app.verify(signedLocation)) {
                LOG.warn("Refused to restore an application: the location does not verify");
                return null;
            }
            if (entry.detachedAt == null) {
                LOG.info("Refused to restore an application another page holds");
                return null;
            }
            entry.detachedAt = null;
            return entry.app;
        }
    }

    /**
     * The page that held {@code app} went away: it waits {@link #grace} for a page to take it back.
     *
     * @return whether the cache keeps it; when not, the caller releases it
     */
    public boolean detached(A app) {
        synchronized (this) {
            var entry = this.byApp.get(app);
            if (entry == null) {
                return false;
            }
            entry.detachedAt = this.clock.instant();
        }
        this.afterGrace.accept(this::releaseExpired);
        return true;
    }

    /** Forgets {@code app}, released by someone else. */
    public synchronized void remove(A app) {
        var entry = this.byApp.remove(app);
        if (entry != null && entry.signature != null) {
            this.bySignature.remove(entry.signature, entry);
        }
    }

    /** Whether the cache holds {@code app}. */
    public synchronized boolean contains(A app) {
        return this.byApp.containsKey(app);
    }

    /** Releases the applications no page took back within {@link #grace}. */
    public void releaseExpired() {
        var expired = new ArrayList<A>();
        synchronized (this) {
            var limit = this.clock.instant().minus(this.grace);
            for (var entry : new ArrayList<>(this.byApp.values())) {
                if (entry.detachedAt != null && !entry.detachedAt.isAfter(limit)) {
                    expired.add(entry.app);
                    this.remove(entry.app);
                }
            }
        }
        release(expired);
    }

    /** The session ended: releases every application it kept. */
    public void releaseAll() {
        List<A> all;
        synchronized (this) {
            all = new ArrayList<>(this.byApp.keySet());
            this.byApp.clear();
            this.bySignature.clear();
        }
        release(all);
    }

    private static void release(List<? extends Cached> apps) {
        for (var app : apps) {
            try {
                app.release();
            } catch (Exception caught) {
                LOG.error("Releasing a cached application", caught);
            }
        }
    }
}
