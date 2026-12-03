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
 * props, and what the views show is in props too. While a navigation runs, each prop changed on its thread keeps here
 * the value it had first. Undoing gives each one that value back, and asks for its redraw when that differs from the
 * current one.
 * </p>
 */
final class PropJournal {

    private static final ThreadLocal<PropJournal> CURRENT = new ThreadLocal<>();

    /** By identity: a prop does not override {@code equals}. */
    private final Map<Prop<?>, Object> before = new HashMap<>();
    private final List<Prop<?>> order = new ArrayList<>();

    /** Starts recording on this thread; the journal already recording, when there is one, is kept. */
    static PropJournal open() {
        var journal = CURRENT.get();
        if (journal == null) {
            journal = new PropJournal();
            CURRENT.set(journal);
        }
        return journal;
    }

    /** Called by a prop about to change: the first value it had is kept. */
    static void record(Prop<?> prop, Object value) {
        var journal = CURRENT.get();
        if (journal != null && !journal.before.containsKey(prop)) {
            journal.before.put(prop, value);
            journal.order.add(prop);
        }
    }

    /** Stops recording and forgets what was kept: the navigation went through. */
    void discard() {
        if (CURRENT.get() == this) {
            CURRENT.remove();
        }
        this.before.clear();
        this.order.clear();
    }

    /** Stops recording and gives every prop changed meanwhile its first value back, last changed first. */
    void undo() {
        if (CURRENT.get() == this) {
            CURRENT.remove();
        }
        for (int i = this.order.size() - 1; i >= 0; i--) {
            var prop = this.order.get(i);
            prop.restore(this.before.get(prop));
        }
        this.before.clear();
        this.order.clear();
    }
}
