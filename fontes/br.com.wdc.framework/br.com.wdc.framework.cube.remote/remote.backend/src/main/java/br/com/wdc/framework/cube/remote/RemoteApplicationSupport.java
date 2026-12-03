package br.com.wdc.framework.cube.remote;

import java.io.StringWriter;
import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.mutable.MutableBoolean;

import com.google.gson.stream.JsonWriter;

import br.com.wdc.framework.commons.gson.JsonExtensibleObjectOutput;
import br.com.wdc.framework.commons.log.Log;
import br.com.wdc.framework.commons.serialization.ExtensibleObjectOutput;
import br.com.wdc.framework.commons.serialization.JsonStreamWriter;
import br.com.wdc.framework.cube.ClientInputException;
import br.com.wdc.framework.cube.CubeApplication;
import br.com.wdc.framework.cube.CubeIntent;
import br.com.wdc.framework.cube.Scope;
import io.javalin.websocket.WsContext;

/**
 * Reusable implementation of the {@link RemoteApplication} contract.
 * <p>
 * Concrete application classes (e.g., StoreApplicationImpl) delegate
 * all remote infrastructure to an instance of this class.
 * <p>
 * This class manages: WebSocket session, dirty view tracking, flush logic,
 * dispatch/response phases, browser presenter, data security, and lifecycle.
 */
public class RemoteApplicationSupport {

    /**
     * Callback interface for host-specific operations that the support
     * class cannot implement generically.
     */
    public interface Host {
        CubeApplication getCubeApp();

        @SuppressWarnings("java:S1452")
        RemoteApplicationRegistry<?> getRegistry();

        RemoteAppSecurity getAppSecurity();

        void performGo(CubeIntent intent);

        boolean isAuthenticated();
    }

    private static final Log LOG = Log.getLogger(RemoteApplicationSupport.class);

    public static final Duration DEFAULT_TIME_SPAN = Duration.ofMinutes(3);
    private static final long ACTIVE_VIEWS_INTERVAL = 5 * 60 * 1000L; // 5 minutes

    // :: State

    private final String id;
    private final Host host;
    private final RemoteAppSecurity security;

    private Duration timeSpan = DEFAULT_TIME_SPAN;
    private long expireMoment;
    private RemoteDataSecurity dataSecurity;
    private transient volatile @SuppressWarnings("java:S2065") WsContext wsSession;
    private String clientIp;
    private final Object wsSessionLock = new Object();
    /** Let go of ({@link #release}, {@link #claimIfIdle}); guarded by {@link #wsSessionLock}. */
    private boolean released;
    /** {@link #release} ran: what the session holds is let go of once. */
    private final AtomicBoolean releaseDone = new AtomicBoolean();

    private RemoteBrowserPresenter browserPresenter;
    private RemoteApplication owner;
    private final Map<String, RemoteViewImpl> dirtyViewMap = new ConcurrentHashMap<>();
    private final Map<String, RemoteViewImpl> viewMap = new ConcurrentHashMap<>();
    /** The view of each scope drawn for the client. */
    private final Map<Scope, RemoteViewImpl> scopeViewMap = Collections.synchronizedMap(new IdentityHashMap<>());
    private final ConcurrentLinkedQueue<String> releasedViews = new ConcurrentLinkedQueue<>();
    /**
     * The largest request id taken. Two connections of the session can hand over the same request at once — the one a
     * reconnection replaced, still delivering it, and the new one, to which the client sent it again — so taking an id
     * is one atomic step: only one of them carries the request out.
     */
    private final AtomicLong lastRequestId = new AtomicLong(-1);
    private long lastActiveViewsSentAt;
    /**
     * The next write carries every live view ({@code activeViews}): set by a reconnection, since what was sent to the
     * dead connection — views released, among them — may never have arrived.
     */
    private volatile boolean activeViewsDue;
    private String lastSentFragment;
    private boolean historyDirty;
    private boolean navigationAttempted;
    private int instanceIdGen = 1;

    private final ReentrantLock lock = new ReentrantLock();

