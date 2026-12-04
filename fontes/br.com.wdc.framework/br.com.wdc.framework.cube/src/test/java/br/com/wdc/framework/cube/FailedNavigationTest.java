package br.com.wdc.framework.cube;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import br.com.wdc.framework.commons.storage.ClientStorage;

/**
 * A failed navigation gives the caller its failure with the composition from before it, as it was: no place is walked
 * again, so no rule that depends on data (a guard) leads elsewhere; the props it changed get their values back (drawn
 * again when that differs from what they hold), and the presenters it created are released.
 */
public class FailedNavigationTest {

    static final class RootScope extends Scope {
        final Prop<Scope> content = prop();
    }

    static final class PageScope extends Scope {
        final Prop<String> shown = prop("");
        final Prop<Scope> panel = prop();
        /** Something said to the user: a failed navigation leaves it. */
        final Prop<String> notice = keptProp(null);
    }

    /** A segment of the home: no presenter binds it, it reaches the application through the scope that holds it. */
    static final class PanelScope extends Scope {
        final Prop<String> title = prop("");
    }

    static final class App extends CubeApplication {

        final List<String> log = new ArrayList<>();
        RootScope root;
        boolean signedIn;
        int homeFailures;
        int detailFailures;
        Error homeError;
        boolean loop;
        /** Another application, whose scope the home changes while it opens (as on the same thread). */
        App other;
        /** Run by every presenter of these places at the start of its applyParameters, with its name. */
        java.util.function.Consumer<String> onApply = name -> {
        };
        /** Run by every presenter of these places when released, with its name. */
        java.util.function.Consumer<String> onRelease = name -> {
        };

        @Override
        public CubePlace getRootPlace() {
            return Places.ROOT;
        }

        /** Thrown by the next history update, when set. */
        RuntimeException historyFailure;
        int historyUpdates;

