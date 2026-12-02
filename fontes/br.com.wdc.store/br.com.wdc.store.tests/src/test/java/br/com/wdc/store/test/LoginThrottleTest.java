package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExternalResource;

import br.com.wdc.framework.domain.exception.TooManyRequestsException;
import br.com.wdc.store.persistence.impl.security.LoginThrottle;
import br.com.wdc.store.test.util.MutableClock;
import br.com.wdc.store.test.util.ResetDatabaseRule;
import br.com.wdc.store.test.util.TestEnvironment;

/**
 * The per-account wait after failed sign-ins, kept in {@code EN_LOGIN_FAILURE}: each attempt counts as a failure until
 * it succeeds.
 */
public class LoginThrottleTest {

    @ClassRule
    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.LOCAL);

    @Rule
    public ExternalResource resetDb = new ResetDatabaseRule(env);

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-26T12:00:00Z"));
    private final LoginThrottle throttle = new LoginThrottle(5, Duration.ofSeconds(30), Duration.ofMinutes(15),
            Duration.ofHours(1), clock);

    @Test
    public void fiveFailuresAreFree_thenTheWaitDoubles_upToTheCap() {
        fail("jdoe", 6); // five free, and the sixth is let through and counted

        assertEquals(30, waitOf("jdoe"));
        clock.advance(Duration.ofSeconds(30));
        fail("jdoe", 1);
        assertEquals(60, waitOf("jdoe"));
        clock.advance(Duration.ofSeconds(60));
        fail("jdoe", 1);
        assertEquals(120, waitOf("jdoe"));

        for (int i = 0; i < 10; i++) {
            clock.advance(Duration.ofMinutes(15));
            fail("jdoe", 1);
        }
        assertEquals("never more than the cap", 15 * 60, waitOf("jdoe"));
    }

    @Test
    public void aSuccessClearsTheCount() {
        fail("jdoe", 6);
        clock.advance(Duration.ofSeconds(30));
        throttle.attempt("jdoe");
        throttle.succeeded("jdoe");

        fail("jdoe", 5);
        throttle.attempt("jdoe");
    }

    @Test
    public void oldFailuresAreForgotten() {
        fail("jdoe", 6);
        clock.advance(Duration.ofHours(1)
                .plusSeconds(1));

        // the count starts over
        fail("jdoe", 6);
        assertEquals(30, waitOf("jdoe"));

        clock.advance(Duration.ofHours(2));
        throttle.evictExpired();
        fail("jdoe", 6);
        assertEquals(30, waitOf("jdoe"));
    }

    @Test
    public void theAccountIsTheLogin_whateverTheCase_andOthersAreNotAffected() {
        fail("JDoe ", 6);
        assertEquals(30, waitOf("jdoe"));
        throttle.attempt("jroe");

        // a name longer than the column is kept by its hash
        var longName = "x".repeat(300);
        fail(longName, 6);
        assertEquals(30, waitOf(longName));
    }

    /**
     * Attempts that come together are counted one after the other: past the free ones, only one is let through — not
     * every one that checked the wait before any failure was counted.
     */
    @Test
    public void attemptsThatComeTogether_areCountedOneAfterTheOther() throws Exception {
        fail("jdoe", 5);

        var passed = new AtomicInteger();
        var refused = new AtomicInteger();
        var start = new CountDownLatch(1);
        var tasks = new ArrayList<java.util.concurrent.Future<?>>();
        try (var pool = Executors.newFixedThreadPool(10)) {
            for (int i = 0; i < 10; i++) {
                tasks.add(pool.submit(() -> {
                    start.await();
                    try {
                        throttle.attempt("jdoe");
                        passed.incrementAndGet();
                    } catch (TooManyRequestsException waits) {
                        refused.incrementAndGet();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (var task : tasks) {
                task.get();
            }
        }

        assertEquals("one guess past the free ones", 1, passed.get());
        assertEquals(9, refused.get());
    }

    private void fail(String userName, int times) {
        for (int i = 0; i < times; i++) {
            throttle.attempt(userName); // never followed by a success
        }
    }

    private long waitOf(String userName) {
        return assertThrows(TooManyRequestsException.class, () -> throttle.attempt(userName)).retryAfterSeconds();
    }
}
