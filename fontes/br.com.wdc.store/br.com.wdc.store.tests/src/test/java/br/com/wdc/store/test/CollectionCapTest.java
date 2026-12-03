package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExternalResource;

import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.framework.domain.projection.ProjectionList;
import br.com.wdc.framework.domain.projection.ProjectionValues;
import br.com.wdc.store.domain.product.Product;
import br.com.wdc.store.domain.purchase.Purchase;
import br.com.wdc.store.domain.purchase.PurchaseRepository;
import br.com.wdc.store.domain.purchaseitem.PurchaseItem;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemCriteria;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemRepository;
import br.com.wdc.store.domain.user.User;
import br.com.wdc.store.scripts.sgbd.DBReset;
import br.com.wdc.store.test.util.ResetDatabaseRule;
import br.com.wdc.store.test.util.TestEnvironment;

/**
 * What a projection may ask of the Store's purchases is the repositories' to say, before any query is built: the items
 * of a purchase are asked with a limit, of at most {@link PurchaseRepository#MAX_ITEMS}; and an item's purchase with
 * its items, or a purchase's items with their purchase's items again, are refused — each of N items would carry all N.
 */
public class CollectionCapTest {

    @ClassRule
    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.LOCAL);

    @Rule
    public ExternalResource resetDb = new ResetDatabaseRule(env);

    private static final ProjectionValues PV = ProjectionValues.INSTANCE;

    private static Purchase withItems(ProjectionList<PurchaseItem> items) {
        return new Purchase()
                .withId(PV.i64)
                .withItems(items);
    }

    private static ProjectionList<PurchaseItem> items() {
        return PV.singletonList(new PurchaseItem()
                .withId(PV.i64), new PurchaseItemCriteria());
    }

    private static Purchase purchase(Purchase projection) {
        return PurchaseRepository.BEAN.get()
                .fetchById(DBReset.ADMIN_SECOND_PURCHASE_ID, projection);
    }

    @Test
    public void theItemsOfAPurchase_areAskedWithALimit() {
        var refused = assertThrows(InvalidRequestException.class, () -> purchase(withItems(items())));
        assertTrue(refused.getMessage(), refused.getMessage()
                .contains("must be asked with a limit"));

        // a plain list, which cannot say a limit, is refused the same
        assertThrows(InvalidRequestException.class, () -> purchase(new Purchase()
                .withId(PV.i64)
                .withItems(java.util.List.of(new PurchaseItem()
                        .withId(PV.i64)))));

        assertEquals(2, purchase(withItems(items().withLimit(PurchaseRepository.MAX_ITEMS))).items()
                .size());
        assertEquals("a slice", 1, purchase(withItems(items().withLimit(1))).items()
                .size());
    }

    @Test
    public void aLimitAboveTheMost_isRefused() {
        var refused = assertThrows(InvalidRequestException.class,
                () -> purchase(withItems(items().withLimit(PurchaseRepository.MAX_ITEMS + 1))));
        assertTrue(refused.getMessage(), refused.getMessage()
                .contains("at most " + PurchaseRepository.MAX_ITEMS));
    }

    /** A purchase asked without its items needs no limit: nothing is asked of the collection. */
    @Test
    public void aPurchaseWithoutItsItems_needsNoLimit() {
        assertEquals(DBReset.ADMIN_SECOND_PURCHASE_ID, purchase(new Purchase()
                .withId(PV.i64)).id());
    }

    /** From the items: an item's purchase does not bring its items — the way back of the purchase's items. */
    @Test
    public void anItemsPurchase_withItsItems_isRefusedByTheRepositoryOfItems() {
        var projection = new PurchaseItem()
                .withId(PV.i64)
                .withPurchase(withItems(items().withLimit(10)));

        var refused = assertThrows(InvalidRequestException.class, () -> PurchaseItemRepository.BEAN.get()
                .fetchById(DBReset.ADMIN_SECOND_PURCHASE_ITEM0_ID, projection));
        assertTrue(refused.getMessage(), refused.getMessage()
                .contains("does not bring"));
    }

    /** From the purchases: the items of a purchase do not bring its items again — the same turn, one level down. */
    @Test
    public void aPurchasesItems_withTheirPurchasesItems_isRefusedByTheRepositoryOfPurchases() {
        var projection = withItems(PV.singletonList(new PurchaseItem()
                .withId(PV.i64)
                .withPurchase(withItems(items().withLimit(10))), new PurchaseItemCriteria())
                .withLimit(10));

        assertThrows(InvalidRequestException.class, () -> purchase(projection));
    }

    /** What the repositories do not refuse is read: a purchase's items with their products, an item's purchase and its user. */
    @Test
    public void whatNoRepositoryRefuses_isRead() {
        var bought = purchase(withItems(PV.singletonList(new PurchaseItem()
                .withId(PV.i64)
                .withProduct(new Product()
                        .withId(PV.i64)), new PurchaseItemCriteria())
                .withLimit(10)));
        assertEquals(2, bought.items()
                .size());

        var item = PurchaseItemRepository.BEAN.get()
                .fetchById(DBReset.ADMIN_SECOND_PURCHASE_ITEM0_ID, new PurchaseItem()
                        .withId(PV.i64)
                        .withPurchase(new Purchase()
                                .withId(PV.i64)
                                .withUser(new User()
                                        .withId(PV.i64))));
        assertEquals(DBReset.ADMIN_ID, item.purchase()
                .user()
                .id());
    }
}