    /**
     * One message is written at a time: the answer to a request and the background flush both take the dirty views
     * and write them. A view born while a scope is being written goes in the message that refers to it, instead of
     * in the other writer's, which a client could read before the reference.
     */
    private final ReentrantLock writeLock = new ReentrantLock();
    private final AtomicBoolean dirtyQueued = new AtomicBoolean(false);
    private volatile long lastWakeupNanos;
    private volatile boolean processingSubmit;
    /** A request's events are being carried out: what the presenters compute from the navigation may be halfway. */
    private volatile boolean dispatching;

    private final RemoteClientStorage clientStorage = new RemoteClientStorage();

    // :: Constructor

    public RemoteApplicationSupport(String id, Host host, RemoteAppSecurity security) {
        this.id = id;
        this.host = host;
        this.security = security;
    }

    /**
     * Must be called after the host's CubeApplication constructor has completed
     * (i.e., after presenterMap is initialized).
     */
    public void postConstruct(RemoteApplication owner) {
        this.expireMoment = System.currentTimeMillis() + timeSpan.toMillis();
        this.dataSecurity = new RemoteDataSecurity();
        this.clientStorage.init(this.dataSecurity);
        this.owner = owner;
        this.browserPresenter = new RemoteBrowserPresenter(owner);
        this.putView(this.browserPresenter.getView());
        this.browserPresenter.update();
    }

    // :: Identity

    public String getId() {
        return this.id;
    }

    // :: Lifecycle

    public void setTimeSpan(Duration timeSpan) {
        this.timeSpan = timeSpan != null ? timeSpan : DEFAULT_TIME_SPAN;
    }

    public void extendLife() {
        this.expireMoment = System.currentTimeMillis() + timeSpan.toMillis();
    }

    public boolean isExpired(long now) {
        return this.expireMoment < now;
    }

    /**
     * Lets go of the session: no socket attaches to it from now on, and its browser presenter is released — once.
     *
     * @return {@code true} the first time; {@code false} when it was released already, and the caller has nothing to do
     */
    public boolean release() {
        synchronized (this.wsSessionLock) {
            this.released = true;
        }
        if (!this.releaseDone.compareAndSet(false, true)) {
            return false;
        }
        this.browserPresenter.release();
        return true;
    }

    /**
     * Marks the session let go of if no socket holds it — in one step with the attach of a socket
     * ({@link #setWsSession}), so a reconnection attaching it at that moment either keeps it or finds it gone, never
     * attaches to a session being torn down.
     *
     * @return whether it was idle, and is now let go of: the caller releases it
     */
    public boolean claimIfIdle() {
        synchronized (this.wsSessionLock) {
            if (this.wsSession != null || this.released) {
                return false;
            }
            this.released = true;
            return true;
        }
    }

    /** Whether the session was let go of: a message must not reach it. */
    public boolean isReleased() {
        synchronized (this.wsSessionLock) {
            return this.released;
        }
    }

    // :: Instance ID generation

    public int nextInstanceId() {
        return this.instanceIdGen++;
    }

    // :: WebSocket session

    public WsContext getWsSession() {
        return wsSession;
    }

    public void setWsSession(WsContext wsSession) {
        boolean attached;
        synchronized (this.wsSessionLock) {
            if (this.released && wsSession != null) {
                return; // let go of: a socket that comes now finds it gone, and the session is made anew
            }
            attached = wsSession != null && this.wsSession != wsSession;
            this.wsSession = wsSession;
            this.clientIp = wsSession != null ? resolveClientIp(wsSession) : "127.0.0.1";
        }
        // Views dirtied while there was no socket (the browser's, as the application is born) go out now
        if (attached && !this.dirtyViewMap.isEmpty()) {
            host.getRegistry().enqueueDirty(this.getOwnerAsRemoteApp());
        }
    }

