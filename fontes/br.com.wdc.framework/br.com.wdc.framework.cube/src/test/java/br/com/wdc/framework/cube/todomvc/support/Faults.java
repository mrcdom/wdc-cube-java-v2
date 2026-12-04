package br.com.wdc.framework.cube.todomvc.support;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** The fault panel: each fault is armed by a test and fires once. */
public final class Faults {

    private final Map<String, Throwable> applyFailures = new HashMap<>();
    private final Set<String> releaseFailures = new HashSet<>();
    private RuntimeException historyFailure;

    /** The next {@code applyParameters} of {@code place} throws {@code failure} at its end, after its work. */
    public synchronized void failApply(String place, Throwable failure) {
        applyFailures.put(place, failure);
    }

    /** The next {@code release()} of {@code place} throws. */
    public synchronized void failRelease(String place) {
        releaseFailures.add(place);
    }

    /** The next history update throws. */
    public synchronized void failHistory(RuntimeException failure) {
        historyFailure = failure;
    }

    public void checkApply(String place) {
        Throwable failure;
        synchronized (this) {
            failure = applyFailures.remove(place);
        }
        if (failure != null) {
            throw Faults.<RuntimeException>sneaky(failure);
        }
    }

    public void checkRelease(String place) {
        boolean fail;
        synchronized (this) {
            fail = releaseFailures.remove(place);
        }
        if (fail) {
            throw new IllegalStateException("release of " + place + " failed");
        }
    }

    public void checkHistory() {
        RuntimeException failure;
        synchronized (this) {
            failure = historyFailure;
            historyFailure = null;
        }
        if (failure != null) {
            throw failure;
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> T sneaky(Throwable failure) throws T {
        throw (T) failure;
    }
}
