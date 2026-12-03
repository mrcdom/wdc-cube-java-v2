package br.com.wdc.framework.cube;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import br.com.wdc.framework.commons.storage.ClientStorage;

/**
 * A failed navigation puts back the presenters that were there and gives its slot back, whatever it failed with; a
 * navigation a presenter asks for while being put back runs after that, once.
 */
public class FailedNavigationTest {

    static final class App extends CubeApplication {

        final List<String> log = new ArrayList<>();
        boolean signedIn;
        int homeFailures;
        Error homeError;
        boolean loop;

        @Override
        public CubePlace getRootPlace() {
            return Places.ROOT;
        }

        @Override
        public void updateHistory() {
            // NOOP
        }

        @Override
        public ClientStorage clientSessionStore() {
            return null;
        }

        @Override
        public ClientStorage clientPersistentStore() {
            return null;
        }

        @Override
        protected Map<Integer, CubePresenter> createPresenterMap() {
            return new HashMap<>();
        }
    }

    static class Presenter extends AbstractCubePresenter<App> {

        final String name;
        boolean released;

        Presenter(App app, String name) {
            super(app);
            this.name = name;
        }

        @Override
        public boolean applyParameters(CubeIntent intent, boolean initialization, boolean deepest) {
            app.log.add(name + (initialization ? "+" : ""));
            return true;
        }

        @Override
        public void release() {
            released = true;
            app.log.add(name + "-");
        }
    }

    /** The open area: a signed-in user is sent to the home, as a guard does. */
    static final class OpenPresenter extends Presenter {

        OpenPresenter(App app) {
            super(app, "open");
        }

        @Override
        public boolean applyParameters(CubeIntent intent, boolean initialization, boolean deepest) {
            super.applyParameters(intent, initialization, deepest);
            if (app.signedIn) {
                return app.navigate(Places.HOME, app.newIntent());
            }
            return true;
        }
    }

    /** The home: fails to open while {@code homeFailures} lasts. */
    static final class HomePresenter extends Presenter {

        HomePresenter(App app) {
            super(app, "home");
        }

        @Override
        public boolean applyParameters(CubeIntent intent, boolean initialization, boolean deepest) {
            super.applyParameters(intent, initialization, deepest);
            if (app.loop) {
                return app.navigate(Places.LOOP, app.newIntent());
            }
            if (initialization && app.homeError != null) {
                throw app.homeError;
            }
            if (initialization && app.homeFailures > 0) {
                throw new IllegalStateException("home failed, " + app.homeFailures--);
            }
            return true;
        }
    }

    static final class Places {
        static final CubePlace ROOT = CubePlace.root("root", (App a) -> new Presenter(a, "root"));
        static final CubePlace OPEN = ROOT.child("open", OpenPresenter::new);
        static final CubePlace HOME = ROOT.child("home", HomePresenter::new);
        static final CubePlace LOOP = ROOT.child("loop", (App a) -> new HomePresenter(a));
    }

    private static App openApp() {
        var app = new App();
        assertTrue(app.navigate(Places.OPEN, app.newIntent()));
        return app;
    }

    private static void assertLive(App app, CubePlace... places) {
        assertEquals(places.length, app.presenterMap.size());
        for (var place : places) {
            var presenter = (Presenter) app.presenterMap.get(place.getId());
            assertFalse(place + " released while live", presenter.released);
        }
    }

    @Test
    public void aHomeThatFailsAfterSignIn_leavesTheOpenAreaLive_andTheFailureToTheCaller() {
        var app = openApp();
        app.signedIn = true;
        app.homeFailures = 2; // the sign-in's navigation, and the guard's that follows it

        var caught = assertThrows(IllegalStateException.class, () -> app.navigate(Places.HOME, app.newIntent()));

        assertEquals("home failed, 2", caught.getMessage());
        assertEquals("the guard's navigation ran once, after, and failed too", 1, caught.getSuppressed().length);
        assertEquals("home failed, 1", caught.getSuppressed()[0].getMessage());
        assertNull(app.navigation);
        assertLive(app, Places.ROOT, Places.OPEN);
        assertEquals(0, app.homeFailures);

        // the application goes on answering
        assertTrue(app.navigate(Places.HOME, app.newIntent()));
        assertLive(app, Places.ROOT, Places.HOME);
    }

    @Test
    public void theNavigationAskedForWhileBeingPutBack_runsAfter_andMaySucceed() {
        var app = openApp();
        app.signedIn = true;
        app.homeFailures = 1; // only the sign-in's navigation fails

        var caught = assertThrows(IllegalStateException.class, () -> app.navigate(Places.HOME, app.newIntent()));

        assertEquals(0, caught.getSuppressed().length);
        assertNull(app.navigation);
        assertLive(app, Places.ROOT, Places.HOME);
    }

    @Test
    public void anError_rollsBackAndGivesTheSlotBack() {
        var app = openApp();
        app.homeError = new AssertionError("boom");

        assertThrows(AssertionError.class, () -> app.navigate(Places.HOME, app.newIntent()));

        assertNull(app.navigation);
        assertLive(app, Places.ROOT, Places.OPEN);
        assertTrue(app.log.contains("home-"));

        app.homeError = null;
        assertTrue(app.navigate(Places.HOME, app.newIntent()));
    }

    @Test
    public void endlessRedirects_areStopped_andTheApplicationGoesOn() {
        var app = openApp();
        app.loop = true;

        assertThrows(IllegalStateException.class, () -> app.navigate(Places.LOOP, app.newIntent()));

        assertNull(app.navigation);
        app.loop = false;
        assertTrue(app.navigate(Places.HOME, app.newIntent()));
        assertLive(app, Places.ROOT, Places.HOME);
    }
}