    /**
     * Lets go of the connection {@code wsSessionId}, if it is still the one attached. A connection that closes after a
     * newer one took its place — the client reconnected before the old one's close came — leaves the newer one
     * attached.
     *
     * @return whether it was attached, and now none is
     */
    public boolean detachWsSession(String wsSessionId) {
        synchronized (this.wsSessionLock) {
            if (this.wsSession == null || !this.wsSession.sessionId().equals(wsSessionId)) {
                return false;
            }
            this.wsSession = null;
            this.clientIp = "127.0.0.1";
            return true;
        }
    }
    
    public String getClientIp() {
        return clientIp;
    }

    // :: Data security

    public RemoteDataSecurity getDataSecurity() {
        return dataSecurity;
    }

    // :: Client storage

    public RemoteClientStorage getClientStorage() {
        return clientStorage;
    }

    // :: Browser presenter

    public RemoteBrowserPresenter getBrowserPresenter() {
        return this.browserPresenter;
    }

    // :: View management

    public RemoteViewImpl getViewInstanceById(String vsid) {
        return this.viewMap.get(vsid);
    }

    public Map<String, RemoteViewImpl> getViewMap() {
        return viewMap;
    }

    /** The view that draws the scope for the client, made the first time a scope that holds it is written. */
    public RemoteViewImpl viewOf(Scope scope) {
        synchronized (this.scopeViewMap) {
            var view = this.scopeViewMap.get(scope);
            if (view == null) {
                view = RemoteViewImpl.forScope(this.getOwnerAsRemoteApp(), scope);
                this.scopeViewMap.put(scope, view);
            }
            return view;
        }
    }

    /** The view no longer draws its scope. */
    public void forgetView(RemoteViewImpl view) {
        this.scopeViewMap.remove(view.scope(), view);
    }

    public void putView(RemoteViewImpl view) {
        this.viewMap.put(view.instanceId(), view);
    }

    public void removeView(String instanceId) {
        this.dirtyViewMap.remove(instanceId);
        var removed = this.viewMap.remove(instanceId);
        if (removed != null) {
            this.releasedViews.add(instanceId);
        }
    }

    public void markDirty(RemoteViewImpl view) {
        this.dirtyViewMap.put(view.instanceId(), view);
        host.getRegistry().enqueueDirty(this.getOwnerAsRemoteApp());
        if (this.processingSubmit) {
            host.getRegistry().triggerImmediateFlush(this.getOwnerAsRemoteApp());
        }
    }

    public void updateAllViews() {
        this.viewMap.forEach((_ignored, v) -> this.markDirty(v));
    }

    /**
     * A connection attached again: every view is drawn again, and the first write carries every live view, so the client
     * lets go of the ones released while it was away — or whose release went to a connection that was already dead.
     */
    public void resetForReconnect() {
        this.lastSentFragment = null;
        this.historyDirty = true;
        this.releasedViews.clear();
        this.activeViewsDue = true;
        this.updateAllViews();
    }

    // :: History

    public void updateHistory() {
        this.historyDirty = true;
    }

    public void doUpdateHistory() {
        if (this.historyDirty) {
            var cubeApp = host.getCubeApp();
            var lastPlace = cubeApp.getLastPlace();
            var intent = new CubeIntent();
            intent.setPlace(lastPlace != null ? lastPlace : cubeApp.getRootPlace());
            cubeApp.publishParameters(intent);

            intent.setParameter("sign", security.signAddress(intent.toString()));

            cubeApp.setFragment(intent.toString());
            this.historyDirty = false;
            this.navigationAttempted = true;
        }
    }

    // :: Navigation

    public void safeGo(String path) {
        var intent = CubeIntent.parse(path);
        var actualSignature = intent.removeParameter("sign");
        if (!security.verifyAddress(intent.toString(),
                actualSignature == null ? null : String.valueOf(actualSignature))) {
            this.updateHistory();
            var cubeApp = host.getCubeApp();
            intent = cubeApp.newIntent();
            if (intent.getPlace() == null) {
                intent.setPlace(cubeApp.getRootPlace());
            }
        }

        var target = intent;
        this.exclusively(() -> host.performGo(target));
    }

    /**
     * Runs {@code task} as an action of the session, after the one in progress ({@link #exclusively}). What it changes
     * goes to the client at the next flush (the views it dirties are queued).
     */
    public void runAsAction(Runnable task) {
        this.exclusively(task);
    }

