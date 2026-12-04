package br.com.wdc.framework.cube.todomvc.support;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * A call held on the way: the caller stops in {@link #pass} until the test {@link #open opens} the gate. That is how a
 * test makes a service call slow without depending on real time.
 */
public final class Gate {

    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch opened = new CountDownLatch(1);

    /** Called by the service: tells the test the call arrived, then waits for it to open. */
    void pass() {
        entered.countDown();
        try {
            if (!opened.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("the gate was never opened");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Waits until the call arrived at the gate. */
    public void awaitEntered() {
        try {
            if (!entered.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("the call never reached the gate");
            }
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    public void open() {
        opened.countDown();
    }
}
