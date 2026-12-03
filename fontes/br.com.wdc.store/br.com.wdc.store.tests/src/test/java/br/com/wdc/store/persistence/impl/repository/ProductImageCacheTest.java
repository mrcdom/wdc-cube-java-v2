package br.com.wdc.store.persistence.impl.repository;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.After;
import org.junit.Test;

/**
 * An image read before a change is not kept after it: the read may have seen the old one. Past its size, the image
 * least recently used goes.
 */
public class ProductImageCacheTest {

    @After
    public void clear() {
        ProductImageCache.clear();
    }

    @Test
    public void aReadThatADropOvertook_isNotKept() {
        var generation = ProductImageCache.generation();
        ProductImageCache.evict(7L); // the image changed while it was being read
        ProductImageCache.put(7L, new byte[] { 1 }, generation);
        assertNull(ProductImageCache.get(7L));
    }

    @Test
    public void aReadWithNoDropMeanwhile_isKept() {
        var generation = ProductImageCache.generation();
        ProductImageCache.put(7L, new byte[] { 1 }, generation);
        assertArrayEquals(new byte[] { 1 }, ProductImageCache.get(7L));
    }

    @Test
    public void aChangeHere_orEverywhere_overtakesTheReadsUnderWay() {
        var before = ProductImageCache.generation();
        ProductImageCache.changed(8L);
        ProductImageCache.put(8L, new byte[] { 2 }, before);
        assertNull(ProductImageCache.get(8L));

        var again = ProductImageCache.generation();
        ProductImageCache.changedAll();
        ProductImageCache.put(9L, new byte[] { 3 }, again);
        assertNull(ProductImageCache.get(9L));
    }

    @Test
    public void pastItsSize_theLeastRecentlyUsedGoes() {
        var generation = ProductImageCache.generation();
        for (long id = 1; id <= ProductImageCache.MAX_SIZE; id++) {
            ProductImageCache.put(id, new byte[] { 1 }, generation);
        }
        ProductImageCache.get(1L); // used again: now the least recently used is 2
        ProductImageCache.put(1_000L, new byte[] { 2 }, generation);
        assertNotNull(ProductImageCache.get(1_000L));
        assertNotNull(ProductImageCache.get(1L));
        assertNull(ProductImageCache.get(2L));
    }
}
