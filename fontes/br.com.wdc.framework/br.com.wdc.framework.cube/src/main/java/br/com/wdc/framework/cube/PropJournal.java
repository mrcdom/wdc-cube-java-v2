package br.com.wdc.framework.cube;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What the props held before a navigation changed them, so that a navigation that fails puts the composition back as
 * it was, without walking the places again.
 *
 * <p>
 * The composition lives in props: a child hands its scope to its parent's slot, which puts it in one of the parent's
 * props, and what the views show is in props too. The journal belongs to the navigation, and is handed to the redirect
 * that interrupts it. While the application has a navigation running, each prop of a scope of that application
 * ({@link Scope#journal}) keeps in its journal the value it had first. Undoing gives each one that value back, and asks
 * for its redraw when that differs from the current one.
 * </p>
 */
final class PropJournal {

    /** By identity: a prop does not override {@code equals}. */
    private final Map<Prop<?>, Object> before = new HashMap<>();
    private final List<Prop<?>> order = new ArrayList<>();

    /** Called by a prop about to change: the first value it had is kept. */
    void record(Prop<?> prop, Object value) {
        if (!this.before.containsKey(prop)) {
            this.before.put(prop, value);
            this.order.add(prop);
        }
    }

    /** Forgets what was kept: the navigation went through. */
    void discard() {
        this.before.clear();
        this.order.clear();
    }

    /** Gives every prop changed meanwhile its first value back, last changed first. */
    void undo() {
        try {
            for (int i = this.order.size() - 1; i >= 0; i--) {
                var prop = this.order.get(i);
                prop.restore(this.before.get(prop));
            }
        } finally {
            discard();
        }
    }
}
