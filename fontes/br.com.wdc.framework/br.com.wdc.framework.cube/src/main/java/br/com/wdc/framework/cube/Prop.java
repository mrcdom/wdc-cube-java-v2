package br.com.wdc.framework.cube;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * An observed field of a {@link Scope}. {@link #set} keeps the value and, only when it changed
 * ({@link Objects#equals}), tells its scope, which asks for the redraw.
 *
 * <p>
 * A value is kept as it was given: a list, a set or a map is copied, unmodifiable, when it is set. Changing it in place
 * is refused through {@link #get}, and does not reach the prop through the reference it was set from; a new value goes
 * through {@link #set}, so what changes is seen, drawn and, inside a navigation, journaled.
 * </p>
 */
public final class Prop<T> {

    private final Scope owner;

    /** A failed navigation leaves it as it set it ({@link Scope#keptProp}). */
    private final boolean kept;

    private volatile T value;

    Prop(Scope owner, T initial, boolean kept) {
        this.owner = owner;
        this.kept = kept;
        this.value = frozen(initial);
        owner.adopt(this.value);
    }

    /** Whether a failed navigation leaves it as it set it. */
    boolean isKept() {
        return kept;
    }

    /** The current value. */
    public T get() {
        return value;
    }

    /** Replaces the value; tells the scope only when it changed. */
    public void set(T newValue) {
        if (Objects.equals(value, newValue)) {
            return;
        }
        var frozen = frozen(newValue);
        var journal = owner.journal();
        if (journal != null && !kept) {
            journal.record(this, value, frozen);
        }
        value = frozen;
        owner.adopt(frozen);
        owner.changed();
    }

    /**
     * Gives the prop back a value it had, when a navigation that changed it failed. Like {@link #set}, the scope is told
     * only when the value restored differs from the current one: otherwise what draws it is already right.
     */
    @SuppressWarnings("unchecked")
    void restore(Object previous) {
        if (Objects.equals(value, previous)) {
            return;
        }
        value = (T) previous;
        owner.adopt(previous);
        owner.changed();
    }

    /**
     * Replaces the value without telling the scope, and outside any navigation's journal: for what the view writes back
     * as it goes — what the user types, mirrored with no redraw at each key — and for a view that, while drawing,
     * consumes a one-shot message (an error shown once), where a redraw would take the message away. A navigation that
     * fails meanwhile leaves the value written here.
     */
    public void setSilently(T newValue) {
        value = frozen(newValue);
    }

    /** {@code value} as a prop keeps it: a collection is copied, unmodifiable. */
    @SuppressWarnings("unchecked")
    private static <T> T frozen(T value) {
        if (value instanceof List<?> list) {
            return (T) Collections.unmodifiableList(new ArrayList<>(list));
        }
        if (value instanceof Set<?> set) {
            return (T) Collections.unmodifiableSet(new LinkedHashSet<>(set));
        }
        if (value instanceof Map<?, ?> map) {
            return (T) Collections.unmodifiableMap(new LinkedHashMap<>(map));
        }
        return value;
    }

    @Override
    public String toString() {
        return String.valueOf(value);
    }
}
