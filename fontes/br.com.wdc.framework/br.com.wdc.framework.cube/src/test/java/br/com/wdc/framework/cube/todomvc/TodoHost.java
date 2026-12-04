package br.com.wdc.framework.cube.todomvc;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import br.com.wdc.framework.cube.Action;
import br.com.wdc.framework.cube.ActionOf;
import br.com.wdc.framework.cube.Scope;

/**
 * The browser, emulated: the address bar and its history, the events of the user and the paint. Each event the user
 * makes (an address, Back, a click) enters as an action of the application, as a host does; the paint runs after it,
 * the derived state first ({@code commitComputedState}). Drawing a scope installs its updater, which counts the
 * redraws asked for.
 */
public final class TodoHost {

    final TodoApp app;

    private final List<String> entries = new ArrayList<>();
    private int index = -1;
    private volatile boolean historyNavigation;

    /** What reached the host: failures of navigations and actions the guard did not take. */
    final List<Throwable> failures = new CopyOnWriteArrayList<>();

    private final AtomicInteger redraws = new AtomicInteger();
    private final Runnable updater = redraws::incrementAndGet;
    private volatile String screen = "";

    TodoHost(TodoApp app) {
        this.app = app;
        app.historyListener = this::historyChanged;
    }

    // :: The user's events

    /**
     * The page opens on an address. When that first navigation fails nothing was composed before it, so nothing comes
     * back: the host goes to the root instead, which goes on to the lists (or to the login).
     */
    void start(String address) {
        open(address);
        if (app.getLastPlace() == null) {
            open(RootKeys.PLACE.getName());
        }
    }

    /** The user types an address. */
    void open(String address) {
        enter(() -> app.go(address));
    }

    /** The browser's Back: the address changes first; a navigation that fails puts the browser back where it was. */
    void back() {
        enter(() -> {
            if (index <= 0) {
                return;
            }
            index--;
            historyNavigation = true;
            try {
                app.go(entries.get(index));
            } catch (RuntimeException | Error failure) {
                index++;
                throw failure;
            } finally {
                historyNavigation = false;
            }
        });
    }

    void click(Action action) {
        try {
            action.run();
        } catch (Throwable failure) {
            failures.add(failure);
        }
        app.runExclusively(this::paint);
    }

    <T> void click(ActionOf<T> action, T value) {
        try {
            action.run(value);
        } catch (Throwable failure) {
            failures.add(failure);
        }
        app.runExclusively(this::paint);
    }

    /** The user types in the new todo field: the view mirrors it in the scope, with no redraw (R4). */
    void type(String text) {
        app.listPresenter().scope.newTodoText.setSilently(text);
    }

    /** Runs a user event on a thread of its own, as a second event arriving while the first runs. */
    Thread inBackground(Runnable event) {
        var thread = new Thread(() -> {
            try {
                event.run();
            } catch (Throwable failure) {
                failures.add(failure);
            }
        });
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private void enter(Runnable body) {
        try {
            app.runExclusively(() -> {
                try {
                    body.run();
                } finally {
                    paint();
                }
            });
        } catch (Throwable failure) {
            failures.add(failure);
        }
    }

    // :: The address bar

    private void historyChanged() {
        if (historyNavigation || app.getLastPlace() == null) {
            return;
        }
        var address = address(app.newIntent());
        if (index >= 0 && entries.get(index)
                .equals(address)) {
            return;
        }
        while (entries.size() > index + 1) {
            entries.remove(entries.size() - 1);
        }
        entries.add(address);
        index++;
    }

    /** The place and its parameters, in the order of their names. */
    private static String address(br.com.wdc.framework.cube.CubeIntent intent) {
        var query = intent.getQueryString();
        if (query.isEmpty()) {
            return intent.getPlace()
                    .getName();
        }
        var params = new ArrayList<>(List.of(query.split("&")));
        params.sort(null);
        return intent.getPlace()
                .getName() + "?" + String.join("&", params);
    }

    String url() {
        return index >= 0 ? entries.get(index) : "";
    }

    List<String> history() {
        return List.copyOf(entries);
    }

    // :: The paint

    private void paint() {
        app.commitComputedState();
        screen = render();
    }

    /** A frame painted while an action runs (a browser paints between the awaits of a slow action). */
    String frame() {
        return render();
    }

    /** Paints again, as after an event: the answer of a load arrived, a timer ticked. */
    void refresh() {
        app.runExclusively(this::paint);
    }

    String screen() {
        return screen;
    }

    int redraws() {
        return redraws.get();
    }

    private String render() {
        var app = this.app.appScope;
        if (app == null) {
            return "(blank)";
        }
        var out = new StringBuilder();
        draw(app);
        if (app.notice.get() != null) {
            out.append("notice#")
                    .append(app.noticeSeq.get())
                    .append(": ")
                    .append(app.notice.get())
                    .append('\n');
        }
        if (app.errorSeq.get() > 0) {
            out.append("errors: ")
                    .append(app.errorSeq.get())
                    .append('\n');
        }
        var content = app.content.get();
        if (content == null) {
            out.append("(blank)\n");
        } else if (content instanceof LoginScope login) {
            draw(login);
            out.append("login next=")
                    .append(login.next.get())
                    .append('\n');
        } else if (content instanceof ListsScope lists) {
            draw(lists);
            out.append("lists ")
                    .append(lists.lists.get())
                    .append('\n');
            if (lists.content.get() instanceof ListScope list) {
                renderList(list, out);
            } else {
                out.append("  (pick a list)\n");
            }
        }
        return out.toString();
    }

    private void renderList(ListScope list, StringBuilder out) {
        draw(list);
        out.append("  list ")
                .append(list.listId.get())
                .append(' ')
                .append(list.name.get())
                .append(" filter=")
                .append(list.filter.get());
        if (list.loading.get()) {
            out.append(" [skeleton]");
        }
        if (list.saving.get()) {
            out.append(" saving...");
        }
        if (list.clock.get() != null) {
            out.append(" clock=")
                    .append(list.clock.get());
        }
        if (list.tags.get() != null && !list.tags.get()
                .isEmpty()) {
            out.append(" tags=")
                    .append(list.tags.get());
        }
        out.append('\n');
        var filter = list.filter.get();
        for (var row : list.rows.get()) {
            draw(row);
            var done = row.done.get();
            if (ListKeys.ACTIVE.equals(filter) && done || ListKeys.COMPLETED.equals(filter) && !done) {
                continue;
            }
            out.append("    [")
                    .append(done ? 'x' : ' ')
                    .append("] ")
                    .append(row.title.get());
            if (row.countdown.get() != null) {
                out.append(" (")
                        .append(row.countdown.get())
                        .append(')');
            }
            out.append('\n');
        }
        out.append("    ")
                .append(list.remaining.get())
                .append(" items left");
        if (list.hasCompleted.get()) {
            out.append(" | clear completed");
        }
        out.append('\n');
        var confirm = list.confirm.get();
        if (confirm != null) {
            draw(confirm);
            out.append("  confirm: ")
                    .append(confirm.message.get())
                    .append('\n');
        }
        if (list.detail.get() instanceof TodoScope todo) {
            draw(todo);
            out.append("  detail #")
                    .append(todo.todoId.get())
                    .append(' ')
                    .append(todo.title.get())
                    .append('\n');
        }
    }

    private void draw(Scope scope) {
        scope.setUpdater(updater);
    }
}