    /**
     * Runs {@code body} one at a time with the application's actions ({@link CubeApplication#runExclusively}, which a
     * request's events take through their guard), and under this host's lock, which the writes of the computed state
     * respect. The application's monitor is taken first, in the order an action that alerts an error takes both.
     */
    private void exclusively(Runnable body) {
        host.getCubeApp()
                .runExclusively(() -> {
                    this.lock.lock();
                    try {
                        body.run();
                    } finally {
                        this.lock.unlock();
                    }
                });
    }

    // :: Error handling

    /**
     * The host's alert for an unexpected error (alert {@code -1}, with the cause's message): the client words it in its
     * user's language.
     */
    public void alertUnexpectedError(Log logger, String message, Throwable e) {
        this.lock.lock();
        try {
            this.browserPresenter.alertUnexpectedError(logger, message, e);
        } finally {
            this.lock.unlock();
        }
    }

    // :: Request processing

    public void sendResponse(Map<String, Object> request) throws Exception {
        var isPing = Boolean.TRUE.equals(request.get("ping")); // a boolean, as the protocol has it
        if (isPing) {
            this.extendLife();
            this.sendPingResponseIfNeeded();
            return;
        }

        var incomingRequestId = requestIdOf(request.get("requestId"));
        if (incomingRequestId == null) {
            LOG.debug("Discarding request: no valid requestId");
            return;
        }

        long last;
        do {
            last = this.lastRequestId.get();
            if (incomingRequestId <= last) {
                LOG.debug("Discarding request: incoming={} <= last={}", incomingRequestId, last);
                return;
            }
        } while (!this.lastRequestId.compareAndSet(last, incomingRequestId));

        try {
            this.processingSubmit = true;
            // The action starts once no write is under way, and from then on a write (the immediate flush, showing the
            // action's progress) leaves the computed state alone: the navigation may be halfway
            this.lock.lock();
            try {
                this.dispatching = true;
            } finally {
                this.lock.unlock();
            }
            try {
                this.runDispatchPhase(request);
            } finally {
                this.dispatching = false;
            }
            this.drainAndSend(incomingRequestId);
        } catch (Exception e) {
            var exn = new java.io.IOException("Sending response");
            exn.addSuppressed(e);
            throw exn;
        } finally {
            this.processingSubmit = false;
        }
    }

    /**
     * Answers the message the session was made from. The session was made from its address (the bootstrap's path), so
     * its events are not carried out — they were aimed at views of a session that no longer exists — but it is
     * answered, with its id, as a request carried out: the client does not wait for it, nor send it again.
     */
    public void sendCreationResponse(Map<String, Object> request) {
        var requestId = requestIdOf(request.get("requestId"));
        if (requestId != null) {
            this.lastRequestId.accumulateAndGet(requestId, Math::max);
        }
        this.drainAndSend(requestId);
    }

    /** The largest integer every client represents exactly — a JavaScript number's, and the JSON reader's double. */
    static final long MAX_REQUEST_ID = (1L << 53) - 1;

    /**
     * The request's id: a whole number from 0 to {@link #MAX_REQUEST_ID}; anything else is no id, and the request is
     * discarded. Rounding it instead would take {@code 1e20} for the largest id there is, after which every request of
     * the session would be discarded as a repeat.
     */
    static Long requestIdOf(Object value) {
        if (!(value instanceof Number number)) {
            return null;
        }
        double d = number.doubleValue();
        if (d < 0 || d > MAX_REQUEST_ID || d != Math.rint(d)) {
            return null;
        }
        return number.longValue();
    }

    // :: Flush (called by registry)

