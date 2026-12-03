package br.com.wdc.framework.cube;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.util.Map;

import org.junit.Test;

/**
 * A form value a remote client sends arrives as a double: one that is not the whole number the action takes — a
 * fraction, a number out of range — is the client's mistake, never a value cut to fit.
 */
public class FormParamTest {

    @Test
    public void aWholeNumber_isRead() {
        assertEquals(Long.valueOf(42), FormParam.asLong("p.id")
                .read(Map.of("p.id", 42.0)));
        assertEquals(Integer.valueOf(3), FormParam.asInteger("p.page")
                .read(Map.of("p.page", 3.0)));
    }

    @Test
    public void aNumberThatIsNotTheWholeOneAsked_isTheClientsMistake() {
        for (Object value : new Object[] { 2.9, 1e30, Double.NaN }) {
            assertThrows(String.valueOf(value), ClientInputException.class, () -> FormParam.asLong("p.id")
                    .read(Map.of("p.id", value)));
        }
        assertThrows(ClientInputException.class, () -> FormParam.asInteger("p.page")
                .read(Map.of("p.page", 4294967297d)));
    }
}
