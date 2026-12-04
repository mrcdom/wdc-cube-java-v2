package br.com.wdc.framework.cube.todomvc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.function.BooleanSupplier;

import org.junit.Before;
import org.junit.Test;

import br.com.wdc.framework.cube.todomvc.support.FakeClock;
import br.com.wdc.framework.cube.todomvc.support.FakeServer;
import br.com.wdc.framework.cube.todomvc.support.FakeServer.TodoData;

/**
 * The journal of a navigation against a TodoMVC with real requirements: each scenario injects a failure (and, where it
 * matters, a delay) and checks four things afterwards: the screen, the address, the presenter's own state, and a
 * navigation that follows, where stale state shows.
 */
public class TodoMvcChallengeTest {

    private FakeClock clock;
    private FakeServer server;
    private TodoApp app;
    private TodoHost host;

    @Before
    public void setUp() {
        clock = new FakeClock();
        server = new FakeServer();
        server.addList("A", "Sprint", true, false);
        server.addList("B", "Home", false, false);
        server.addList("C", "Work", false, false);
        server.addList("S", "Shared", false, true);
        server.seed("A", 1, "write tests", false, 60_000L);
        server.seed("A", 2, "review PR", true, null);
        server.seed("B", 7, "buy milk", false, null);
        server.seed("B", 8, "pay rent", false, 120_000L);
        server.seed("C", 9, "plan week", false, null);
        server.seed("S", 60, "shared thing", false, null);
        app = new TodoApp(clock, server);
        host = new TodoHost(app);
        app.session.signIn("jdoe", clock.now());
    }

    // :: C1 — identity and the "changed?" guard

    @Test
    public void c01_aFailedDetailOfAnotherList_thenThatList_loadsIt() {
        onList("A");
        app.faults.failApply("todo", new IllegalStateException("detail failed"));

        host.open("todo?ls-id=B&td-id=7");
        settleOrigin("A");

        assertEquals(1, host.failures.size());
        assertEquals("list?ls-id=A", host.url());
        assertTrue(host.screen(), host.screen()
                .contains("list A Sprint"));
        assertTrue(host.screen()
                .contains("write tests"));
        assertEquals("A", app.listPresenter().scope.listId.get());

        onList("B");
        assertEquals("list?ls-id=B", host.url());
        assertTrue(host.screen(), host.screen()
                .contains("list B Home"));
        assertTrue(host.screen()
                .contains("buy milk"));
        assertFalse(host.screen()
                .contains("write tests"));
    }

    // :: C2 — the answer of the undone load arrives after the rollback

    @Test
    public void c02_aFailedNavigation_neverStartsItsLoad() {
        onList("A");
        app.faults.failApply("todo", new IllegalStateException("detail failed"));

        host.open("todo?ls-id=B&td-id=7");

        assertEquals("the load waits for the commit", 0, server.pendingLoads("B"));
        assertEquals("list?ls-id=A", host.url());
        assertFalse(app.listPresenter().scope.loading.get());

        onList("B");
        assertTrue(host.screen(), host.screen()
                .contains("buy milk"));
    }

    @Test
    public void c02_theAnswerOfALoadStartedByAFailedNavigation_isDropped() {
        app.loadsAtOnce = true;
        onList("A");
        app.faults.failApply("todo", new IllegalStateException("detail failed"));
        host.open("todo?ls-id=B&td-id=7");
        assertEquals(1, server.pendingLoads("B"));

        server.respond("B"); // late
        settleOrigin("A");
        host.refresh();

        assertEquals("list?ls-id=A", host.url());
        assertTrue(host.screen(), host.screen()
                .contains("write tests"));
        assertFalse(host.screen(), host.screen()
                .contains("buy milk"));
        assertFalse(app.listPresenter().scope.loading.get());

        onList("B");
        assertTrue(host.screen(), host.screen()
                .contains("buy milk"));
    }

    // :: C3 — the late answer arrives after the next load started

