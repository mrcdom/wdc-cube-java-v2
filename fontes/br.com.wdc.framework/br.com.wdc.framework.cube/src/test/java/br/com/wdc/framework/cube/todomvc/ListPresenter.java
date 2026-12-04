package br.com.wdc.framework.cube.todomvc;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import br.com.wdc.framework.cube.AbstractCubePresenter;
import br.com.wdc.framework.cube.Answer;
import br.com.wdc.framework.cube.ActionOf;
import br.com.wdc.framework.cube.ActionOf2;
import br.com.wdc.framework.cube.CubeIntent;
import br.com.wdc.framework.cube.ScopeSlot;
import br.com.wdc.framework.cube.todomvc.ListScope.ConfirmScope;
import br.com.wdc.framework.cube.todomvc.ListScope.TodoRowScope;
import br.com.wdc.framework.cube.todomvc.support.FakeClock;
import br.com.wdc.framework.cube.todomvc.support.FakeServer.Push;
import br.com.wdc.framework.cube.todomvc.support.FakeServer.TodoData;

/**
 * {@code /lists/:listId?filter=…}: the same presenter serves every list. Switching lists shows the list at once with a
 * skeleton and loads the todos without holding the navigation (R1).
 */
final class ListPresenter extends AbstractCubePresenter<TodoApp, ListScope> {

    private ScopeSlot ownerSlot;

    private final ScopeSlot detailSlot = this.scope.detail::set;

    private final ConfirmScope confirmDialog = new ConfirmScope();

    private FakeClock.Timer clockTimer;

    private final Map<Long, FakeClock.Timer> rowTimers = new HashMap<>();

    private Runnable unsubscribe = () -> {
    };

    private Answer<Boolean> pendingAnswer;

    private final ActionOf2<Long, List<TodoData>> onLoaded;
    private final ActionOf<Push> onPushed;
    private final br.com.wdc.framework.cube.Action onClockTick;

    ListPresenter(TodoApp app) {
        super(app, new ListScope());
        this.scope.onAdd = action(this::addTodo);
        this.scope.onSave = action(this::save);
        this.scope.onFilter = actionOf(this::changeFilter);
        this.scope.onOpenTodo = actionOf(this::openTodo);
        this.confirmDialog.onAnswer = actionOf(this::answer);
        this.onLoaded = actionOf2(this::loaded);
        this.onPushed = actionOf(this::pushed);
        this.onClockTick = action(this::tick);
    }

    // :: Navigation

    @Override
    public boolean applyParameters(CubeIntent intent, boolean initialization, boolean deepest) {
        var keys = new ListKeys(app, intent);
        this.ownerSlot = keys.parentSlot();

        if (initialization) {
            app.afterCommit(() -> this.unsubscribe = app.server.subscribe(this.onPushed::run));
        }

        var listId = keys.listId();
        if (listId == null || app.server.listInfo(listId) == null) {
            new ListsKeys(app, intent).flip();
            return false;
        }

        if (!Objects.equals(listId, this.scope.listId.get())) {
            openList(listId);
        }
        this.scope.filter.set(keys.filter());

        this.ownerSlot.setScope(this.scope);
        if (deepest) {
            this.scope.detail.set(null);
        } else {
            keys.withParentSlot(this.detailSlot);
        }
        app.faults.checkApply("list");
        return true;
    }

    @Override
    public void publishParameters(CubeIntent intent) {
        new ListKeys(app, intent).withListId(this.scope.listId.get())
                .withFilter(this.scope.filter.get());
    }

    private void openList(String listId) {
        var info = app.server.listInfo(listId);
        this.scope.listId.set(listId);
        this.scope.name.set(info.name());
        this.scope.sprint.set(info.sprint());
        this.scope.newTodoText.set("");
        this.scope.confirm.set(null);
        var tags = new ArrayList<String>();
        if (info.sprint()) {
            tags.add("sprint");
        }
        if (info.shared()) {
            tags.add("shared");
            app.notice("List " + info.name() + " is shared: others may change it");
        }
        this.scope.tags.set(tags);
        syncRows(List.of());
        this.scope.loading.set(true);
        updateClock();

        // a token never given before: one brought back by a failed navigation is not given again
        var token = app.nextLoadToken();
        this.scope.loadToken.set(token);
        Runnable load = () -> app.server.loadTodos(listId, todos -> this.onLoaded.run(token, todos));
        if (app.loadsAtOnce) {
            load.run();
        } else {
            app.afterCommit(load);
        }
    }

    @Override
    public void release() {
        this.unsubscribe.run();
        if (this.clockTimer != null) {
            this.clockTimer.cancel();
            this.clockTimer = null;
        }
        this.rowTimers.values()
                .forEach(FakeClock.Timer::cancel);
        this.rowTimers.clear();
        if (this.pendingAnswer != null) {
            this.pendingAnswer.complete(false); // the dialog leaves with the list: the delete is cancelled
        }
        app.faults.checkRelease("list");
    }

    // :: Derived state (R10)

    @Override
    public void commitComputedState() {
        var rows = this.scope.rows.get();
        var remaining = (int) rows.stream()
                .filter(r -> !r.done.get())
                .count();
        this.scope.remaining.set(remaining);
        this.scope.hasCompleted.set(remaining < rows.size());
    }

    // :: Load (R1)

