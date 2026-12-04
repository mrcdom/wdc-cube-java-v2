package br.com.wdc.framework.cube.todomvc.support;

import java.util.ArrayList;
import java.util.List;

/**
 * Virtual time with timers: nothing moves until a test calls {@link #advance}, and the timers due meanwhile run on the
 * thread that called it, in the order they are due.
 */
public final class FakeClock {

    private long now;

    private final List<Timer> timers = new ArrayList<>();

    public synchronized long now() {
        return now;
    }

    /** A timer that runs {@code task} every {@code periodMillis}, the first time one period from now. */
    public synchronized Timer every(long periodMillis, Runnable task) {
        var timer = new Timer(now + periodMillis, periodMillis, task);
        timers.add(timer);
        return timer;
    }

    /** Moves the time forward, running each timer as it comes due. */
    public void advance(long millis) {
        long target;
        synchronized (this) {
            target = now + millis;
        }
        while (true) {
            Timer next = null;
            synchronized (this) {
                for (var timer : timers) {
                    if (!timer.cancelled && timer.due <= target && (next == null || timer.due < next.due)) {
                        next = timer;
                    }
                }
                if (next == null) {
                    now = target;
                    return;
                }
                now = next.due;
                next.due += next.period;
            }
            next.task.run();
        }
    }

    /** The timers not cancelled. */
    public synchronized int activeTimers() {
        timers.removeIf(t -> t.cancelled);
        return timers.size();
    }

    public final class Timer {

        private long due;
        private final long period;
        private final Runnable task;
        private volatile boolean cancelled;

        private Timer(long due, long period, Runnable task) {
            this.due = due;
            this.period = period;
            this.task = task;
        }

        public void cancel() {
            cancelled = true;
        }

        public boolean isActive() {
            return !cancelled;
        }
    }
}
