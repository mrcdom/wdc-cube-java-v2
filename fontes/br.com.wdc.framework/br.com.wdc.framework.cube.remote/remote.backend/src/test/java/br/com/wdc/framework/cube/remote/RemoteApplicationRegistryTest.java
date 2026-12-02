package br.com.wdc.framework.cube.remote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.Test;

import br.com.wdc.framework.cube.PresenterBase;
import io.javalin.websocket.WsContext;

/**
 * What the registry tells about its sessions, for several instances of a host: each session made here, and the release
 * of one whose client went on elsewhere.
 */
public class RemoteApplicationRegistryTest {

    /** A session with only an id and whether it was released; no socket holds it. */
    static final class FakeApp implements RemoteApplication {

        final String id;
        RemoteApplicationRegistry<FakeApp> registry;
        boolean released;
        boolean attached;
        boolean expired;
        int releases;
        int extended;
        Error releaseFailure;

        FakeApp(String id) {
            this.id = id;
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
        public boolean claimIfIdle() {
            if (released || attached) {
                return false;
            }
            released = true;
            return true;
        }

        @Override
        public boolean isExpired(long now) {
            return expired;
        }

        @Override
        public void extendLife() {
            extended++;
        }

        @Override
        public boolean isReleased() {
            return released;
        }

        @Override
        public void release() {
            releases++;
            released = true;
            if (releaseFailure != null) {
                throw releaseFailure;
            }
            registry.remove(id, this);
        }

        @Override
        public PresenterBase getRootPresenter() {
            return null;
        }
    }

    private final RemoteApplicationRegistry<FakeApp> registry = new RemoteApplicationRegistry<>((id, request) -> {
        var app = new FakeApp(id);
        app.registry = this.registry;
        return app;
    });

    @Test
    public void eachSessionMadeHere_isTold_once() {
        var made = new CopyOnWriteArrayList<String>();
        var registration = registry.onCreated(made::add);

        var first = registry.getOrCreate("tab-1", Map.of());
        assertSame("the same session again: nothing new", first, registry.getOrCreate("tab-1", Map.of()));
        registry.getOrCreate("tab-2", Map.of());
        assertEquals(List.of("tab-1", "tab-2"), made);

        registration.remove();
        registry.getOrCreate("tab-3", Map.of());
        assertEquals(List.of("tab-1", "tab-2"), made);
    }

    @Test
    public void aSessionWithoutSocket_isReleased_whenItsClientWentElsewhere() {
        var app = registry.getOrCreate("tab-1", Map.of());

        assertTrue(registry.releaseIdle("tab-1"));
        assertTrue(app.released);
        assertNull(registry.get("tab-1"));
        assertFalse("not here: nothing to release", registry.releaseIdle("tab-1"));
        assertFalse(registry.releaseIdle("unknown"));
    }

    @Test
    public void aSessionThatFailsWhileMade_letsItsFailureThrough() {
        var failing = new RemoteApplicationRegistry<FakeApp>((id, request) -> {
            var app = new FakeApp(id);
            app.registry = null;
            // what an application does when making a session fails: it releases it, which takes it out of the registry
            failingRegistry[0].remove(id, app);
            throw new IllegalStateException("the session could not start");
        });
        failingRegistry[0] = failing;

        var thrown = assertThrows(IllegalStateException.class, () -> failing.getOrCreate("tab-1", Map.of()));
        assertEquals("the session could not start", thrown.getMessage());
        assertNull(failing.get("tab-1"));
    }

    @SuppressWarnings("unchecked")
    private final RemoteApplicationRegistry<FakeApp>[] failingRegistry = new RemoteApplicationRegistry[1];

    /**
     * The expiry sweep releases an expired session no socket holds and extends one a socket holds; a session whose
     * release throws — an {@code Error} included — does not stop the sweep, which runs on a periodic task.
     */
    @Test
    public void theExpirySweep_releasesTheIdle_extendsTheAttached_andSurvivesAFailure() {
        var failing = registry.getOrCreate("failing", Map.of());
        failing.expired = true;
        failing.releaseFailure = new AssertionError("release failed");
        var idle = registry.getOrCreate("idle", Map.of());
        idle.expired = true;
        var attached = registry.getOrCreate("attached", Map.of());
        attached.expired = true;
        attached.attached = true;
        var alive = registry.getOrCreate("alive", Map.of());

        registry.removeExpireds();

        assertEquals(1, idle.releases);
        assertNull(registry.get("idle"));
        assertEquals(0, attached.releases);
        assertEquals(1, attached.extended);
        assertEquals(0, alive.releases);
        assertEquals(1, failing.releases);
        assertNull("taken out before its release, which failed", registry.get("failing"));
    }

    /** A close, the expiry and a client gone elsewhere may each come to a session: it is released once. */
    @Test
    public void aSessionIsReleasedOnce_whoeverComesToIt() {
        var app = registry.getOrCreate("tab-1", Map.of());

        assertTrue(registry.releaseIfIdle(app));
        assertFalse(registry.releaseIfIdle(app));
        assertFalse(registry.releaseIdle("tab-1"));
        assertEquals(1, app.releases);
    }

    /** A session released late takes out of the registry only itself, never the one made since under its id. */
    @Test
    public void aLateRelease_leavesTheSessionMadeSinceInPlace() {
        var old = registry.getOrCreate("tab-1", Map.of());
        registry.remove("tab-1", old);
        var made = registry.getOrCreate("tab-1", Map.of());

        old.release();

        assertSame(made, registry.get("tab-1"));
    }
}