    private void loaded(Long token, List<TodoData> todos) {
        if (!token.equals(this.scope.loadToken.get())) {
            return; // the answer of a load the list no longer waits for
        }
        syncRows(todos);
        this.scope.loading.set(false);
    }

    /**
     * The rows of {@code todos}: the row of a todo already shown is kept; a row that leaves stops its countdown, and a
     * new one starts it, once the navigation (if one runs) is accepted.
     */
    private void syncRows(List<TodoData> todos) {
        var byId = new HashMap<Long, TodoRowScope>();
        for (var row : this.scope.rows.get()) {
            byId.put(row.id, row);
        }
        var rows = new ArrayList<TodoRowScope>();
        for (var todo : todos) {
            var row = byId.remove(todo.id());
            if (row == null) {
                row = newRow(todo.id());
            }
            row.title.set(todo.title());
            row.done.set(todo.done());
            row.dueAt.set(todo.dueAt());
            rows.add(row);
        }
        this.scope.rows.set(rows);
        for (var row : rows) {
            if (row.dueAt.get() != null) {
                countdown(row);
            }
        }
        app.afterCommit(() -> {
            for (var row : rows) {
                if (row.dueAt.get() != null && !this.rowTimers.containsKey(row.id)) {
                    this.rowTimers.put(row.id, app.clock.every(1000, rowTick(row)));
                }
            }
            for (var left : byId.values()) {
                var timer = this.rowTimers.remove(left.id);
                if (timer != null) {
                    timer.cancel();
                }
            }
        });
    }

    private TodoRowScope newRow(long id) {
        var row = new TodoRowScope(id);
        row.onToggle = action(() -> toggle(row));
        row.onDelete = action(() -> delete(row));
        return row;
    }

    // :: Row countdown (R7)

    private Runnable rowTick(TodoRowScope row) {
        var tick = action(() -> countdown(row));
        return tick::run;
    }

    private void countdown(TodoRowScope row) {
        var left = Math.max(0, (row.dueAt.get() - app.clock.now()) / 1000);
        row.countdown.set(left + "s");
    }

    /** How many rows have a countdown running: the test reads the presenter's own state. */
    int rowTimersRunning() {
        return (int) this.rowTimers.values()
                .stream()
                .filter(FakeClock.Timer::isActive)
                .count();
    }

    // :: Sprint clock (R3)

    /** Shows the clock on a sprint list; the timer starts or stops once the navigation is accepted. */
    private void updateClock() {
        var sprint = this.scope.sprint.get();
        if (sprint) {
            tick();
        } else {
            this.scope.clock.set(null);
        }
        app.afterCommit(() -> {
            if (sprint && this.clockTimer == null) {
                this.clockTimer = app.clock.every(1000, this.onClockTick::run);
            } else if (!sprint && this.clockTimer != null) {
                this.clockTimer.cancel();
                this.clockTimer = null;
            }
        });
    }

    private void tick() {
        this.scope.clock.set("t=" + app.clock.now() / 1000 + "s");
    }

    boolean clockRunning() {
        return this.clockTimer != null && this.clockTimer.isActive();
    }

    // :: Actions

    private void addTodo() {
        var text = this.scope.newTodoText.get();
        if (text == null || text.isBlank()) {
            return;
        }
        app.server.addTodo(this.scope.listId.get(), text.trim());
        this.scope.newTodoText.set("");
        syncRows(app.server.todosOf(this.scope.listId.get()));
    }

    private void save() {
        this.scope.saving.set(true);
        try {
            app.server.saveList(this.scope.listId.get());
        } finally {
            this.scope.saving.set(false);
        }
    }

    private void changeFilter(String filter) {
        new ListKeys(app).withFilter(filter)
                .flip();
    }

    private void openTodo(Long todoId) {
        new TodoKeys(app).withTodoId(todoId)
                .flip();
    }

    private void toggle(TodoRowScope row) {
        row.done.set(!row.done.get());
    }

    /** Asks "are you sure?" and waits for the answer, which comes from the click on the dialog (R5). */
    private void delete(TodoRowScope row) {
        var answer = new Answer<Boolean>();
        this.pendingAnswer = answer;
        this.scope.confirm.set(this.confirmDialog);
        this.confirmDialog.message.set("Delete \"" + row.title.get() + "\"?");
        boolean confirmed = app.await(answer); // the others run meanwhile: the click that answers, Back
        this.pendingAnswer = null;
        this.scope.confirm.set(null);
        if (confirmed) {
            app.server.deleteTodo(this.scope.listId.get(), row.id);
            syncRows(app.server.todosOf(this.scope.listId.get()));
        }
    }

    private void answer(Boolean confirmed) {
        var answer = this.pendingAnswer;
        if (answer != null) {
            answer.complete(confirmed);
        }
    }

    Answer<Boolean> pendingAnswer() {
        return this.pendingAnswer;
    }

    /** Another user changed a todo (R6). */
    private void pushed(Push push) {
        if (!push.listId()
                .equals(this.scope.listId.get()) || this.scope.loading.get()) {
            return; // the load in progress brings it
        }
        var todos = new ArrayList<TodoData>();
        for (var row : this.scope.rows.get()) {
            if (row.id != push.todo()
                    .id()) {
                todos.add(new TodoData(row.id, row.title.get(), row.done.get(), row.dueAt.get()));
            }
        }
        todos.add(push.todo());
        syncRows(todos);
    }
}
