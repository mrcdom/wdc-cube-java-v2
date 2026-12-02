package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.math.BigDecimal;

import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExternalResource;

import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.framework.domain.projection.ProjectionValues;
import br.com.wdc.framework.domain.repository.RowCap;
import br.com.wdc.store.domain.purchase.Purchase;
import br.com.wdc.store.domain.purchase.PurchaseRepository;
import br.com.wdc.store.domain.purchaseitem.PurchaseItem;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemCriteria;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemRepository;
import br.com.wdc.store.persistence.impl.StoreDSLContext;
import br.com.wdc.store.persistence.impl.scheme.Tables;
import br.com.wdc.store.scripts.sgbd.DBReset;
import br.com.wdc.store.test.util.ResetDatabaseRule;
import br.com.wdc.store.test.util.TestEnvironment;

/**
 * The row cap holds inside a row too: a collection with no limit that holds more rows than the cap is refused, not cut
 * short, and a limit above the cap is refused. What a collection holds is not judged by the entity it is of: the same
 * entity may be reached again with other objects (an operator, and the operator who changed it), so a collection reached
 * through a 1:1 relation is read like any other, within the cap.
 */
public class CollectionCapTest {

    @ClassRule
    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.LOCAL);

    @Rule
    public ExternalResource resetDb = new ResetDatabaseRule(env);

    private static final ProjectionValues PV = ProjectionValues.INSTANCE;

    /** The purchase gets this many items more than it has. */
    private static void addItems(long purchaseId, int count) {
        var dsl = StoreDSLContext.BEAN.get();
        var insert = dsl.insertInto(Tables.EN_PURCHASEITEM, Tables.EN_PURCHASEITEM.ID, Tables.EN_PURCHASEITEM.PURCHASEID,
                Tables.EN_PURCHASEITEM.PRODUCTID, Tables.EN_PURCHASEITEM.AMOUNT, Tables.EN_PURCHASEITEM.PRICE);
        for (int i = 0; i < count; i++) {
            insert = insert.values(1_000_000L + i, purchaseId, DBReset.WILSON_BALL_ID, 1, BigDecimal.ONE);
        }
        insert.execute();
    }

    private static Purchase withItems(br.com.wdc.framework.domain.projection.ProjectionList<PurchaseItem> items) {
        return new Purchase()
                .withId(PV.i64)
                .withItems(items);
    }

    private static br.com.wdc.framework.domain.projection.ProjectionList<PurchaseItem> items() {
        return PV.singletonList(new PurchaseItem()
                .withId(PV.i64), new PurchaseItemCriteria());
    }

    @Test
    public void aCollectionPastTheCap_withNoLimit_isRefused_notCut() {
        addItems(DBReset.ADMIN_SECOND_PURCHASE_ID, RowCap.MAX_ROWS);

        var refused = assertThrows(InvalidRequestException.class, () -> PurchaseRepository.BEAN.get()
                .fetchById(DBReset.ADMIN_SECOND_PURCHASE_ID, withItems(items())));
        assertTrue(refused.getMessage(), refused.getMessage()
                .contains("more than " + RowCap.MAX_ROWS));

        var sliced = PurchaseRepository.BEAN.get()
                .fetchById(DBReset.ADMIN_SECOND_PURCHASE_ID, withItems(items().withLimit(10)));
        assertEquals("a slice within the cap is read", 10, sliced.items()
                .size());
    }

    @Test
    public void aCollectionWithinTheCap_comesWhole() {
        addItems(DBReset.ADMIN_SECOND_PURCHASE_ID, RowCap.MAX_ROWS - 2); // 2 already there: exactly the cap

        assertEquals(RowCap.MAX_ROWS, PurchaseRepository.BEAN.get()
                .fetchById(DBReset.ADMIN_SECOND_PURCHASE_ID, withItems(items()))
                .items()
                .size());
    }

    @Test
    public void aLimitAboveTheCap_isRefused() {
        assertThrows(InvalidRequestException.class, () -> PurchaseRepository.BEAN.get()
                .fetchById(DBReset.ADMIN_SECOND_PURCHASE_ID, withItems(items().withLimit(RowCap.MAX_ROWS + 1))));
    }

    /** Reached through a 1:1 relation — an item's purchase, and its items — a collection is read within the cap. */
    @Test
    public void aCollectionReachedThroughARelation_isReadWithinTheCap() {
        var projection = new PurchaseItem()
                .withId(PV.i64)
                .withPurchase(new Purchase()
                        .withId(PV.i64)
                        .withItems(items()));

        var item = PurchaseItemRepository.BEAN.get()
                .fetchById(DBReset.ADMIN_SECOND_PURCHASE_ITEM0_ID, projection);
        assertEquals(2, item.purchase()
                .items()
                .size());

        addItems(DBReset.ADMIN_SECOND_PURCHASE_ID, RowCap.MAX_ROWS);
        assertThrows("past the cap there too", InvalidRequestException.class, () -> PurchaseItemRepository.BEAN.get()
                .fetchById(DBReset.ADMIN_SECOND_PURCHASE_ITEM0_ID, projection));
    }

    /** A collection inside a collection — a purchase's items, each with its product — is read as usual. */
    @Test
    public void aCollectionReachedDirectly_isRead() {
        var purchase = PurchaseRepository.BEAN.get()
                .fetchById(DBReset.ADMIN_SECOND_PURCHASE_ID, new Purchase()
                        .withId(PV.i64)
                        .withItems(PV.singletonList(new PurchaseItem()
                                .withId(PV.i64)
                                .withProduct(new br.com.wdc.store.domain.product.Product()
                                        .withId(PV.i64)), new PurchaseItemCriteria())));
        assertEquals(2, purchase.items()
                .size());
    }
}
