package br.com.wdc.framework.cube;

import java.util.ArrayList;
import java.util.List;

/**
 * What an action waits for with {@link CubeApplication#await}: the answer another action gives, such as the click on
 * an "Are you sure?" dialog. The first {@link #complete} counts; the later ones are ignored.
 */
public final class Answer<T> {

    private final Object lock = new Object();
    private boolean done;
    private T value;
    private List<Runnable> listeners = new ArrayList<>();

    /** Gives the answer; {@code false} when one was already given. */
    public boolean complete(T answer) {
        List<Runnable> toTell;
        synchronized (lock) {
            if (done) {
                return false;
            }
            done = true;
            value = answer;
            toTell = listeners;
            listeners = null;
        }
        for (var listener : toTell) {
            listener.run();
        }
        return true;
    }

    public boolean isDone() {
        synchronized (lock) {
            return done;
        }
    }

    /** The answer given; {@code null} while none is. */
    public T value() {
        synchronized (lock) {
            return value;
        }
    }

    /** Runs {@code listener} once the answer is given: at once when it already is. */
    void whenDone(Runnable listener) {
        synchronized (lock) {
            if (!done) {
                listeners.add(listener);
                return;
            }
        }
        listener.run();
    }
}
