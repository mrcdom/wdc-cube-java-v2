package br.com.wdc.store.view.vaadin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.After;
import org.junit.Test;

import com.vaadin.flow.component.UI;

public class ScheduledExecutorVaadinAdapterTest {

    private final ScheduledExecutorService service = Executors.newSingleThreadScheduledExecutor();

    @After
    public void tearDown() {
        this.service.shutdownNow();
        UI.setCurrent(null);
    }

    /** A page's lock: records which page each task ran in. */
    private static Executor page(String name, List<String> ranIn) {
        return task -> {
            ranIn.add(name);
            task.run();
        };
    }

    @Test
    public void aTaskRunsInThePageThatScheduledIt() throws Exception {
        var ranIn = Collections.synchronizedList(new ArrayList<String>());
        var current = new AtomicReference<Executor>(page("first", ranIn));
        var adapter = new ScheduledExecutorVaadinAdapter(this.service, current::get);

        var done = new CountDownLatch(1);
        adapter.schedule(done::countDown, Duration.ofMillis(50));
        // another page becomes current before the task runs
        current.set(page("second", ranIn));

        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertEquals(List.of("first"), ranIn);
    }

    @Test
    public void aTaskScheduledOutsideAnyPageRunsDirectly() throws Exception {
        UI.setCurrent(null);
        var adapter = new ScheduledExecutorVaadinAdapter(this.service);

        var thread = new AtomicReference<Thread>();
        var done = new CountDownLatch(1);
        adapter.execute(() -> {
            thread.set(Thread.currentThread());
            done.countDown();
        });

        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertNotSame(Thread.currentThread(), thread.get());
    }

    @Test
    public void aTaskOfAPageThatWentAwayIsDropped() throws Exception {
        // a UI with no session: its page is gone
        UI.setCurrent(new UI());
        var adapter = new ScheduledExecutorVaadinAdapter(this.service);
        var ran = new AtomicBoolean();
        adapter.execute(() -> ran.set(true));
        UI.setCurrent(null);

        var after = new CountDownLatch(1);
        adapter.execute(after::countDown);

        assertTrue(after.await(5, TimeUnit.SECONDS));
        assertFalse(ran.get());
    }

    @Test
    public void aFailingTaskDoesNotStopItsRepetition() throws Exception {
        var adapter = new ScheduledExecutorVaadinAdapter(this.service, () -> Runnable::run);
        var runs = new CountDownLatch(3);
        var registration = adapter.scheduleAtFixedRate(() -> {
            runs.countDown();
            throw new IllegalStateException("on purpose");
        }, Duration.ZERO, Duration.ofMillis(10));

        assertTrue(runs.await(5, TimeUnit.SECONDS));
        registration.remove();
    }
}