    /**
     * Sends what changed outside a request. Runs on the registry's flush thread, which serves every session: a session
     * busy now — a navigation holds it, or a request is writing to its socket — is not waited for.
     *
     * @return {@code false} when the session was busy and nothing was flushed
     */
    public boolean flushDirtyViewsFromRegistry() {
        this.dirtyQueued.set(false);

        if (this.dirtyViewMap.isEmpty() || this.wsSession == null) {
            return true;
        }

        if (!this.lock.tryLock()) {
            return false;
        }
        try {
            if (!this.writeLock.tryLock()) {
                return false;
            }
            try {
                this.drainAndSend(null);
            } finally {
                this.writeLock.unlock();
            }
        } catch (Exception e) {
            LOG.error("Error during background flush", e);
        } finally {
            this.lock.unlock();
        }
        // Re-enqueue if views became dirty during flush
        if (!this.dirtyViewMap.isEmpty()) {
            host.getRegistry().enqueueDirty(this.getOwnerAsRemoteApp());
        }
        return true;
    }

    // :: Registry coordination

    public AtomicBoolean dirtyQueued() {
        return this.dirtyQueued;
    }

    public long getLastWakeupNanos() {
        return this.lastWakeupNanos;
    }

    public void setLastWakeupNanos(long nanos) {
        this.lastWakeupNanos = nanos;
    }

    public boolean isProcessingSubmit() {
        return this.processingSubmit;
    }

    // :: Private methods

    private RemoteApplication getOwnerAsRemoteApp() {
        // The host's CubeApp implements RemoteApplication
        return (RemoteApplication) host.getCubeApp();
    }

    private void sendPingResponseIfNeeded() {
        var hasReleasedViews = !this.releasedViews.isEmpty();
        var now = System.currentTimeMillis();
        var shouldSendActiveViews = (now - this.lastActiveViewsSentAt) >= ACTIVE_VIEWS_INTERVAL;

        if (!hasReleasedViews && !shouldSendActiveViews) {
            return;
        }

        var json = new JsonStreamWriter();
        json.beginObject();
        {
            if (hasReleasedViews) {
                json.name("releasedViews");
                json.beginArray();
                String released;
                while ((released = this.releasedViews.poll()) != null) {
                    json.value(released);
                }
                json.endArray();
            }

            if (shouldSendActiveViews) {
                this.lastActiveViewsSentAt = now;
                json.name("activeViews");
                json.beginArray();
                for (var vsid : this.viewMap.keySet()) {
                    json.value(vsid);
                }
                json.endArray();
            }
        }
        json.endObject();

        this.writeLock.lock();
        try {
            this.sendTextToClient(json.result());
        } finally {
            this.writeLock.unlock();
        }
    }

    /**
     * Takes the dirty views and writes them, with the request's id when it answers one; one writer at a time. With no
     * connection attached nothing is taken: the dirty views and the storage's changes wait for the next one.
     */
    private void drainAndSend(Long requestId) {
        this.writeLock.lock();
        try {
            if (this.wsSession == null) {
                return;
            }
            this.commitComputedState();
            var dirtyViews = this.drainDirtyViews();
            if (requestId == null && dirtyViews.isEmpty() && !this.historyDirty) {
                return; // outside a request, only what changed goes: views, or the address
            }
            this.writeAndSendResponse(requestId, dirtyViews);
        } finally {
            this.writeLock.unlock();
        }
    }

    /**
     * The presenters' computed state (the browser's content: the root presenter's scope), before the dirty views are
     * taken, so that what it changes goes in the same write. Not while a request's events are being carried out: a
     * navigation halfway has no root presenter yet, and the browser would let go of every view; the request's own
     * write, once they are done, computes it.
     */
    private void commitComputedState() {
        this.lock.lock();
        try {
            if (this.dispatching) {
                return;
            }
            var cubeApp = host.getCubeApp();
            if (cubeApp != null) {
                cubeApp.commitComputedState();
            }
            this.browserPresenter.commitComputedState();
        } finally {
            this.lock.unlock();
        }
    }

    private List<RemoteViewImpl> drainDirtyViews() {
        var snapshot = new java.util.ArrayList<RemoteViewImpl>(this.dirtyViewMap.size());
        var it = this.dirtyViewMap.values().iterator();
        while (it.hasNext()) {
            snapshot.add(it.next());
            it.remove();
        }
        return snapshot;
    }