        @Override
        public void updateHistory() {
            this.historyUpdates++;
            var failure = this.historyFailure;
            this.historyFailure = null;
            if (failure != null) {
                throw failure;
            }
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

    /** What every presenter of these places does: it logs what it is asked, and whether it was released. */
    static class Logged<S extends Scope> extends AbstractCubePresenter<App, S> {

        final String name;
        boolean released;

        Logged(App app, String name, S scope) {
            super(app, scope);
            this.name = name;
        }

        @Override
        public void release() {
            released = true;
            app.log.add(name + "-");
            app.onRelease.accept(name);
        }
    }

    static class Presenter extends Logged<PageScope> {

        Presenter(App app, String name) {
            super(app, name, new PageScope());
        }

        @Override
        public boolean applyParameters(CubeIntent intent, boolean initialization, boolean deepest) {
            app.log.add(name + (initialization ? "+" : ""));
            app.onApply.accept(name);
            if (deepest) {
                app.root.content.set(this.scope); // the root's slot
            }
            return true;
        }
    }

    static final class RootPresenter extends Logged<RootScope> {

        RootPresenter(App app) {
            super(app, "root", new RootScope());
            app.root = this.scope;
        }

        @Override
        public boolean applyParameters(CubeIntent intent, boolean initialization, boolean deepest) {
            app.log.add(name + (initialization ? "+" : ""));
            app.onApply.accept(name);
            return true;
        }
    }

    /** The open area: a signed-in user is sent to the home, as a guard does. */
    static final class OpenPresenter extends Presenter {

        OpenPresenter(App app) {
            super(app, "open");
        }

        @Override
        public boolean applyParameters(CubeIntent intent, boolean initialization, boolean deepest) {
            if (app.signedIn) {
                app.log.add("open redirects");
                return app.navigate(Places.HOME, app.newIntent());
            }
            return super.applyParameters(intent, initialization, deepest);
        }
    }

    /** The home: fails to open while {@code homeFailures} lasts; shows what it is asked for. */
    static final class HomePresenter extends Presenter {

        final PanelScope panel = new PanelScope();

        HomePresenter(App app) {
            super(app, "home");
            this.scope.panel.set(this.panel);
        }

        @Override
        public boolean applyParameters(CubeIntent intent, boolean initialization, boolean deepest) {
            super.applyParameters(intent, initialization, deepest);
            this.scope.shown.set(deepest ? "own panels" : "a detail");
            this.panel.title.set(deepest ? "latest products" : "related products");
            if (app.other != null) {
                app.other.root.content.set(null);
            }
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

    /** A detail under the home: fails to open while {@code detailFailures} lasts. */
    static final class DetailPresenter extends Presenter {

        DetailPresenter(App app) {
            super(app, "detail");
        }

        @Override
        public boolean applyParameters(CubeIntent intent, boolean initialization, boolean deepest) {
            super.applyParameters(intent, initialization, deepest);
            if (initialization && app.detailFailures > 0) {
                app.detailFailures--;
                throw new IllegalStateException("detail failed");
            }
            return true;
        }
    }

    static final class Places {
        static final CubePlace ROOT = CubePlace.root("root", RootPresenter::new);
        static final CubePlace OPEN = ROOT.child("open", OpenPresenter::new);
        static final CubePlace HOME = ROOT.child("home", HomePresenter::new);
        static final CubePlace DETAIL = HOME.child("detail", DetailPresenter::new);
        static final CubePlace LOOP = ROOT.child("loop", (App a) -> new HomePresenter(a));
    }

    private static App appAt(CubePlace place) {
        var app = new App();
        assertTrue(app.navigate(place, app.newIntent()));
        app.log.clear();
        return app;
    }

    private static Presenter presenterAt(App app, CubePlace place) {
        return (Presenter) app.presenterMap.get(place.getId());
    }

    private static void assertLive(App app, CubePlace... places) {
        assertEquals(places.length, app.presenterMap.size());
        for (var place : places) {
            assertFalse(place + " released while live", ((Logged<?>) app.presenterMap.get(place.getId())).released);
        }
    }

    @Test
    public void aHomeThatFailsAfterSignIn_leavesTheLoginAsItWas_andNoGuardRuns() {
        var app = appAt(Places.OPEN);
        var openScope = presenterAt(app, Places.OPEN).scope;
        var redraws = new int[1];
        app.root.setUpdater(() -> redraws[0]++);
        app.signedIn = true; // the sign-in sets the user, then goes to the home
        app.homeFailures = 1;

        var caught = assertThrows(IllegalStateException.class, () -> app.navigate(Places.HOME, app.newIntent()));

        assertEquals("home failed, 1", caught.getMessage());
        assertEquals(0, caught.getSuppressed().length);
        assertNull(app.navigation);
        assertLive(app, Places.ROOT, Places.OPEN);
        assertSame("the root shows the open area again", openScope, app.root.content.get());
        assertFalse("no guard ran on the way back", app.log.contains("open redirects"));
        assertTrue("the home made for it is released", app.log.contains("home-"));
        assertTrue("the restored root is drawn again", redraws[0] > 0);

        // the application goes on answering
        assertTrue(app.navigate(Places.HOME, app.newIntent()));
        assertLive(app, Places.ROOT, Places.HOME);
    }

    @Test
    public void whatAReusedPresenterChanged_getsItsValueBack_andIsDrawnAgain() {
        var app = appAt(Places.HOME);
        var home = presenterAt(app, Places.HOME);
        assertEquals("own panels", home.scope.shown.get());
        var redraws = new int[1];
        home.scope.setUpdater(() -> redraws[0]++);
        app.detailFailures = 1;

        assertThrows(IllegalStateException.class, () -> app.navigate(Places.DETAIL, app.newIntent()));

        assertEquals("own panels", home.scope.shown.get());
        assertSame(home.scope, app.root.content.get());
        assertTrue(redraws[0] > 0);
        assertLive(app, Places.ROOT, Places.HOME);
        assertEquals(List.of("root", "home", "detail+", "detail-"), app.log);
    }

    @Test
    public void aRestoredValueEqualToTheCurrentOne_asksForNoRedraw() {
        var app = appAt(Places.HOME);
        var home = presenterAt(app, Places.HOME);
        var redraws = new int[1];
        home.scope.setUpdater(() -> redraws[0]++);

        app.navigation = new CubeNavigation<>(app);
        var journal = app.navigation.journal;
        home.scope.shown.set("changed");
        home.scope.shown.set("own panels"); // back to the first value before the undo
        var before = redraws[0];
        app.navigation = null;
        journal.undo();

        assertEquals("own panels", home.scope.shown.get());
        assertEquals(before, redraws[0]);
    }

    @Test
    public void anError_rollsBackAndGivesTheSlotBack() {
        var app = appAt(Places.OPEN);
        app.homeError = new AssertionError("boom");

        assertThrows(AssertionError.class, () -> app.navigate(Places.HOME, app.newIntent()));

        assertNull(app.navigation);
        assertLive(app, Places.ROOT, Places.OPEN);
        assertTrue(app.log.contains("home-"));

        app.homeError = null;
        assertTrue(app.navigate(Places.HOME, app.newIntent()));
    }

    @Test
    public void endlessRedirects_areStopped_andTheCompositionFromBeforeTheFirstComesBack() {
        var app = appAt(Places.OPEN);
        var openScope = presenterAt(app, Places.OPEN).scope;
        app.loop = true;

        assertThrows(IllegalStateException.class, () -> app.navigate(Places.LOOP, app.newIntent()));

        assertNull(app.navigation);
        assertLive(app, Places.ROOT, Places.OPEN);
        assertSame(openScope, app.root.content.get());
        app.loop = false;
        assertTrue(app.navigate(Places.HOME, app.newIntent()));
        assertLive(app, Places.ROOT, Places.HOME);
    }

    @Test
    public void aNavigationThatGoesThrough_leavesNothingRecorded() {
        var app = appAt(Places.OPEN);
        assertTrue(app.navigate(Places.HOME, app.newIntent()));
        var home = presenterAt(app, Places.HOME);

        home.scope.shown.set("after");
        // a later failed navigation must not bring back what was changed between navigations
        app.detailFailures = 1;
        assertThrows(IllegalStateException.class, () -> app.navigate(Places.DETAIL, app.newIntent()));
        assertEquals("after", home.scope.shown.get());
    }

    @Test
    public void whatASegmentOfAReusedPresenterChanged_getsItsValueBack() {
        var app = appAt(Places.HOME);
        var home = (HomePresenter) presenterAt(app, Places.HOME);
        assertEquals("latest products", home.panel.title.get());
        var redraws = new int[1];
        home.panel.setUpdater(() -> redraws[0]++);
        app.detailFailures = 1;

        assertThrows(IllegalStateException.class, () -> app.navigate(Places.DETAIL, app.newIntent()));

        assertEquals("latest products", home.panel.title.get());
        assertTrue(redraws[0] > 0);
    }

    @Test
    public void theJournalBelongsToTheApplication_notToTheThread() {
        var other = appAt(Places.OPEN);
        var app = appAt(Places.OPEN);
        app.other = other;
        app.homeFailures = 1;

        assertThrows(IllegalStateException.class, () -> app.navigate(Places.HOME, app.newIntent()));

        assertNull("the other application's change, on the same thread, is not undone", other.root.content.get());
        assertNull(app.navigation);
        assertNull(other.navigation);
    }

    @Test
    public void aFailureAfterTheCompositionWasAccepted_reachesTheCaller_andKeepsIt() {
        var app = appAt(Places.OPEN);
        app.historyFailure = new IllegalStateException("history failed");
        app.historyUpdates = 0;

        var caught = assertThrows(IllegalStateException.class, () -> app.navigate(Places.HOME, app.newIntent()));

        assertEquals("history failed", caught.getMessage());
        assertEquals("not rolled back, which would update it again", 1, app.historyUpdates);
        assertNull(app.navigation);
        assertLive(app, Places.ROOT, Places.HOME);
        assertSame(presenterAt(app, Places.HOME).scope, app.root.content.get());
    }

    @Test
    public void aHistoryThatFailsOnTheWayBack_doesNotLeaveANavigationRunning() {
        var app = appAt(Places.OPEN);
        app.homeFailures = 1;
        app.historyFailure = new IllegalStateException("history failed");

        assertThrows(IllegalStateException.class, () -> app.navigate(Places.HOME, app.newIntent()));

        assertNull(app.navigation);
        assertLive(app, Places.ROOT, Places.OPEN);
        assertTrue(app.navigate(Places.HOME, app.newIntent()));
        assertLive(app, Places.ROOT, Places.HOME);
    }

    // :: What lives outside the props waits for the commit

    @Test
    public void anEffect_runsOnceTheCompositionIsAccepted_withNoNavigationRunning() {
        var app = appAt(Places.OPEN);
        var during = new ArrayList<CubeNavigation<?>>();
        app.onApply = name -> {
            if (name.equals("home")) {
                app.afterCommit(() -> {
                    during.add(app.navigation);
                    app.log.add("effect");
                });
            }
        };

        assertTrue(app.navigate(Places.HOME, app.newIntent()));

        assertEquals(List.of("root", "home+", "open-", "effect"), app.log);
        assertEquals(1, during.size());
        assertNull("no navigation runs: what an effect changes is not journaled", during.get(0));
    }

    @Test
    public void aNavigationThatFails_neverRunsItsEffects() {
        var app = appAt(Places.HOME);
        app.onApply = name -> app.afterCommit(() -> app.log.add("effect of " + name));
        app.detailFailures = 1;

        assertThrows(IllegalStateException.class, () -> app.navigate(Places.DETAIL, app.newIntent()));

        assertFalse(app.log.toString(), app.log.stream()
                .anyMatch(line -> line.startsWith("effect")));

        app.onApply = name -> {
        };
        assertTrue(app.navigate(Places.HOME, app.newIntent()));
        assertFalse("nothing left over for the next commit", app.log.stream()
                .anyMatch(line -> line.startsWith("effect")));
    }

    @Test
    public void anEffectAskedForOutsideANavigation_runsAtOnce() {
        var app = appAt(Places.HOME);

        app.afterCommit(() -> app.log.add("effect"));

        assertEquals(List.of("effect"), app.log);
    }

    @Test
    public void theEffectsOfAnInterruptedNavigation_runAtTheCommitOfTheRedirect() {
        var app = appAt(Places.OPEN);
        var asked = new int[1];
        app.onApply = name -> {
            if (name.equals("root") && asked[0]++ == 0) { // by the navigation the open area interrupts
                app.afterCommit(() -> app.log.add("effect"));
            }
        };
        app.signedIn = true; // the open area redirects to the home

        app.navigate(Places.OPEN, app.newIntent());

        assertLive(app, Places.ROOT, Places.HOME);
        assertEquals("asked for by the first navigation, run once by the redirect that went through", 1, app.log.stream()
                .filter("effect"::equals)
                .count());
    }

    @Test
    public void anEffectAskedForByAReleaseOnTheWayBack_runsAtOnce() {
        var app = appAt(Places.HOME);
        app.onRelease = name -> app.afterCommit(() -> app.log.add("effect of " + name + "'s release"));
        app.detailFailures = 1;

        assertThrows(IllegalStateException.class, () -> app.navigate(Places.DETAIL, app.newIntent()));

        assertTrue(app.log.toString(), app.log.contains("effect of detail's release"));
    }

    @Test
    public void anEffectThatFails_reachesTheCaller_withTheCompositionKept_andTheOthersRun() {
        var app = appAt(Places.OPEN);
        app.onApply = name -> {
            if (name.equals("home")) {
                app.afterCommit(() -> {
                    throw new IllegalStateException("effect failed");
                });
                app.afterCommit(() -> app.log.add("second effect"));
            }
        };

        var caught = assertThrows(IllegalStateException.class, () -> app.navigate(Places.HOME, app.newIntent()));

        assertEquals("effect failed", caught.getMessage());
        assertTrue(app.log.contains("second effect"));
        assertNull(app.navigation);
        assertLive(app, Places.ROOT, Places.HOME);
    }

    // :: What the journal takes back

    @Test
    public void aKeptProp_isLeftAsTheFailedNavigationSetIt() {
        var app = appAt(Places.HOME);
        var home = presenterAt(app, Places.HOME);
        app.onApply = name -> {
            if (name.equals("home")) {
                home.scope.notice.set("the detail may fail: its data is partial");
            }
        };
        app.detailFailures = 1;

        assertThrows(IllegalStateException.class, () -> app.navigate(Places.DETAIL, app.newIntent()));

        assertEquals("own panels", home.scope.shown.get());
        assertEquals("the detail may fail: its data is partial", home.scope.notice.get());
    }

    @Test
    public void aPropWrittenSilentlySinceTheNavigationSetIt_keepsThatValue() {
        var app = appAt(Places.HOME);
        var home = presenterAt(app, Places.HOME);

        app.navigation = new CubeNavigation<>(app);
        var journal = app.navigation.journal;
        home.scope.shown.set("cleared by the navigation");
        home.scope.shown.setSilently("typed by the user meanwhile");
        app.navigation = null;
        journal.undo();

        assertEquals("typed by the user meanwhile", home.scope.shown.get());
    }

    @Test
    public void aPropChangedOnAnotherThreadWhileANavigationRuns_isRefused() throws Exception {
        var app = appAt(Places.HOME);
        var home = presenterAt(app, Places.HOME);
        app.navigation = new CubeNavigation<>(app);
        var failures = new ArrayList<Throwable>();

        var other = new Thread(() -> {
            try {
                home.scope.shown.set("pushed");
            } catch (Throwable caught) {
                failures.add(caught);
            }
            home.scope.shown.setSilently("typed"); // what the view writes back is not refused
        });
        other.start();
        other.join(5_000);
        app.navigation = null;

        assertEquals(1, failures.size());
        assertTrue(failures.get(0) instanceof IllegalStateException);
        assertEquals("typed", home.scope.shown.get());
    }
}
