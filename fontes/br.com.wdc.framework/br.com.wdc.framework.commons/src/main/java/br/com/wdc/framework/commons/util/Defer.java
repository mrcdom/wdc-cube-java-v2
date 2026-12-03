package br.com.wdc.framework.commons.util;

import java.util.ArrayDeque;
import java.util.Deque;

import br.com.wdc.framework.commons.function.ThrowingRunnable;

/**
 * Actions to run at the end, last pushed first. Every action runs, even after one fails: the first failure is thrown
 * once all have run, with the later ones suppressed in it. Each action runs once.
 */
public class Defer implements AutoCloseable {

    private final Deque<ThrowingRunnable> actions = new ArrayDeque<>();

    public void push(ThrowingRunnable action) {
        synchronized (this.actions) {
            this.actions.push(action);
        }
    }

    @Override
    public void close() {
        this.run();
    }

    public void run() {
        Throwable first = null;
        for (var action = this.pop(); action != null; action = this.pop()) {
            try {
                action.runThrows();
            } catch (Throwable caught) {
                if (first == null) {
                    first = caught;
                } else {
                    first.addSuppressed(caught);
                }
            }
        }
        if (first instanceof Error error) {
            throw error;
        }
        if (first != null) {
            throw Rethrow.asRuntimeException(first);
        }
    }

    /**
     * Takes over the actions of {@code other}, which is left empty: they run here, before the ones this already had, in
     * the order they would have run there. A method that starts resources pushes their clean-up to a defer of its own,
     * so that a failure midway undoes what it started; once all started, the service's defer absorbs it.
     */
    public void absorb(Defer other) {
        ThrowingRunnable[] taken;
        synchronized (other.actions) {
            taken = other.actions.toArray(new ThrowingRunnable[0]);
            other.actions.clear();
        }
        synchronized (this.actions) {
            for (int i = taken.length - 1; i >= 0; i--) {
                this.actions.push(taken[i]);
            }
        }
    }

    private ThrowingRunnable pop() {
        synchronized (this.actions) {
            return this.actions.poll();
        }
    }

}