    /**
     * Writes to the attached connection. With none — it closed between the check and the write — nothing goes out:
     * the next connection's handshake draws every view again ({@link #resetForReconnect}).
     */
    private void sendTextToClient(String text) {
        var socket = this.wsSession;
        if (socket == null) {
            LOG.debug("No connection to write to for session {}", RemoteAppSecurity.logName(this.id));
            return;
        }
        socket.send(text);
    }

    // :: Dispatch Phase

    private void runDispatchPhase(Map<String, Object> request) throws Exception {
        this.syncScopes(request);

        @SuppressWarnings("unchecked")
        var eventList = (List<String>) request.get("event");
        if (eventList == null || eventList.isEmpty()) {
            return;
        }

        var viewNotFound = new MutableBoolean(false);
        for (var eventEntry : this.computeEventMap(eventList).entrySet()) {
            submitEvent(request, viewNotFound, eventEntry, eventEntry.getKey());
        }

        if (viewNotFound.isTrue()) {
            this.updateAllViews();
        }
    }

    private void submitEvent(Map<String, Object> request, MutableBoolean viewNotFound,
            Entry<String, Integer> eventEntry, String rawEvent) throws Exception {
        // <view-id>:<instance-id>:<event-code>; an item out of that shape is the client's mistake: it is skipped
        var pos = rawEvent.lastIndexOf(':');
        if (pos != -1) {
            var viewId = rawEvent.substring(0, pos);
            var view = this.viewMap.get(viewId);
            Integer eventCode = eventCodeOf(rawEvent.substring(pos + 1));
            var rawForm = request.get(viewId);
            if (eventCode == null || rawForm != null && !(rawForm instanceof Map)) {
                LOG.debug("Skipping a malformed event: {}", rawEvent);
                return;
            }
            if (view != null) {
                try {
                    var eventQtde = eventEntry.getValue();

                    @SuppressWarnings("unchecked")
                    var formData = rawForm == null ? Collections.<String, Object>emptyMap() : (Map<String, Object>) rawForm;

                    view.submit(eventCode, eventQtde, formData);
                } catch (ClientInputException e) {
                    // the client sent what the view cannot take: discarded, the view drawn again as it is
                    LOG.warn("Discarded an event of session {}: {}", RemoteAppSecurity.logName(this.getId()),
                            e.getMessage());
                    view.update();
                } catch (@SuppressWarnings("java:S1181") Throwable e) {
                    // through the application, which may show it its own way
                    this.owner.alertUnexpectedError(LOG, "submitting event", e);
                    view.update();
                }
            } else {
                viewNotFound.setTrue();
            }
        }
    }

