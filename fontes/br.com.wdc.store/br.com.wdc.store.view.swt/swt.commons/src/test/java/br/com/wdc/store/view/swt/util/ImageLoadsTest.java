package br.com.wdc.store.view.swt.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

public class ImageLoadsTest {

    /** The product images: bytes per id; an id missing here has no image, one mapped to an exception fails. */
    private final Map<Long, Object> stored = new HashMap<>();
    private final Map<Long, AtomicInteger> reads = new HashMap<>();
    private final Queue<Runnable> background = new ArrayDeque<>();
    private final Queue<Runnable> ui = new ArrayDeque<>();
    private final List<String> disposed = new ArrayList<>();

    private final ImageLoads<String> loads = new ImageLoads<>(
            this::fetch,
            bytes -> {
                if (bytes[0] == 0) {
                    throw new IllegalArgumentException("unreadable");
                }
                return new String(bytes);
            },
            this.disposed::add,
            this.background::add,
            this.ui::add);

    private byte[] fetch(long productId) {
        this.reads.computeIfAbsent(productId, id -> new AtomicInteger()).incrementAndGet();
        var value = this.stored.get(productId);
        if (value instanceof RuntimeException failure) {
            throw failure;
        }
        return (byte[]) value;
    }

    private int readsOf(long productId) {
        var count = this.reads.get(productId);
        return count != null ? count.get() : 0;
    }

    private void runAll() {
        while (!this.background.isEmpty() || !this.ui.isEmpty()) {
            while (!this.background.isEmpty()) {
                this.background.poll().run();
            }
            while (!this.ui.isEmpty()) {
                this.ui.poll().run();
            }
        }
    }

    @Test
    public void readsAwayFromTheAskAndTellsWhoWaitedOnce() {
        this.stored.put(1L, "one".getBytes());
        var told = new AtomicInteger();
        Runnable redraw = told::incrementAndGet;

        assertNull(this.loads.get(1, redraw));
        assertNull(this.loads.get(1, redraw));
        assertEquals(0, readsOf(1));

        runAll();
        assertEquals(1, told.get());
        assertEquals("one", this.loads.get(1, redraw));
        assertEquals(1, readsOf(1));
    }

    @Test
    public void aProductWithNoImageIsReadOnce() {
        assertNull(this.loads.get(2, null));
        runAll();
        assertNull(this.loads.get(2, null));
        assertNull(this.loads.get(2, null));
        runAll();
        assertEquals(1, readsOf(2));
    }

    @Test
    public void aFailedReadOrDecodingShowsThePlaceholderAndIsNotRetried() {
        this.stored.put(3L, new IllegalStateException("product deleted"));
        this.stored.put(4L, new byte[] { 0 });
        assertNull(this.loads.get(3, null));
        assertNull(this.loads.get(4, null));
        runAll();
        assertNull(this.loads.get(3, null));
        assertNull(this.loads.get(4, null));
        runAll();
        assertEquals(1, readsOf(3));
        assertEquals(1, readsOf(4));
    }

    @Test
    public void evictionDisposesTheImageAndReadsItAgain() {
        this.stored.put(5L, "old".getBytes());
        this.loads.get(5, null);
        runAll();
        assertEquals("old", this.loads.get(5, null));

        this.stored.put(5L, "new".getBytes());
        this.loads.evict(5);
        runAll();
        assertEquals(List.of("old"), this.disposed);
        assertNull(this.loads.get(5, null));
        runAll();
        assertEquals("new", this.loads.get(5, null));
        assertEquals(2, readsOf(5));
    }

    @Test
    public void evictionDropsTheNoImageMarkerToo() {
        this.loads.get(6, null);
        runAll();
        this.stored.put(6L, "six".getBytes());
        this.loads.evict(6);
        runAll();
        this.loads.get(6, null);
        runAll();
        assertEquals("six", this.loads.get(6, null));
    }

    @Test
    public void aReadEvictedWhileUnderWayIsDiscarded() {
        this.stored.put(7L, "old".getBytes());
        this.loads.get(7, null);
        // The image changes while the old one is read: the eviction reaches the UI thread first
        this.stored.put(7L, "new".getBytes());
        this.loads.evict(7);
        this.ui.poll().run();
        this.stored.put(7L, "old".getBytes());
        this.background.poll().run();
        this.stored.put(7L, "new".getBytes());
        runAll();
        assertEquals(List.of(), this.disposed);
        assertNull(this.loads.get(7, null));
        runAll();
        assertEquals("new", this.loads.get(7, null));
    }

    @Test
    public void clearAndDisposeAllDisposeEveryImage() {
        this.stored.put(8L, "eight".getBytes());
        this.stored.put(9L, "nine".getBytes());
        this.loads.get(8, null);
        this.loads.get(9, null);
        runAll();
        this.loads.clear();
        runAll();
        assertEquals(2, this.disposed.size());

        this.loads.get(8, null);
        runAll();
        this.loads.disposeAll();
        assertEquals(3, this.disposed.size());
    }
}
