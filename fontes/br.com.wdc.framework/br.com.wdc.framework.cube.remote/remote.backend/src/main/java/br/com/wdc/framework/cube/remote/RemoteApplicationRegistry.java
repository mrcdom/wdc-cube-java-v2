package br.com.wdc.framework.cube.remote;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Consumer;

import br.com.wdc.framework.commons.concurrent.ScheduledExecutor;
import br.com.wdc.framework.commons.function.Registration;
import br.com.wdc.framework.commons.log.Log;
import br.com.wdc.framework.commons.util.Defer;

/**
 * Generic lifecycle and lookup registry for {@link RemoteApplication} sessions.
 * <p>
 * Each application type has its own registry instance — no shared global state. Manages periodic flush (50ms tick) and
 * session expiry (30s check).
 *
 * @param <T> the concrete RemoteApplication subclass
 */
public final class RemoteApplicationRegistry<T extends RemoteApplication> {

    private static final Log LOG = Log.getLogger(RemoteApplicationRegistry.class);

    private static final Duration FLUSH_INTERVAL = Duration.ofMillis(50);
    private static final Duration EXPIRY_CHECK_INTERVAL = Duration.ofSeconds(30);
    private static final long WAKEUP_MIN_GAP_NANOS = Duration.ofMillis(10).toNanos();
    private static final long WAKEUP_FAST_GAP_NANOS = Duration.ofMillis(16).toNanos();

    private final ConcurrentHashMap<String, T> instanceMap = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<T> dirtyAppQueue = new ConcurrentLinkedQueue<>();

    private final AtomicBoolean initialized = new AtomicBoolean(false);
    private final AtomicReference<Registration> flushRegistration = new AtomicReference<>(Registration.noop());
    private final AtomicReference<Registration> expiryRegistration = new AtomicReference<>(Registration.noop());

    private final BiFunction<String, Map<String, Object>, T> factory;

    private final CopyOnWriteArrayList<MessageListener> messageListeners = new CopyOnWriteArrayList<>();

    private final CopyOnWriteArrayList<Consumer<String>> createdListeners = new CopyOnWriteArrayList<>();

    /** The id of the session this thread is making, while the factory runs. */
    private final ThreadLocal<String> creating = new ThreadLocal<>();

    /** Told after each client message the host handled: how long it took, and whether it failed. */
    @FunctionalInterface
    public interface MessageListener {

        void onMessage(long nanos, boolean failed);
    }

    /**
     * Maximum number of concurrent application sessions. {@code -1} (default) means unlimited.
     */
    private int maxInstances = -1;

    /**
     * TTL for authenticated sessions after WebSocket disconnect. {@code Duration.ZERO} means immediate release (no
     * cache). Default: {@link RemoteApplicationSupport#DEFAULT_TIME_SPAN}.
     */
    private Duration sessionTimeSpan = RemoteApplicationSupport.DEFAULT_TIME_SPAN;

    /**
     * @param factory creates a new application instance given (appId, initialRequest)
     */
    public RemoteApplicationRegistry(BiFunction<String, Map<String, Object>, T> factory) {
        this.factory = factory;
    }

    /**
     * Sets the maximum number of concurrent sessions. {@code -1} disables the limit (default).
     */
    public void setMaxInstances(int maxInstances) {
        this.maxInstances = maxInstances;
    }

    /**
     * Asks to be told after each client message the host handles (the transport calls {@link #messageHandled}): what
     * an application measures, without the framework taking a metrics library.
     */
    public Registration onMessage(MessageListener listener) {
        messageListeners.add(listener);
        return () -> messageListeners.remove(listener);
    }

    /**
     * Asks to be told of each session whose client arrives here, with its id: made here, or attached again by a
     * reconnection ({@link #arrived}). With several instances of the host, it means the client is here now: another
     * instance holding a copy of that session can let go of it ({@link #releaseIdle}).
     */
    public Registration onCreated(Consumer<String> listener) {
        createdListeners.add(listener);
        return () -> createdListeners.remove(listener);
    }

    /**
     * Releases the session {@code appId} if it is here and no socket holds it: its client went on elsewhere. One with a
     * socket is kept — its client is still here.
     *
     * @return {@code true} if it was released
     */
    public boolean releaseIdle(String appId) {
        var app = get(appId);
        if (app == null || !app.claimIfIdle()) {
            return false;
        }
        app.release();
        return true;
    }

    /** Called by the transport after handling a client message of a session. */
    public void messageHandled(long nanos, boolean failed) {
        for (var listener : messageListeners) {
            try {
                listener.onMessage(nanos, failed);
            } catch (RuntimeException e) {
                LOG.warn("A message listener failed", e);
            }
        }
    }

    /** The sessions alive now. */
    public int size() {
        return instanceMap.size();
    }

    public boolean isFull() {
        return maxInstances > 0 && instanceMap.size() >= maxInstances;
    }

    /**
     * Sets the TTL for authenticated sessions after WebSocket disconnect. Use {@code Duration.ZERO} to disable caching
     * (immediate release).
     */
    public void setSessionTimeSpan(Duration sessionTimeSpan) {
        this.sessionTimeSpan = sessionTimeSpan != null ? sessionTimeSpan : RemoteApplicationSupport.DEFAULT_TIME_SPAN;
    }

