package br.com.wdc.framework.cube;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * For tests: checks that every navigation of an application could be undone, so that a broken rule of the journal
 * shows on the normal path instead of only when a navigation fails (ADR 0037, 0039).
 *
 * <p>
 * Before each navigation asked from outside one (not a redirect), the probe takes a picture of the state the presenters
 * hold, runs the navigation as a trial that fails at its last moment, before the commit, and takes the picture again.
 * Whatever the undo did not bring back is a difference: a private field a reused presenter changed in
 * {@code applyParameters}, a value changed in place inside a prop, a timer stopped outside {@code afterCommit}. Then the
 * navigation runs for real.
 * </p>
 *
 * <p>
 * The picture walks, from each live presenter, its fields and what they hold: scopes and their props, collections,
 * maps, arrays, and objects of the application's own classes, field by field. It does not walk into the application,
 * another presenter, a thread, an atomic or a lock (a counter meant not to come back, such as the one that gives the
 * tokens of the loads), the classes of the JDK other than collections, nor what {@link #stopAt} names (a service a
 * presenter holds in a field): those it compares by identity. A lambda is compared by where it was written and by the
 * identity of what it captured, so the same method reference made again is the same. A kept prop
 * ({@link Scope#keptProp}) is left out: a failed navigation leaves it on purpose.
 * </p>
 *
 * <p>
 * Each navigation runs twice, the trial included: what it does outside the props (a call to a server, a fault armed to
 * fire once) happens twice. Use it with services that allow it. Not for production: it reads private fields by
 * reflection.
 * </p>
 */
public final class UndoProbe implements CubeApplication.NavigationProbe {

    /** Installs a probe on {@code app}: from now on, each navigation is first tried and undone. */
    public static UndoProbe install(CubeApplication app) {
        var probe = new UndoProbe(app);
        app.probe = probe;
        return probe;
    }

    private final CubeApplication app;
    private final List<Class<?>> stops = new ArrayList<>();
    private final Map<String, Supplier<?>> watched = new LinkedHashMap<>();
    private final List<String> differences = new ArrayList<>();
    private int probed;

    private UndoProbe(CubeApplication app) {
        this.app = app;
    }

    /** Compares the objects of these types by identity, without walking into them: services, clients, caches. */
    public UndoProbe stopAt(Class<?>... types) {
        this.stops.addAll(List.of(types));
        return this;
    }

    /** Also pictures what {@code root} gives: state of the application outside the presenters that a navigation changes. */
    public UndoProbe watch(String name, Supplier<?> root) {
        this.watched.put(name, root);
        return this;
    }

    /** Takes the probe off the application. */
    public void uninstall() {
        if (this.app.probe == this) {
            this.app.probe = null;
        }
    }

    /** How many navigations were tried. */
    public int navigationsProbed() {
        return this.probed;
    }

    /** What the undo of each navigation did not bring back, one line per difference. */
    public List<String> differences() {
        return List.copyOf(this.differences);
    }

    /** @throws AssertionError listing what the undo did not bring back, when anything */
    public void assertUndoable() {
        if (!this.differences.isEmpty()) {
            throw new AssertionError("A failed navigation would not come back exactly as it was:\n  "
                    + String.join("\n  ", this.differences));
        }
    }

    @Override
    public void beforeNavigation(CubeApplication app, CubePlace target, CubeIntent intent) {
        var ids = new IdentityHashMap<Object, Integer>();
        var before = picture(ids);
        var trial = app.newNavigation();
        trial.trial = true;
        try {
            trial.execute(target, intent.copy());
        } catch (CubeNavigation.TrialEnd expected) {
            // undone as a failure would be
        } catch (RuntimeException | Error failed) {
            // the navigation fails by itself: undone as well, and the real one will say why
        }
        this.probed++;
        var after = picture(ids);
        compare(target, before, after);
    }

    private void compare(CubePlace target, Map<String, String> before, Map<String, String> after) {
        var paths = new TreeMap<String, Boolean>();
        before.keySet()
                .forEach(path -> paths.put(path, true));
        after.keySet()
                .forEach(path -> paths.put(path, true));
        String reported = null;
        for (var path : paths.keySet()) {
            if (reported != null && path.length() > reported.length() && path.startsWith(reported)
                    && ".[{".indexOf(path.charAt(reported.length())) >= 0) {
                continue; // inside what was already reported as replaced
            }
            var was = before.get(path);
            var is = after.get(path);
            if (was == null ? is != null : !was.equals(is)) {
                reported = path;
                this.differences.add("to " + target.getName() + ": " + path + ": " + (was == null ? "(absent)" : was)
                        + " -> " + (is == null ? "(absent)" : is));
            }
        }
    }

    // :: The picture

    private Map<String, String> picture(IdentityHashMap<Object, Integer> ids) {
        var out = new LinkedHashMap<String, String>();
        var walked = new IdentityHashMap<Object, Boolean>();
        var presenters = new TreeMap<>(this.app.presenterMap);
        out.put("presenters", presenters.keySet()
                .toString());
        for (var entry : presenters.entrySet()) {
            var presenter = entry.getValue();
            var path = presenter.getClass()
                    .getSimpleName() + "(" + entry.getKey() + ")";
            out.put(path, describe(presenter, ids));
            walked.put(presenter, true);
            walkFields(path, presenter, out, walked, ids);
        }
        for (var entry : this.watched.entrySet()) {
            walk(entry.getKey(), entry.getValue()
                    .get(), out, walked, ids);
        }
        return out;
    }

    private void walk(String path, Object value, Map<String, String> out, IdentityHashMap<Object, Boolean> walked,
            IdentityHashMap<Object, Integer> ids) {
        if (value == null || isValue(value)) {
            out.put(path, String.valueOf(value));
            return;
        }
        out.put(path, describe(value, ids));
        if (walked.put(value, true) != null || isStop(value)) {
            return;
        }
        if (value instanceof Prop<?> prop) {
            if (!prop.isKept()) {
                walk(path + ".value", prop.get(), out, walked, ids);
            }
        } else if (value instanceof Collection<?> items) {
            var i = 0;
            for (var item : items) {
                walk(path + "[" + i++ + "]", item, out, walked, ids);
            }
        } else if (value instanceof Map<?, ?> map) {
            for (var entry : map.entrySet()) {
                var key = entry.getKey();
                var name = key == null || isValue(key) ? String.valueOf(key) : describe(key, ids);
                walk(path + "{" + name + "}", entry.getValue(), out, walked, ids);
            }
        } else if (value.getClass()
                .isArray()) {
            for (int i = 0, n = Array.getLength(value); i < n; i++) {
                walk(path + "[" + i + "]", Array.get(value, i), out, walked, ids);
            }
        } else if (isLambda(value)) {
            captures(path, value, out, ids);
        } else if (!isJdk(value.getClass())) {
            walkFields(path, value, out, walked, ids);
        }
    }

    private void walkFields(String path, Object owner, Map<String, String> out, IdentityHashMap<Object, Boolean> walked,
            IdentityHashMap<Object, Integer> ids) {
        for (var type = owner.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (var field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) {
                    continue; // an inner class's outer instance is not its state
                }
                walk(path + "." + field.getName(), read(field, owner), out, walked, ids);
            }
        }
    }

    /**
     * What a lambda captured, by identity (or value): the same method reference made again captures the same objects.
     * They are not walked: a lambda often holds a service.
     */
    private static void captures(String path, Object lambda, Map<String, String> out,
            IdentityHashMap<Object, Integer> ids) {
        for (var field : lambda.getClass()
                .getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            var captured = read(field, lambda);
            out.put(path + "." + field.getName(),
                    captured == null || isValue(captured) ? String.valueOf(captured) : describe(captured, ids));
        }
    }

    private static Object read(Field field, Object owner) {
        try {
            field.setAccessible(true);
            return field.get(owner);
        } catch (ReflectiveOperationException | RuntimeException unreadable) {
            return "(unreadable)";
        }
    }

    /**
     * The object, by identity: its class and a number given the first time it is seen in this check. A lambda is named by
     * its whole class name, which is one per place it was written in the code (the hidden class an invokedynamic is bound
     * to, {@code Outer$$Lambda/0x…}, the same for the whole process); what it captured is compared field by field.
     */
    private static String describe(Object value, IdentityHashMap<Object, Integer> ids) {
        var type = value.getClass();
        if (isLambda(value)) {
            return "lambda " + type.getName();
        }
        var id = ids.computeIfAbsent(value, v -> ids.size() + 1);
        return type.getSimpleName() + "#" + id;
    }

    private boolean isStop(Object value) {
        if (value instanceof CubeApplication || value instanceof CubePresenter || value instanceof Thread) {
            return true;
        }
        var name = value.getClass()
                .getName();
        if (name.startsWith("java.util.concurrent.atomic.") || name.startsWith("java.util.concurrent.locks.")) {
            return true;
        }
        for (var stop : this.stops) {
            if (stop.isInstance(value)) {
                return true;
            }
        }
        return false;
    }

    /** Compared by value: text, the JDK's numbers (not its atomics, which are counters), and the like. */
    private static boolean isValue(Object value) {
        return value instanceof CharSequence || value instanceof Boolean || value instanceof Character
                || value instanceof Enum<?> || value instanceof Class<?> || value instanceof Integer
                || value instanceof Long || value instanceof Short || value instanceof Byte || value instanceof Double
                || value instanceof Float || value instanceof java.math.BigDecimal
                || value instanceof java.math.BigInteger;
    }

    private static boolean isLambda(Object value) {
        var type = value.getClass();
        return type.isSynthetic() || type.isHidden();
    }

    private static boolean isJdk(Class<?> type) {
        var name = type.getName();
        return name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("jdk.")
                || name.startsWith("sun.");
    }
}
