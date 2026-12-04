package br.com.wdc.framework.cube.todomvc.support;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The server and the network, faked. A load ({@link #loadTodos}) is asynchronous: it waits until the test answers it
 * ({@link #respond}), so a test decides when each answer arrives. The other calls are synchronous, and a test makes
 * one slow by arming a {@link Gate} for it. Pushes ({@link #push}) reach the subscribers on the thread that pushes.
 */
public final class FakeServer {

    public record ListData(String id, String name, boolean sprint, boolean shared) {
    }

    public record TodoData(long id, String title, boolean done, Long dueAt) {

        public TodoData withDone(boolean value) {
            return new TodoData(id, title, value, dueAt);
        }
    }

    /** Another user added or changed a todo (already applied on the server). */
    public record Push(String listId, TodoData todo) {
    }

    private final Map<String, ListData> lists = new LinkedHashMap<>();
    private final Map<String, List<TodoData>> todos = new HashMap<>();
    private long lastTodoId = 100;

    private final List<PendingLoad> pending = new ArrayList<>();
    private final Map<String, Gate> gates = new HashMap<>();
    private final List<Consumer<Push>> subscribers = new CopyOnWriteArrayList<>();
    private final Map<String, Integer> calls = new HashMap<>();

    /** The network is down: every call fails, as a request that never reaches the server. */
    public volatile boolean down;

    // :: Data

    public synchronized void addList(String id, String name, boolean sprint, boolean shared) {
        lists.put(id, new ListData(id, name, sprint, shared));
        todos.put(id, new ArrayList<>());
    }

    public synchronized TodoData seed(String listId, long id, String title, boolean done, Long dueAt) {
        var todo = new TodoData(id, title, done, dueAt);
        todos.get(listId).add(todo);
        lastTodoId = Math.max(lastTodoId, id);
        return todo;
    }

    public synchronized List<ListData> lists() {
        checkUp();
        return List.copyOf(lists.values());
    }

    public synchronized ListData listInfo(String listId) {
        count("listInfo");
        checkUp();
        return lists.get(listId);
    }

    public synchronized List<TodoData> todosOf(String listId) {
        return List.copyOf(todos.get(listId));
    }

    // :: Asynchronous load

    /** Asks for the todos of a list; {@code callback} gets them when the test answers. */
    public synchronized void loadTodos(String listId, Consumer<List<TodoData>> callback) {
        count("loadTodos");
        checkUp();
        pending.add(new PendingLoad(listId, callback));
    }

    /** Answers the oldest load of {@code listId} still waiting, on the calling thread, with the data of now. */
    public void respond(String listId) {
        PendingLoad load = null;
        synchronized (this) {
            for (var p : pending) {
                if (p.listId.equals(listId)) {
                    load = p;
                    break;
                }
            }
            if (load == null) {
                throw new AssertionError("no load of " + listId + " is waiting");
            }
            pending.remove(load);
        }
        load.callback.accept(todosOf(listId));
    }

    /** Answers every load waiting, oldest first. */
    public void respondAll() {
        while (true) {
            String listId;
            synchronized (this) {
                if (pending.isEmpty()) {
                    return;
                }
                listId = pending.get(0).listId;
            }
            respond(listId);
        }
    }

    public synchronized int pendingLoads(String listId) {
        return (int) pending.stream()
                .filter(p -> p.listId.equals(listId))
                .count();
    }

    // :: Synchronous calls

    /** The next call named {@code call} stops at the gate until the test opens it. */
    public synchronized Gate arm(String call) {
        var gate = new Gate();
        gates.put(call, gate);
        return gate;
    }

    public TodoData fetchTodo(String listId, long id) {
        pass("fetchTodo");
        checkUp();
        synchronized (this) {
            return todos.get(listId)
                    .stream()
                    .filter(t -> t.id() == id)
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("no todo " + id + " in " + listId));
        }
    }

    public synchronized TodoData addTodo(String listId, String title) {
        count("addTodo");
        var todo = new TodoData(++lastTodoId, title, false, null);
        todos.get(listId).add(todo);
        return todo;
    }

    public synchronized void deleteTodo(String listId, long id) {
        count("deleteTodo");
        todos.get(listId).removeIf(t -> t.id() == id);
    }

    public void saveList(String listId) {
        pass("saveList");
    }

    public synchronized int calls(String call) {
        return calls.getOrDefault(call, 0);
    }

    private void pass(String call) {
        Gate gate;
        synchronized (this) {
            count(call);
            gate = gates.remove(call);
        }
        if (gate != null) {
            gate.pass();
        }
    }

    private void checkUp() {
        if (down) {
            throw new IllegalStateException("network down");
        }
    }

    private void count(String call) {
        calls.merge(call, 1, Integer::sum);
    }

    // :: Push

    public Runnable subscribe(Consumer<Push> subscriber) {
        subscribers.add(subscriber);
        return () -> subscribers.remove(subscriber);
    }

    public int subscribers() {
        return subscribers.size();
    }

    /** Another user changes a todo: the server applies it, then tells every subscriber, on the calling thread. */
    public void push(String listId, TodoData todo) {
        synchronized (this) {
            var list = todos.get(listId);
            list.removeIf(t -> t.id() == todo.id());
            list.add(todo);
        }
        var push = new Push(listId, todo);
        for (var subscriber : subscribers) {
            subscriber.accept(push);
        }
    }

    private record PendingLoad(String listId, Consumer<List<TodoData>> callback) {
    }
}
