package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;

import java.util.List;

import org.junit.Test;

import br.com.wdc.store.persistence.impl.repository.ProductRepositoryImpl;
import br.com.wdc.store.persistence.impl.repository.PurchaseItemRepositoryImpl;
import br.com.wdc.store.persistence.impl.repository.PurchaseRepositoryImpl;
import br.com.wdc.store.persistence.impl.repository.UserRepositoryImpl;
import br.com.wdc.store.persistence.impl.scheme.Tables;

/**
 * With no order asked for, rows come by key — on every database, at the top and inside a collection: a slice of rows in
 * no order is no page, and PostgreSQL changes the order of rows it does not sort when one is updated.
 */
public class DefaultOrderingTest {

    @Test
    public void withNoOrderAskedFor_theRowsComeByKey() {
        assertEquals(List.of(Tables.EN_PRODUCT.ID.asc()), ProductRepositoryImpl.orderingOf(Tables.EN_PRODUCT, null));
        assertEquals(List.of(Tables.EN_USER.ID.asc()), UserRepositoryImpl.orderingOf(Tables.EN_USER, null));
        assertEquals(List.of(Tables.EN_PURCHASE.ID.asc()), PurchaseRepositoryImpl.orderingOf(Tables.EN_PURCHASE, null));
        assertEquals(List.of(Tables.EN_PURCHASEITEM.ID.asc()),
                PurchaseItemRepositoryImpl.orderingOf(Tables.EN_PURCHASEITEM, null));
    }
}
