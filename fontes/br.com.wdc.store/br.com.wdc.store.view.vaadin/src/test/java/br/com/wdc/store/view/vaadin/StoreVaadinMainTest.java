package br.com.wdc.store.view.vaadin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

public class StoreVaadinMainTest {

    @Test
    public void doesNotStartWithoutAJwtSecret() {
        assertThrows(IllegalStateException.class, () -> StoreVaadinMain.requireJwtSecret(null));
        assertThrows(IllegalStateException.class, () -> StoreVaadinMain.requireJwtSecret("  "));
        assertEquals("s3cr3t", StoreVaadinMain.requireJwtSecret("s3cr3t"));
    }
}