    @Test
    public void c03_theAnswerOfALoadStartedByAFailedNavigation_doesNotPassForTheNextOne() {
        app.loadsAtOnce = true;
        onList("A");
        app.faults.failApply("todo", new IllegalStateException("detail failed"));
        host.open("todo?ls-id=B&td-id=7");

        host.open("list?ls-id=C"); // C's load starts
        server.respond("B"); // B's late answer
        host.refresh();

        assertTrue(host.screen(), host.screen()
                .contains("list C Work filter=all [skeleton]"));
        assertFalse(host.screen(), host.screen()
                .contains("buy milk"));

        server.respond("C");
        host.refresh();
        assertTrue(host.screen(), host.screen()
                .contains("plan week"));
        assertFalse(host.screen(), host.screen()
                .contains("buy milk"));
    }

    @Test
    public void c03_theAnswerOfASupersededLoad_isDropped() {
        onList("A");
        host.open("list?ls-id=B");
        host.open("list?ls-id=C");

        server.respond("B");
        host.refresh();
        assertTrue(host.screen(), host.screen()
                .contains("list C Work filter=all [skeleton]"));

        server.respond("C");
        host.refresh();
        assertTrue(host.screen(), host.screen()
                .contains("plan week"));
        assertFalse(host.screen(), host.screen()
                .contains("buy milk"));
    }

    // :: C4 — the sprint clock

    @Test
    public void c04_theClockOfTheSprintList_keepsRunningAfterAFailedSwitch() {
        onList("A");
        clock.advance(3_000);
        host.refresh();
        assertTrue(host.screen(), host.screen()
                .contains("clock=t=3s"));

        app.faults.failApply("list", new IllegalStateException("list failed"));
        host.open("list?ls-id=B");
        clock.advance(2_000);
        host.refresh();

        assertEquals("list?ls-id=A", host.url());
        assertTrue("the clock still runs: " + host.screen(), host.screen()
                .contains("clock=t=5s"));
        assertTrue(app.listPresenter()
                .clockRunning());

        onList("B");
        assertFalse(host.screen(), host.screen()
                .contains("clock="));
        assertFalse(app.listPresenter()
                .clockRunning());
    }

    // :: C5 — typing while a slow navigation runs

    @Test
    public void c05_whatTheUserTypesDuringAFailedNavigation_survivesIt() throws Exception {
        onList("A");
        host.type("milk");
        var gate = server.arm("fetchTodo");
        app.faults.failApply("todo", new IllegalStateException("detail failed"));

        var flip = host.inBackground(() -> host.open("todo?ls-id=B&td-id=7"));
        gate.awaitEntered();
        var redraws = host.redraws();
        host.type("eggs"); // does not wait for the navigation
        assertEquals("typing asks for no redraw", redraws, host.redraws());
        gate.open();
        flip.join(5_000);

        assertEquals("list?ls-id=A", host.url());
        assertEquals("eggs", app.listPresenter().scope.newTodoText.get());

        host.click(app.listPresenter().scope.onAdd);
        assertTrue(host.screen(), host.screen()
                .contains("[ ] eggs"));
    }

    // :: C6 — a push arrives during a slow navigation that fails

    @Test
    public void c06_aPushDuringAFailedNavigation_waitsAndIsAppliedAfter() throws Exception {
        onList("A");
        var gate = server.arm("fetchTodo");
        app.faults.failApply("todo", new IllegalStateException("detail failed"));

        var flip = host.inBackground(() -> host.open("todo?ls-id=B&td-id=7"));
        gate.awaitEntered();
        var push = host.inBackground(() -> server.push("A", new TodoData(50, "from bob", false, null)));
        awaitWaiting(push);
        gate.open();
        flip.join(5_000);
        push.join(5_000);
        settleOrigin("A");
        host.refresh();

        assertEquals("list?ls-id=A", host.url());
        assertTrue(host.screen(), host.screen()
                .contains("from bob"));
        assertTrue(host.screen()
                .contains("write tests"));

        onList("B");
        assertFalse(host.screen()
                .contains("from bob"));
    }

    // :: C7 — a dialog awaited while the user presses Back

