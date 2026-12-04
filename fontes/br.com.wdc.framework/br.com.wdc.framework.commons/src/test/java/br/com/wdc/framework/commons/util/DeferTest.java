package br.com.wdc.framework.commons.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

public class DeferTest {

    @Test
    public void runsTheActionsInReverseOrder() {
        var ran = new ArrayList<String>();
        try (var defer = new Defer()) {
            defer.push(() -> ran.add("first"));
            defer.push(() -> ran.add("second"));
        }
        assertEquals(List.of("second", "first"), ran);
    }

    @Test
    public void anActionThatFailsDoesNotStopTheOthers() {
        var ran = new ArrayList<String>();
        var first = new IllegalStateException("first");
        var second = new IllegalArgumentException("second");
        try (var defer = new Defer()) {
            defer.push(() -> ran.add("a"));
            defer.push(() -> {
                throw second;
            });
            defer.push(() -> ran.add("b"));
            defer.push(() -> {
                throw first;
            });
            defer.run();
            fail("expected the first failure");
        } catch (IllegalStateException caught) {
            assertSame(first, caught);
            assertEquals(1, caught.getSuppressed().length);
            assertSame(second, caught.getSuppressed()[0]);
        }
        assertEquals(List.of("b", "a"), ran);
    }

    @Test
    public void anErrorDoesNotStopTheOthersEither() {
        var ran = new ArrayList<String>();
        try (var defer = new Defer()) {
            defer.push(() -> ran.add("a"));
            defer.push(() -> {
                throw new AssertionError("boom");
            });
            defer.run();
            fail("expected the error");
        } catch (AssertionError expected) {
            // thrown after the others ran
        }
        assertEquals(List.of("a"), ran);
    }

    @Test
    public void anAbsorbedDefer_runsFirst_inItsOwnOrder_andIsLeftEmpty() {
        var ran = new ArrayList<String>();
        try (var service = new Defer(); var started = new Defer()) {
            service.push(() -> ran.add("service"));
            started.push(() -> ran.add("first started"));
            started.push(() -> ran.add("second started"));
            service.absorb(started);
            started.run();
            assertEquals(List.of(), ran);
            service.run();
            assertEquals(List.of("second started", "first started", "service"), ran);
        }
    }

    @Test
    public void runsEachActionOnce() {
        var ran = new ArrayList<String>();
        try (var defer = new Defer()) {
            defer.push(() -> ran.add("a"));
            defer.run();
            defer.run();
        }
        assertEquals(List.of("a"), ran);
    }
}
