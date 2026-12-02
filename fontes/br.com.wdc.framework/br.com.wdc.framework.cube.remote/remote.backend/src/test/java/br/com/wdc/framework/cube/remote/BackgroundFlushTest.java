package br.com.wdc.framework.cube.remote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.Test;

import br.com.wdc.framework.cube.PresenterBase;
import io.javalin.websocket.WsContext;

/**
 * The background flush serves every dirty session from one thread: one that is busy (a slow navigation holds it, or its
 * socket is slow to take an answer) is left for the next tick, not waited for — nor spun on within this one.
 */
public class BackgroundFlushTest {

    /** A session that records its flushes; while busy, it declines them. */
    static final class FlushingApp implements RemoteApplication {

        final String id;
        final List<String> log;
        final AtomicBoolean dirtyQueued = new AtomicBoolean();
        boolean busy;
        Error failure;

        FlushingApp(String id, List<String> log) {
            this.id = id;
            this.log = log;
        }

        @Override
        public boolean flushDirtyViewsFromRegistry() {
            dirtyQueued.set(false);
            if (failure != null) {
                log.add(id + " failed");
                throw failure;
            }
            log.add(id + (busy ? " busy" : " flushed"));
            return !busy;
        }

        @Override
        public AtomicBoolean dirtyQueued() {
            return dirtyQueued;
        }

        @Override
        public RemoteApplicationSupport getSupport() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public WsContext getWsSession() {
            return null;
        }

        @Override
        public boolean isAuthenticated() {
            return false;
        }

        @Override
        public void release() {
            // NOOP
        }

        @Override
        public PresenterBase getRootPresenter() {
            return null;
        }
    }

    @Test
    public void aBusySession_waitsForTheNextTick_andTheOthersAreServed() {
        var registry = new RemoteApplicationRegistry<FlushingApp>((id, request) -> null);
        var log = new ArrayList<String>();
        var busy = new FlushingApp("busy", log);
        busy.busy = true;
        var other = new FlushingApp("other", log);

        registry.enqueueDirty(busy);
        registry.enqueueDirty(other);
        registry.executeBackgroundFlush();

        assertEquals("tried once, not spun on", List.of("busy busy", "other flushed"), log);
        assertTrue("queued again for the next tick", busy.dirtyQueued.get());

        log.clear();
        busy.busy = false;
        registry.executeBackgroundFlush();
        assertEquals(List.of("busy flushed"), log);
    }

    /**
     * A session whose flush throws — an {@code Error} included — is logged and the others are served: the flush runs on
     * a periodic task, which, once it throws, is never run again, and no session would get a push after it.
     */
    @Test
    public void aSessionWhoseFlushThrows_doesNotStopTheFlush() {
        var registry = new RemoteApplicationRegistry<FlushingApp>((id, request) -> null);
        var log = new ArrayList<String>();
        var failing = new FlushingApp("failing", log);
        failing.failure = new AssertionError("Missing WebSocket Session");
        var other = new FlushingApp("other", log);

        registry.enqueueDirty(failing);
        registry.enqueueDirty(other);
        registry.executeBackgroundFlush();

        assertEquals(List.of("failing failed", "other flushed"), log);
    }
}