    @Test
    public void c07_backWhileTheDeleteDialogWaits_doesNotDeadlock() throws Exception {
        host.open("lists");
        onList("A");
        var list = app.listPresenter();
        var row = list.scope.rows.get()
                .get(0);

        var delete = host.inBackground(() -> host.click(row.onDelete));
        assertEventually("the dialog opens", () -> list.scope.confirm.get() != null
                && list.scope.confirm.get().message.get() != null);
        assertTrue(host.frame(), host.frame()
                .contains("confirm: Delete \"write tests\"?"));

        var back = host.inBackground(host::back);
        try {
            assertEventually("Back runs while the dialog waits", () -> host.url()
                    .equals("lists"));
        } finally {
            // without it the threads of a deadlock would never end
            var answer = list.pendingAnswer();
            if (answer != null && !host.url()
                    .equals("lists")) {
                answer.complete(false);
            }
        }
        back.join(5_000);
        delete.join(5_000);
        assertFalse("the delete ended: the dialog left with its list", delete.isAlive());

        host.refresh();
        assertTrue(host.screen(), host.screen()
                .contains("(pick a list)"));
        assertEquals(2, server.todosOf("A")
                .size());

        onList("A");
        assertNull(app.listPresenter().scope.confirm.get());
    }

    // :: C8 — events while a slow action runs

    @Test
    public void c08_eventsDuringASlowAction_waitInTheirOrder() throws Exception {
        onList("A");
        onList("B");
        var list = app.listPresenter();
        var gate = server.arm("saveList");

        var save = host.inBackground(() -> host.click(list.scope.onSave));
        gate.awaitEntered();
        assertTrue("the slow action shows its progress: " + host.frame(), host.frame()
                .contains("saving..."));

        var open = host.inBackground(() -> host.click(list.scope.onOpenTodo, 7L));
        awaitWaiting(open);
        var back = host.inBackground(host::back);
        awaitWaiting(back);
        gate.open();
        save.join(5_000);
        open.join(5_000);
        back.join(5_000);

        assertEquals(host.failures.toString(), 0, host.failures.size());
        assertEquals("the detail opened, then Back closed it", "list?ls-id=B", host.url());
        assertFalse(host.screen(), host.screen()
                .contains("detail"));
        assertEquals(java.util.List.of("list?ls-id=A", "list?ls-id=B", "todo?ls-id=B&td-id=7"), host.history());
    }

    // :: C9 — a notice emitted during a navigation that fails

    @Test
    public void c09_aNoticeEmittedDuringAFailedNavigation_staysShown() {
        onList("A");
        app.faults.failApply("todo", new IllegalStateException("detail failed"));

        host.open("todo?ls-id=S&td-id=60");

        assertEquals("list?ls-id=A", host.url());
        assertTrue(host.screen(), host.screen()
                .contains("notice#1: List Shared is shared"));

        onList("B");
        assertTrue(host.screen(), host.screen()
                .contains("notice#1"));
    }

    // :: C10 — rows with a countdown of their own

    @Test
    public void c10_theCountdownOfTheRowsBroughtBack_keepsRunning() {
        onList("A");
        clock.advance(1_000);
        host.refresh();
        assertTrue(host.screen(), host.screen()
                .contains("write tests (59s)"));

        app.faults.failApply("list", new IllegalStateException("list failed"));
        host.open("list?ls-id=B");
        settleOrigin("A");
        clock.advance(5_000);
        host.refresh();

        assertEquals("list?ls-id=A", host.url());
        assertTrue("the row's countdown runs: " + host.screen(), host.screen()
                .contains("write tests (54s)"));
        assertEquals(1, app.listPresenter()
                .rowTimersRunning());

        onList("B");
        assertEquals("only B's row counts down", 1, app.listPresenter()
                .rowTimersRunning());
    }

    // :: C11 — the session expires during a navigation that fails for another reason

    @Test
    public void c11_theSessionThatExpiresDuringAFailedNavigation_isCheckedByTheNextEntry() throws Exception {
        onList("A");
        var gate = server.arm("fetchTodo");
        app.faults.failApply("todo", new IllegalStateException("detail failed"));

        var flip = host.inBackground(() -> host.open("todo?ls-id=B&td-id=7"));
        gate.awaitEntered();
        app.session.expire(clock.now());
        gate.open();
        flip.join(5_000);

        assertEquals("no guard runs on the way back", "list?ls-id=A", host.url());
        assertTrue(host.screen(), host.screen()
                .contains("list A Sprint"));

        host.open("list?ls-id=B");
        assertEquals("login?lg-next=list%3Fls-id%3DB", host.url());
        assertTrue(host.screen(), host.screen()
                .contains("login next=list?ls-id=B"));
    }