    private static Integer eventCodeOf(String text) {
        try {
            return Integer.valueOf(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Hands each view its form data. A view that cannot take what the client sent is skipped, as a malformed event is;
     * one whose presenter fails is shown as a failing event is. Either way the others are synced and the request goes
     * on: its events run and it is answered.
     */
    private void syncScopes(Map<String, Object> request) {
        this.exclusively(() -> {
            for (final Map.Entry<String, Object> entry : request.entrySet()) {
                var view = this.viewMap.get(entry.getKey());
                // a view's formData is an object; anything else is skipped
                if (view != null && entry.getValue() instanceof Map) {
                    @SuppressWarnings("unchecked")
                    var formData = (Map<String, Object>) entry.getValue();
                    try {
                        view.syncClientToServer(formData);
                    } catch (ClientInputException e) {
                        LOG.warn("Discarded the form data of a view of session {}: {}",
                                RemoteAppSecurity.logName(this.getId()), e.getMessage());
                        view.update();
                    } catch (@SuppressWarnings("java:S1181") Throwable e) {
                        this.owner.alertUnexpectedError(LOG, "syncing a view", e);
                        view.update();
                    }
                }
            }
        });
    }

    private Map<String, Integer> computeEventMap(List<String> eventList) {
        var eventMap = HashMap.<String, Integer>newHashMap(eventList.size());
        eventList.forEach(eventId -> {
            final Integer qtde = eventMap.get(eventId);
            if (qtde == null) {
                eventMap.put(eventId, 1);
            } else {
                eventMap.put(eventId, qtde + 1);
            }
        });
        return eventMap;
    }

    // :: Response Phase

    private void writeAndSendResponse(Long requestId, List<RemoteViewImpl> dirtyViews) {
        this.doUpdateHistory();

        var strWriter = new StringWriter();
        var json = new JsonExtensibleObjectOutput(new JsonWriter(strWriter));
        try {
            this.writeResponseJson(json, requestId, dirtyViews);
        } finally {
            json.flush();
        }

        var jsonResponse = strWriter.toString();
        if (jsonResponse.length() > 2) {
            this.sendTextToClient(jsonResponse);
        }
    }

    private void writeResponseJson(ExtensibleObjectOutput json, Long requestId, List<RemoteViewImpl> dirtyViews) {
        json.beginObject();
        {
            if (requestId != null) {
                json.name("requestId").value(requestId);
            }

            // Client storage deltas
            var storageDelta = this.clientStorage.drainDeltas();
            if (storageDelta != null) {
                json.name("storage");
                json.beginObject();
                for (var scopeEntry : storageDelta.entrySet()) {
                    json.name(scopeEntry.getKey());
                    json.beginObject();
                    for (var kv : scopeEntry.getValue().entrySet()) {
                        json.name(kv.getKey());
                        if (kv.getValue() == null) {
                            json.nullValue();
                        } else {
                            json.value(kv.getValue());
                        }
                    }
                    json.endObject();
                }
                json.endObject();
            }

            var currentFragment = host.getCubeApp().getFragment();
            if (currentFragment != null && (this.navigationAttempted || !currentFragment.equals(this.lastSentFragment))) {
                this.lastSentFragment = currentFragment;
                this.navigationAttempted = false;
                json.name("uri").value(currentFragment);
            }

            if (!dirtyViews.isEmpty()) {
                json.name("scopes");
                json.beginArray();

                var queue = new java.util.ArrayDeque<RemoteViewImpl>(dirtyViews);
                var written = new java.util.HashSet<String>();
                while (!queue.isEmpty()) {
                    var view = queue.poll();
                    if (view.isReleased() || !written.add(view.instanceId())) {
                        continue;
                    }
                    view.writeScope(json);

                    // Views born while writing (a segment or a row drawn for the first time) go in this same
                    // response: the scope just written already refers to them. A view already written here and
                    // marked dirty again meanwhile stays queued for the next message, on purpose: an action may be
                    // running beside a background flush, and what it changed after the view was written must still
                    // reach the client
                    if (queue.isEmpty()) {
                        for (var born : this.dirtyViewMap.values()) {
                            if (!written.contains(born.instanceId())) {
                                this.dirtyViewMap.remove(born.instanceId());
                                queue.add(born);
                            }
                        }
                    }
                }

                json.endArray();
            }

            if (this.activeViewsDue) {
                this.activeViewsDue = false;
                this.lastActiveViewsSentAt = System.currentTimeMillis();
                json.name("activeViews");
                json.beginArray();
                for (var vsid : this.viewMap.keySet()) {
                    json.value(vsid);
                }
                json.endArray();
            }
        }
        json.endObject();
    }
    
    private static String resolveClientIp(WsContext ctx) {
        var fwd = ctx.header("X-Forwarded-For");
        if (StringUtils.isNotBlank(fwd)) {
            // X-Forwarded-For may come as "client, proxy1, proxy2" — the first one is kept.
            int comma = fwd.indexOf(',');
            return comma > 0 ? fwd.substring(0, comma).trim() : fwd.trim();
        }
        try {
            // Jetty 12 (websocket-jetty-api 12.x): getRemoteSocketAddress(), not getRemoteAddress().
            if (ctx.session.getRemoteSocketAddress() instanceof java.net.InetSocketAddress isa
                    && isa.getAddress() != null) {
                return isa.getAddress().getHostAddress();
            }
        } catch (Exception e) {
            LOG.debug("Could not resolve the WebSocket remote IP", e);
        }
        return null;
    }
}
