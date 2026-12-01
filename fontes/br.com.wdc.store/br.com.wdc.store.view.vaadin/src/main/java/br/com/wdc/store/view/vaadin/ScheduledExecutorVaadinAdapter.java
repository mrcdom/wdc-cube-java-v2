package br.com.wdc.store.view.vaadin;

import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.UIDetachedException;

import br.com.wdc.framework.commons.concurrent.ScheduledExecutor;
import br.com.wdc.framework.commons.function.Registration;
import br.com.wdc.framework.commons.function.ThrowingRunnable;
import br.com.wdc.framework.commons.log.Log;

/**
 * The one {@link ScheduledExecutor} of the Vaadin host, shared by every page: a task runs in the page that scheduled
 * it. The UI current when the task is scheduled is captured, and the task runs under that UI's lock
 * ({@link UI#access}); a UI that went away in the meantime drops it. A task scheduled outside any UI (at startup, from
 * a background thread) runs directly on the executor's thread.
 */
public class ScheduledExecutorVaadinAdapter implements ScheduledExecutor {

    private static final Log LOG = Log.getLogger(ScheduledExecutorVaadinAdapter.class);

    private final ScheduledExecutorService service;
    private final Supplier<Executor> callerTarget;

    public ScheduledExecutorVaadinAdapter(ScheduledExecutorService service) {
        this(service, ScheduledExecutorVaadinAdapter::currentTarget);
    }

    /** @param callerTarget where a task scheduled now runs, asked on the thread that schedules it */
    ScheduledExecutorVaadinAdapter(ScheduledExecutorService service, Supplier<Executor> callerTarget) {
        this.service = service;
        this.callerTarget = callerTarget;
    }

    /** Where a task scheduled now runs: in the current UI, or directly when there is none. */
    static Executor currentTarget() {
        var ui = UI.getCurrent();
        if (ui == null) {
            return Runnable::run;
        }
        return task -> {
            if (ui.isClosing()) {
                return;
            }
            try {
                ui.access(task::run);
            } catch (UIDetachedException gone) {
                // the page that scheduled it went away: nothing to run it for
            }
        };
    }

    @Override
    public Registration execute(ThrowingRunnable command) {
        var task = this.bind(command);
        var future = this.service.schedule(task, 0, TimeUnit.MILLISECONDS);
        return () -> future.cancel(true);
    }

    @Override
    public Registration schedule(ThrowingRunnable command, Duration delay) {
        var task = this.bind(command);
        var future = this.service.schedule(task, delay.toMillis(), TimeUnit.MILLISECONDS);
        return () -> future.cancel(true);
    }

    @Override
    public Registration scheduleAtFixedRate(ThrowingRunnable command, Duration initialDelay, Duration period) {
        var task = this.bind(command);
        var future = this.service.scheduleAtFixedRate(task, initialDelay.toMillis(), period.toMillis(),
                TimeUnit.MILLISECONDS);
        return () -> future.cancel(true);
    }

    @Override
    public Registration scheduleWithFixedDelay(ThrowingRunnable command, Duration initialDelay, Duration delay) {
        var task = this.bind(command);
        var future = this.service.scheduleWithFixedDelay(task, initialDelay.toMillis(), delay.toMillis(),
                TimeUnit.MILLISECONDS);
        return () -> future.cancel(true);
    }

    /** The command bound to where it runs, captured on the scheduling thread. */
    private Runnable bind(ThrowingRunnable command) {
        var target = this.callerTarget.get();
        return () -> target.execute(() -> {
            try {
                command.run();
            } catch (Exception caught) {
                LOG.error("Running a scheduled task", caught);
            }
        });
    }
}
