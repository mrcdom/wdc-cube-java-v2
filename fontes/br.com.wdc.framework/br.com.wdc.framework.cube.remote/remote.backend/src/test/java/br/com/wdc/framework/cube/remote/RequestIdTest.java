package br.com.wdc.framework.cube.remote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/**
 * A request's id is a whole number from 1 to 2^53−1. Anything else is no id: the request is discarded, and the session
 * goes on — a value rounded instead ({@code 1e20} to the largest long) would make every later request a repeat.
 */
public class RequestIdTest {

    @Test
    public void aWholeNumberInRange_isTheId() {
        assertEquals("the first request of a page", Long.valueOf(0), RemoteApplicationSupport.requestIdOf(0.0));
        assertEquals(Long.valueOf(1), RemoteApplicationSupport.requestIdOf(1.0));
        assertEquals(Long.valueOf(42), RemoteApplicationSupport.requestIdOf(42L));
        assertEquals(Long.valueOf(RemoteApplicationSupport.MAX_REQUEST_ID),
                RemoteApplicationSupport.requestIdOf((double) RemoteApplicationSupport.MAX_REQUEST_ID));
    }

    @Test
    public void anythingElse_isNoId() {
        for (Object value : new Object[] { null, -1.0, -0.5, 1.5, 1e20, Double.NaN, Double.POSITIVE_INFINITY,
                (double) (1L << 53), "7", true }) {
            assertNull(String.valueOf(value), RemoteApplicationSupport.requestIdOf(value));
        }
    }
}