    @Test
    public void c11_aRedirectToTheLoginThatFails_isUndoneWithTheNavigation() {
        onList("A");
        app.session.expire(clock.now());
        app.faults.failApply("login", new IllegalStateException("login failed"));

        host.open("list?ls-id=B");

        assertEquals("list?ls-id=A", host.url());
        assertTrue(host.screen(), host.screen()
                .contains("list A Sprint"));

        host.open("list?ls-id=B");
        assertTrue(host.screen(), host.screen()
                .contains("login next=list?ls-id=B"));
    }

    // :: C12 — failures after the commit

    @Test
    public void c12_aReleaseThatFailsAtTheCommit_keepsTheNewComposition() {
        onList("A");
        host.open("todo?ls-id=A&td-id=1");
        assertTrue(host.screen(), host.screen()
                .contains("detail #1"));
        app.faults.failRelease("todo");

        host.open("list?ls-id=A");

        assertEquals("list?ls-id=A", host.url());
        assertFalse(host.screen(), host.screen()
                .contains("detail"));

        onList("B");
        assertEquals("list?ls-id=B", host.url());
        assertTrue(host.screen()
                .contains("buy milk"));
    }

    @Test
    public void c12_aHistoryThatFails_keepsTheNewComposition_andTheNextNavigationRunsAlone() {
        onList("A");
        app.faults.failHistory(new IllegalStateException("history failed"));

        host.open("list?ls-id=B");

        assertEquals(1, host.failures.size());
        assertTrue(host.screen(), host.screen()
                .contains("list B Home"));
        assertEquals("the address the history could not record", "list?ls-id=A", host.url());

        onList("C");
        assertEquals("list?ls-id=C", host.url());
        assertTrue(host.screen(), host.screen()
                .contains("plan week"));
        assertEquals(1, host.failures.size());
    }

    // :: C13 — a failure that is not an Exception

    @Test
    public void c13_anErrorInApplyParameters_isUndoneToo() {
        onList("A");
        app.faults.failApply("todo", new AssertionError("not an exception"));

        host.open("todo?ls-id=A&td-id=1");

        assertTrue(host.failures.get(0) instanceof AssertionError);
        assertEquals("list?ls-id=A", host.url());
        assertFalse(host.screen(), host.screen()
                .contains("detail"));

        host.open("todo?ls-id=A&td-id=1");
        assertTrue(host.screen(), host.screen()
                .contains("detail #1 write tests"));
    }

    @Test
    public void c13_anErrorInANavigationOfAnAction_isUndoneAndReachesTheHost() {
        onList("A");
        app.faults.failApply("todo", new AssertionError("not an exception"));

        host.click(app.listPresenter().scope.onOpenTodo, 1L);

        assertTrue(host.failures.get(0) instanceof AssertionError);
        assertEquals("list?ls-id=A", host.url());
        assertFalse(host.screen(), host.screen()
                .contains("detail"));
    }

    // :: C14 — the first navigation fails

    @Test
    public void c14_aColdStartThatFails_composesNothing_andTheHostGoesToTheRoot() {
        app.faults.failApply("todo", new IllegalStateException("detail failed"));

        host.open("todo?ls-id=B&td-id=7");

        assertEquals("nothing came back: nothing was composed before", 1, host.failures.size());
        assertEquals("", host.url());
        assertEquals(0, app.presenterCount());
        assertTrue(host.screen(), host.screen()
                .contains("(blank)"));
        assertEquals(0, server.subscribers());
        assertEquals("the load of B waited for a commit that never came", 0, server.pendingLoads("B"));
    }

    @Test
    public void c14_theHostStartsOnTheRoot_whenTheFirstAddressFails() {
        app.faults.failApply("todo", new IllegalStateException("detail failed"));

        host.start("todo?ls-id=B&td-id=7");

        assertEquals("lists", host.url());
        assertTrue(host.screen(), host.screen()
                .contains("(pick a list)"));

        host.open("todo?ls-id=B&td-id=7");
        server.respond("B");
        host.refresh();
        assertEquals("todo?ls-id=B&td-id=7", host.url());
        assertTrue(host.screen(), host.screen()
                .contains("detail #7 buy milk"));
        assertEquals(1, server.subscribers());
    }

