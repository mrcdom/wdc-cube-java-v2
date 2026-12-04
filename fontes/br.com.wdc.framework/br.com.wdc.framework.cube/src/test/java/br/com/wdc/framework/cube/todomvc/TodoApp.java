package br.com.wdc.framework.cube.todomvc;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import br.com.wdc.framework.commons.storage.ClientStorage;
import br.com.wdc.framework.cube.CubeApplication;
import br.com.wdc.framework.cube.CubeIntent;
import br.com.wdc.framework.cube.CubePlace;
import br.com.wdc.framework.cube.CubePresenter;
import br.com.wdc.framework.cube.todomvc.support.FakeClock;
import br.com.wdc.framework.cube.todomvc.support.FakeServer;
import br.com.wdc.framework.cube.todomvc.support.Faults;

/** TodoMVC with several lists, on the Cube. */
public final class TodoApp extends CubeApplication {

    /** Every place: listing them loads their keys, which declare them. */
    static final List<CubePlace> PLACES = List.of(RootKeys.PLACE, LoginKeys.PLACE, ListsKeys.PLACE, ListKeys.PLACE,
            TodoKeys.PLACE);

    private static final String TARGET = "todo-target";

    final FakeClock clock;
    final FakeServer server;
    final Faults faults = new Faults();
    final Session session = new Session();

    /**
     * The list starts its load at once, inside the navigation, instead of once it is accepted: a load that may be
     * answered after a navigation that failed, which only the token protects.
     */
    boolean loadsAtOnce;

    /**
     * The list starts and stops its timers at once, inside the navigation, instead of once it is accepted: what an
     * application written before {@code afterCommit} does, which an {@link br.com.wdc.framework.cube.UndoProbe} shows.
     */
    boolean timersAtOnce;

    /** The root's scope, which the host draws. */
    AppScope appScope;

    /** Told of every history update: the browser. */
    Runnable historyListener = () -> {
    };

    /** Where the tokens of the loads come from: never brought back, so a token is never given twice. */
    private final AtomicLong loadTokens = new AtomicLong();

    /** The unexpected failures alerted, for the tests. */
    final List<Throwable> alerted = new ArrayList<>();

    TodoApp(FakeClock clock, FakeServer server) {
        this.clock = clock;
        this.server = server;
    }

    @Override
    public CubePlace getRootPlace() {
        return PLACES.get(0);
    }

    @Override
    public boolean navigate(CubePlace target, CubeIntent intent) {
        if (intent.getAttribute(TARGET) == null) {
            intent.setAttribute(TARGET, target);
        }
        return super.navigate(target, intent);
    }

    /** The address the navigation in transit goes to: where the login sends the user back (R8). */
    String targetAddress(CubeIntent intent) {
        var target = (CubePlace) intent.getAttribute(TARGET);
        var query = intent.getQueryString();
        return target.getName() + (query.isEmpty() ? "" : "?" + query);
    }

    /** Runs what the list does to its timers: once the navigation is accepted, or at once ({@link #timersAtOnce}). */
    void timers(Runnable effect) {
        if (timersAtOnce) {
            effect.run();
        } else {
            afterCommit(effect);
        }
    }

    long nextLoadToken() {
        return loadTokens.incrementAndGet();
    }

    /** A notice for the user, from any presenter (R9). */
    void notice(String text) {
        appScope.notice.set(text);
        appScope.noticeSeq.set(appScope.noticeSeq.get() + 1);
    }

    @Override
    public void alertUnexpectedError(String message, Throwable error) {
        alerted.add(error);
        if (appScope != null) {
            appScope.errorSeq.set(appScope.errorSeq.get() + 1);
        }
    }

    @Override
    public void updateHistory() {
        faults.checkHistory();
        historyListener.run();
    }

    ListPresenter listPresenter() {
        return (ListPresenter) presenterMap.get(ListKeys.PLACE.getId());
    }

    CubePresenter presenterOf(CubePlace place) {
        return presenterMap.get(place.getId());
    }

    int presenterCount() {
        return presenterMap.size();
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
