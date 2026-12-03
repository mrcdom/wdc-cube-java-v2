package br.com.wdc.framework.cube;

import java.util.Objects;

/**
 * An observed field of a {@link Scope}. {@link #set} keeps the value and, only when it changed
 * ({@link Objects#equals}), tells its scope, which asks for the redraw.
 */
public final class Prop<T> {

    private final Scope owner;

    private volatile T value;

    Prop(Scope owner, T initial) {
        this.owner = owner;
        this.value = initial;
        owner.adopt(initial);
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
        var journal = owner.journal();
        if (journal != null) {
            journal.record(this, value);
        }
        value = newValue;
        owner.adopt(newValue);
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
     * Replaces the value without telling the scope. Only for a view that, while drawing, consumes a one-shot message
     * (an error shown once): it is already drawing, and a redraw would take the message away.
     */
    public void setSilently(T newValue) {
        value = newValue;
    }

    @Override
    public String toString() {
        return String.valueOf(value);
    }
}
