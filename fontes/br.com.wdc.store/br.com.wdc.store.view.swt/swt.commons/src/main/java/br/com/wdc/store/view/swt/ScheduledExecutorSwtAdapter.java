package br.com.wdc.store.view.swt;

import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import br.com.wdc.framework.commons.concurrent.ScheduledExecutor;
import br.com.wdc.framework.commons.function.Registration;
import br.com.wdc.framework.commons.function.ThrowingRunnable;

/**
 * Times the tasks on a {@link ScheduledExecutorService} and runs each one through the {@code dispatcher}: the
 * application's presenter thread, under the lock every presenter entry point takes, since the tasks touch presenters
 * (the cart clearing its error after a delay).
 * <p>
 * A task cancelled after it was handed to the dispatcher, but before it ran, does not run: the dispatched task checks
 * its registration when its turn comes. A presenter that cancels it does so under the same lock, so the check sees it.
 */
public class ScheduledExecutorSwtAdapter implements ScheduledExecutor {

    private final ScheduledExecutorService service;
    private final Executor dispatcher;

    public ScheduledExecutorSwtAdapter(ScheduledExecutorService service, Executor dispatcher) {
        this.service = service;
        this.dispatcher = dispatcher;
    }

    @Override
    public Registration execute(ThrowingRunnable command) {
        return this.timed(command, dispatch -> this.service.schedule(dispatch, 0, TimeUnit.MILLISECONDS));
    }

    @Override
    public Registration schedule(ThrowingRunnable command, Duration delay) {
        return this.timed(command,
                dispatch -> this.service.schedule(dispatch, delay.toMillis(), TimeUnit.MILLISECONDS));
    }

    @Override
    public Registration scheduleAtFixedRate(ThrowingRunnable command, Duration initialDelay, Duration period) {
        return this.timed(command, dispatch -> this.service.scheduleAtFixedRate(dispatch, initialDelay.toMillis(),
                period.toMillis(), TimeUnit.MILLISECONDS));
    }

    @Override
    public Registration scheduleWithFixedDelay(ThrowingRunnable command, Duration initialDelay, Duration delay) {
        return this.timed(command, dispatch -> this.service.scheduleWithFixedDelay(dispatch, initialDelay.toMillis(),
                delay.toMillis(), TimeUnit.MILLISECONDS));
    }

    private Registration timed(ThrowingRunnable command, Function<Runnable, Future<?>> timer) {
        var cancelled = new AtomicBoolean();
        Runnable task = () -> {
            if (!cancelled.get()) {
                command.run();
            }
        };
        var future = timer.apply(() -> this.dispatcher.execute(task));
        return () -> {
            cancelled.set(true);
            future.cancel(false);
        };
    }
}