    // :: C15 — the derived counters

    @Test
    public void c15_theDerivedCounters_matchTheRowsBroughtBack() {
        onList("A");
        assertTrue(host.screen(), host.screen()
                .contains("1 items left | clear completed"));

        app.faults.failApply("list", new IllegalStateException("list failed"));
        host.open("list?ls-id=C");
        settleOrigin("A");

        assertTrue(host.screen(), host.screen()
                .contains("1 items left | clear completed"));

        onList("C");
        assertTrue(host.screen(), host.screen()
                .contains("1 items left\n"));
    }

    // :: C16 — a plain list changed in place

    @Test
    public void c16_theListsOfTheScreen_areReplaced_soAFailedNavigationBringsThemBack() {
        onList("A");
        assertTrue(host.screen(), host.screen()
                .contains("tags=[sprint]"));

        app.faults.failApply("list", new IllegalStateException("list failed"));
        host.open("list?ls-id=S");

        assertEquals("list?ls-id=A", host.url());
        assertTrue(host.screen(), host.screen()
                .contains("tags=[sprint]"));

        onList("S");
        assertTrue(host.screen(), host.screen()
                .contains("tags=[shared]"));
    }

    @Test
    public void c16_aListChangedInPlace_isRefusedOrNeverReachesTheProp() {
        onList("A");
        var tags = app.listPresenter().scope.tags;

        assertThrows(UnsupportedOperationException.class, () -> tags.get()
                .add("late"));

        var own = new java.util.ArrayList<>(java.util.List.of("mine"));
        app.runExclusively(() -> tags.set(own));
        own.add("changed in place");
        assertEquals(java.util.List.of("mine"), tags.get());
    }

    // :: C17 — the network falls during the navigation, and stays down

    @Test
    public void c17_theNetworkFallsDuringANavigation_andTheListFromBeforeComesBackWithoutIt() throws Exception {
        onList("A");
        var gate = server.arm("fetchTodo");

        var flip = host.inBackground(() -> host.open("todo?ls-id=B&td-id=7"));
        gate.awaitEntered(); // the list already switched to B
        server.down = true;
        gate.open(); // the detail's call fails: the network is down
        flip.join(5_000);
        host.refresh();

        assertEquals(1, host.failures.size());
        assertEquals("list?ls-id=A", host.url());
        assertTrue(host.screen(), host.screen()
                .contains("list A Sprint"));
        assertTrue("A's todos, with no call to bring them: " + host.screen(), host.screen()
                .contains("write tests"));
        assertFalse(host.screen(), host.screen()
                .contains("[skeleton]"));

        server.down = false;
        onList("B");
        assertTrue(host.screen(), host.screen()
                .contains("buy milk"));
    }

    // :: Helpers

    private void onList(String listId) {
        host.open("list?ls-id=" + listId);
        do { // every load of the list asked so far answers, the stale ones first
            server.respond(listId);
        } while (server.pendingLoads(listId) > 0);
        host.refresh();
        assertNotNull(app.listPresenter());
    }

    /**
     * Answers the load of the list a failed navigation went back to, when the way back asked for one: a rollback that
     * rebuilds the list loads it again. With nothing asked, nothing happens.
     */
    private void settleOrigin(String listId) {
        if (server.pendingLoads(listId) > 0) {
            server.respond(listId);
            host.refresh();
        }
    }

    /** Waits until the thread stops on a lock or a wait: the event it runs is waiting its turn. */
    private static void awaitWaiting(Thread thread) {
        assertEventually(thread.getName() + " waits", () -> switch (thread.getState()) {
        case BLOCKED, WAITING, TIMED_WAITING -> true;
        default -> false;
        });
    }

    /** Real time only bounds the wait: the condition is what the test waits for. */
    private static void assertEventually(String what, BooleanSupplier condition) {
        var deadline = System.nanoTime() + 2_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                fail("never happened: " + what);
            }
            Thread.onSpinWait();
        }
    }
}
