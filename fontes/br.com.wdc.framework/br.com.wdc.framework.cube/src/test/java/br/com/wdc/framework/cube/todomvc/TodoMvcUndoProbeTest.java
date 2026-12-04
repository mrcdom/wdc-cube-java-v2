package br.com.wdc.framework.cube.todomvc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Before;
import org.junit.Test;

import br.com.wdc.framework.cube.UndoProbe;
import br.com.wdc.framework.cube.todomvc.support.FakeClock;
import br.com.wdc.framework.cube.todomvc.support.FakeServer;

/**
 * The TodoMVC's ordinary navigations, with no failure injected, each one also tried and undone by an
 * {@link UndoProbe}: a rule of the journal broken by a presenter shows here, on the normal path.
 */
public class TodoMvcUndoProbeTest {

    private FakeServer server;
    private TodoApp app;
    private TodoHost host;
    private UndoProbe probe;

    @Before
    public void setUp() {
        var clock = new FakeClock();
        server = new FakeServer();
        server.addList("A", "Sprint", true, false);
        server.addList("B", "Home", false, false);
        server.addList("S", "Shared", false, true);
        server.seed("A", 1, "write tests", false, 60_000L);
        server.seed("A", 2, "review PR", true, null);
        server.seed("B", 7, "buy milk", false, null);
        server.seed("B", 8, "pay rent", false, 120_000L);
        server.seed("S", 60, "shared thing", false, null);
        app = new TodoApp(clock, server);
        host = new TodoHost(app);
        probe = UndoProbe.install(app);
    }

    /** Signs in, goes through the lists, a filter, a detail and back, a shared list and Back. */
    private void tour() {
        host.start("app");
        host.click(((LoginScope) app.appScope.content.get()).onSignIn, "jdoe");
        open("list?ls-id=A");
        host.click(app.listPresenter().scope.onFilter, ListKeys.ACTIVE);
        host.click(app.listPresenter().scope.onOpenTodo, 1L);
        host.click(((TodoScope) app.listPresenter().scope.detail.get()).onClose);
        open("list?ls-id=B");
        open("todo?ls-id=B&td-id=8");
        open("list?ls-id=S");
        host.back();
        host.back();
        server.respondAll();
        host.refresh();
        assertEquals(host.failures.toString(), 0, host.failures.size());
    }

    private void open(String address) {
        host.open(address);
        server.respondAll();
        host.refresh();
    }

    @Test
    public void theOrdinaryNavigations_wouldEachComeBackExactly() {
        tour();

        assertTrue(probe.navigationsProbed() >= 10);
        assertEquals(List.of(), probe.differences());
        assertEquals("list?ls-id=B", host.url());
    }

    @Test
    public void timersStoppedInsideTheNavigation_showWithNoFailureInjected() {
        app.timersAtOnce = true; // as an application written before afterCommit

        tour();

        assertTrue(probe.differences()
                .toString(), probe.differences()
                        .stream()
                        .anyMatch(d -> d.contains("ListPresenter") && d.contains(".clockTimer")));
        assertTrue(probe.differences()
                .toString(), probe.differences()
                        .stream()
                        .anyMatch(d -> d.contains("ListPresenter") && d.contains(".rowTimers")));
    }
}