    public Duration getSessionTimeSpan() {
        return sessionTimeSpan;
    }

    /** Returns true when sessions are released immediately on disconnect (TTL = 0). */
    public boolean isImmediateRelease() {
        return sessionTimeSpan.isZero();
    }

    public void init(Defer cleanUp) {
        if (!initialized.compareAndSet(false, true)) {
            return;
        }

        var scheduler = ScheduledExecutor.BEAN.get();
        if (scheduler == null) {
            initialized.set(false);
            LOG.warn("ScheduledExecutor not available - registry background tasks were not started");
            return;
        }

        expiryRegistration.set(scheduler.scheduleAtFixedRate(
                this::removeExpireds,
                EXPIRY_CHECK_INTERVAL,
                EXPIRY_CHECK_INTERVAL));
        cleanUp.push(() -> {
            expiryRegistration.get().remove();
            expiryRegistration.set(Registration.noop());
        });

        flushRegistration.set(scheduler.scheduleAtFixedRate(
                this::executeBackgroundFlush,
                FLUSH_INTERVAL,
                FLUSH_INTERVAL));
        cleanUp.push(() -> {
            flushRegistration.get().remove();
            flushRegistration.set(Registration.noop());
        });

        cleanUp.push(() -> {
            initialized.set(false);
            LOG.info("RemoteApplicationRegistry stopped");
        });
        LOG.info("RemoteApplicationRegistry initialized");
    }

    public T get(String appId) {
        if (appId == null || appId.isBlank()) {
            return null;
        }
        return instanceMap.get(appId);
    }

    public T getOrCreate(String appId, Map<String, Object> request) {
        T existing = instanceMap.get(appId);
        if (existing != null) {
            return existing;
        }
        if (isFull()) {
            throw new CapacityExceededException(maxInstances);
        }
        var created = new boolean[1];
        var app = instanceMap.computeIfAbsent(appId, id -> {
            created[0] = true;
            var outer = creating.get();
            creating.set(id);
            try {
                return factory.apply(id, request);
            } finally {
                creating.set(outer);
            }
        });
        if (created[0]) {
            arrived(appId);
        }
        return app;
    }

    /**
     * Tells the listeners ({@link #onCreated}) that the session's client is here now: when it is made, and when a
     * socket attaches to it again — a client that went on elsewhere and came back makes the copy left there idle.
     */
    public void arrived(String appId) {
        for (var listener : createdListeners) {
            try {
                listener.accept(appId);
            } catch (RuntimeException e) {
                LOG.warn("A session listener failed", e);
            }
        }
    }

    /**
     * Takes the session out of the registry. A session being made (its factory releasing it after a failure) is not in
     * the registry yet: there is nothing to take out, and touching the map while it is being filled would hide the
     * failure behind the map's own.
     */
    public T remove(String appId) {
        if (appId != null && appId.equals(creating.get())) {
            return null;
        }
        return instanceMap.remove(appId);
    }

    public void enqueueDirty(RemoteApplication app) {
        if (app == null) {
            return;
        }
        if (app.dirtyQueued().compareAndSet(false, true)) {
            @SuppressWarnings("unchecked")
            T typed = (T) app;
            dirtyAppQueue.offer(typed);
        }
    }

    public void triggerImmediateFlush(RemoteApplication app) {
        if (app == null) {
            return;
        }

        long now = System.nanoTime();
        long last = app.getLastWakeupNanos();
        long gap = app.isProcessingSubmit() ? WAKEUP_FAST_GAP_NANOS : WAKEUP_MIN_GAP_NANOS;
        if (now - last < gap) {
            return;
        }
        app.setLastWakeupNanos(now);

        var scheduler = ScheduledExecutor.BEAN.get();
        if (scheduler == null) {
            return;
        }

        scheduler.execute(() -> {
            try {
                if (!app.flushDirtyViewsFromRegistry()) {
                    enqueueDirty(app); // busy now: the background flush takes it
                }
            } catch (Exception e) {
                LOG.error("Immediate flush error for app {}", RemoteAppSecurity.logName(app.getId()), e);
            }
        });
    }

    private void removeExpireds() {
        var now = System.currentTimeMillis();

        var appIterator = instanceMap.values().iterator();
        while (appIterator.hasNext()) {
            var app = appIterator.next();
            if (app.isExpired(now)) {
                if (app.getWsSession() == null) {
                    app.release();
                } else {
                    app.extendLife();
                }
            }
        }
    }

    /**
     * Flushes each dirty session, from this one thread. A session busy now (a slow action holds it, or its socket is slow
     * to take an answer) is not waited for: it goes back to the queue for the next tick, after the others are served.
     */
    void executeBackgroundFlush() {
        List<T> busy = null;
        T app;
        while ((app = dirtyAppQueue.poll()) != null) {
            try {
                if (!app.flushDirtyViewsFromRegistry()) {
                    if (busy == null) {
                        busy = new ArrayList<>();
                    }
                    busy.add(app);
                }
            } catch (Exception e) {
                LOG.error("Background flush error for app {}", RemoteAppSecurity.logName(app.getId()), e);
            }
        }
        if (busy != null) {
            busy.forEach(this::enqueueDirty);
        }
    }
}
