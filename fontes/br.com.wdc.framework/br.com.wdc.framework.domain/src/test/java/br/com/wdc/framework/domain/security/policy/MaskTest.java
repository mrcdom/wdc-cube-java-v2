package br.com.wdc.framework.domain.security.policy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

public class MaskTest {

    @Test
    public void keepsTheGivenCharacters() {
        assertEquals("jd**", Mask.keepFirst(2).apply("jdoe"));
        assertEquals("**oe", Mask.keepLast(2).apply("jdoe"));
        assertEquals("jdoe", Mask.keepFirst(10).apply("jdoe"));
        assertEquals("****", Mask.keepLast(0).apply("jdoe"));
    }

    /** A negative count is a mistake in the policy: it fails where it is declared, not on the first row read. */
    @Test
    public void aNegativeCount_failsWhereItIsDeclared() {
        assertThrows(IllegalArgumentException.class, () -> Mask.keepFirst(-1));
        assertThrows(IllegalArgumentException.class, () -> Mask.keepLast(-1));
    }
}
