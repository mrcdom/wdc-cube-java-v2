package br.com.wdc.store.view.swt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.time.Duration;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Test;

public class ScheduledExecutorSwtAdapterTest {

    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();

    /** The presenter thread, run by hand: the tasks wait here until the test runs them. */
    private final ConcurrentLinkedQueue<Runnable> dispatched = new ConcurrentLinkedQueue<>();

    private final ScheduledExecutorSwtAdapter adapter = new ScheduledExecutorSwtAdapter(this.timer,
            this.dispatched::add);

    @After
    public void tearDown() {
        this.timer.shutdownNow();
    }

    private void awaitDispatched(int count) throws InterruptedException {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (this.dispatched.size() < count && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertTrue("dispatched " + this.dispatched.size() + " of " + count, this.dispatched.size() >= count);
    }

    @Test
    public void runsTheTaskThroughTheDispatcherNotOnTheTimer() throws InterruptedException {
        var ran = new AtomicInteger();
        this.adapter.schedule(ran::incrementAndGet, Duration.ofMillis(1));
        awaitDispatched(1);
        assertEquals(0, ran.get());

        this.dispatched.poll().run();
        assertEquals(1, ran.get());
    }

    @Test
    public void aTaskCancelledAfterItWasDispatchedDoesNotRun() throws InterruptedException {
        var ran = new AtomicInteger();
        var registration = this.adapter.execute(ran::incrementAndGet);
        awaitDispatched(1);

        registration.remove();
        this.dispatched.poll().run();
        assertEquals(0, ran.get());
    }

    @Test
    public void aCancelledRepeatingTaskStops() throws InterruptedException {
        var ran = new AtomicInteger();
        var registration = this.adapter.scheduleAtFixedRate(ran::incrementAndGet, Duration.ZERO,
                Duration.ofMillis(1));
        awaitDispatched(2);
        this.dispatched.poll().run();
        assertEquals(1, ran.get());

        registration.remove();
        Thread.sleep(20);
        this.dispatched.forEach(Runnable::run);
        assertEquals(1, ran.get());
    }
}
