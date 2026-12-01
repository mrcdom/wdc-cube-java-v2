package br.com.wdc.store.test.repository;

import static org.junit.Assert.*;

import java.util.List;

import org.junit.Test;

import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.framework.domain.projection.ProjectionValues;
import br.com.wdc.store.domain.product.Product;
import br.com.wdc.store.domain.purchase.Purchase;
import br.com.wdc.store.domain.purchaseitem.PurchaseItem;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemCriteria;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemRepository;
import br.com.wdc.store.scripts.sgbd.DBReset;

public abstract class AbstractPurchaseItemRepositoryTest {

	protected abstract PurchaseItemRepository repo();

	protected PurchaseItem projectionWithRelations() {
		var pv = ProjectionValues.INSTANCE;
		var prj = new PurchaseItem()
				.withId(pv.i64)
				.withAmount(pv.i32)
				.withPrice(pv.f64)
				.withPurchase(new Purchase()
						.withId(pv.i64))
				.withProduct(new Product()
						.withId(pv.i64));
		return prj;
	}

	// :: fetch

	/** The purchase of an item, asked with its own fields: in-process and through the API alike, not just its key. */
	@Test
	public void fetch_withThePurchasesFields_bringsThem() {
		var pv = ProjectionValues.INSTANCE;
		var items = repo().fetch(new PurchaseItemCriteria()
				.withPurchaseItemId(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID)
				.withProjection(new PurchaseItem()
						.withAmount(pv.i32)
						.withPurchase(new Purchase()
								.withBuyDate(pv.offsetDateTime))));
		assertEquals(1, items.size());
		var purchase = items.getFirst()
				.purchase();
		assertNotNull(purchase);
		assertNotNull(purchase.buyDate());
	}

	@Test
	public void fetchAll_returnsAllSeededItems() {
		List<PurchaseItem> items = repo().fetch(new PurchaseItemCriteria());
		assertEquals(3, items.size());
	}

	@Test
	public void fetchById_returnsCorrectItem() {
		var item = repo().fetchById(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID, projectionWithRelations());
		assertNotNull(item);
		assertNotNull(item.amount());
		assertNotNull(item.price());
		assertNotNull(item.product());
	}

	@Test
	public void fetchById_nonExistent_returnsNull() {
		var item = repo().fetchById(Long.MAX_VALUE, null);
		assertNull(item);
	}

	@Test
	public void fetchWithProjection_onlyRequestedFields() {
		var pv = ProjectionValues.INSTANCE;
		var projection = new PurchaseItem()
				.withId(pv.i64)
				.withAmount(pv.i32)
				.withPrice(pv.f64);

		var item = repo().fetchById(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID, projection);
		assertNotNull(item);
		assertEquals(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID, item.id());
		assertNotNull(item.amount());
		assertNotNull(item.price());
	}

	@Test
	public void fetchByPurchaseId_firstPurchase() {
		var items = repo().fetch(new PurchaseItemCriteria()
				.withPurchaseId(DBReset.ADMIN_FIRST_PURCHASE_ID));
		assertEquals(1, items.size());
		assertEquals(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID, items.get(0).id());
	}

	@Test
	public void fetchByPurchaseId_secondPurchase() {
		var items = repo().fetch(new PurchaseItemCriteria()
				.withPurchaseId(DBReset.ADMIN_SECOND_PURCHASE_ID));
		assertEquals(2, items.size());
	}

	@Test
	public void fetchByUserId() {
		var items = repo().fetch(new PurchaseItemCriteria()
				.withUserId(DBReset.ADMIN_ID));
		assertEquals(3, items.size());
	}

	@Test
	public void fetchByUserId_noResults() {
		var items = repo().fetch(new PurchaseItemCriteria()
				.withUserId(DBReset.JOHN_DOE_ID));
		assertTrue(items.isEmpty());
	}

	@Test
	public void fetchByProductId() {
		var criteria = new PurchaseItemCriteria()
				.withProductId(DBReset.COFFEE_MAKER_ID)
				.withProjection(projectionWithRelations());
		var items = repo().fetch(criteria);
		assertFalse(items.isEmpty());
		for (var item : items) {
			assertEquals(DBReset.COFFEE_MAKER_ID, item.product().id());
		}
	}

	@Test
	public void fetchWithOffsetAndLimit() {
		var items = repo().fetch(new PurchaseItemCriteria()
				.withOrderBy(PurchaseItemCriteria.OrderBy.OLDEST_FIRST), 0, 2);
		assertEquals(2, items.size());
	}

	@Test
	public void fetchWithOrderAscending() {
		var items = repo().fetch(new PurchaseItemCriteria()
				.withOrderBy(PurchaseItemCriteria.OrderBy.OLDEST_FIRST));
		assertEquals(3, items.size());
		for (int i = 1; i < items.size(); i++) {
			assertTrue(items.get(i - 1).id() <= items.get(i).id());
		}
	}

	@Test
	public void fetchWithOrderDescending() {
		var items = repo().fetch(new PurchaseItemCriteria()
				.withOrderBy(PurchaseItemCriteria.OrderBy.NEWEST_FIRST));
		assertEquals(3, items.size());
		for (int i = 1; i < items.size(); i++) {
			assertTrue(items.get(i - 1).id() >= items.get(i).id());
		}
	}

	// :: count

	@Test
	public void countAll_returnsThree() {
		int count = repo().count(new PurchaseItemCriteria());
		assertEquals(3, count);
	}

	@Test
	public void countByPurchaseId() {
		int count = repo().count(new PurchaseItemCriteria()
				.withPurchaseId(DBReset.ADMIN_SECOND_PURCHASE_ID));
		assertEquals(2, count);
	}

	@Test
	public void countByUserId() {
		int count = repo().count(new PurchaseItemCriteria()
				.withUserId(DBReset.ADMIN_ID));
		assertEquals(3, count);
	}

	@Test
	public void countNonExistent_returnsZero() {
		int count = repo().count(new PurchaseItemCriteria()
				.withPurchaseItemId(Long.MAX_VALUE));
		assertEquals(0, count);
	}

	// :: insert

	@Test
	public void insert_newPurchaseItem() {
		var item = new PurchaseItem()
				.withAmount(5)
				.withPurchase(new Purchase()
						.withId(DBReset.ADMIN_FIRST_PURCHASE_ID))
				.withProduct(new Product()
						.withId(DBReset.FLASH_DRIVE_2GB_ID));

		boolean inserted = repo().insert(item);
		assertTrue(inserted);
		assertNotNull(item.id());

		var fetched = repo().fetchById(item.id(), projectionWithRelations());
		assertNotNull(fetched);
		assertEquals(Integer.valueOf(5), fetched.amount());
		assertEquals("the product's price", 16.0, fetched.price(), 0.001);
		assertEquals(DBReset.FLASH_DRIVE_2GB_ID, fetched.product().id());
	}

	// :: update

	@Test
	public void update_existingPurchaseItem_recomputesThePriceFromTheProduct() {
		var original = repo().fetchById(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID, null);
		assertNotNull(original);

		var updated = new PurchaseItem()
				.withId(original.id())
				.withAmount(99)
				.withPrice(999.99)
				.withPurchase(original.purchase())
				.withProduct(original.product());

		boolean result = repo().update(updated, original);
		assertTrue(result);

		var fetched = repo().fetchById(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID, null);
		assertEquals(Integer.valueOf(99), fetched.amount());
		assertEquals("the product's price, not the one sent", 199.99, fetched.price(), 0.001);
	}

	@Test
	public void update_changingTheProduct_takesTheNewProductsPrice() {
		var original = repo().fetchById(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID, projectionWithRelations());

		var updated = new PurchaseItem()
				.withId(original.id())
				.withAmount(original.amount())
				.withPurchase(original.purchase())
				.withProduct(new Product()
						.withId(DBReset.FLASH_DRIVE_2GB_ID));
		assertTrue(repo().update(updated, original));

		var fetched = repo().fetchById(original.id(), projectionWithRelations());
		assertEquals(DBReset.FLASH_DRIVE_2GB_ID, fetched.product().id());
		assertEquals(16.0, fetched.price(), 0.001);
	}

	@Test
	public void update_movingToAnotherPurchase_keepsTheProduct() {
		var original = repo().fetchById(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID, projectionWithRelations());

		var updated = new PurchaseItem()
				.withId(original.id())
				.withAmount(original.amount())
				.withPurchase(new Purchase()
						.withId(DBReset.ADMIN_SECOND_PURCHASE_ID))
				.withProduct(original.product());
		assertTrue(repo().update(updated, original));

		var fetched = repo().fetchById(original.id(), projectionWithRelations());
		assertEquals(DBReset.ADMIN_SECOND_PURCHASE_ID, fetched.purchase().id());
		assertEquals(DBReset.COFFEE_MAKER_ID, fetched.product().id());
	}

	// :: delete

	@Test
	public void update_withoutProjectionNorOldState_writesOnlyTheFieldsWithAValue() {
		var pv = ProjectionValues.INSTANCE;
		var projection = new PurchaseItem()
				.withAmount(pv.i32)
				.withPrice(pv.f64)
				.withProduct(new Product()
						.withId(pv.i64))
				.withPurchase(new Purchase()
						.withId(pv.i64));
		var before = repo().fetchById(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID, projection);

		assertTrue(repo().update(new PurchaseItem()
				.withId(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID)
				.withAmount(3)));

		var after = repo().fetchById(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID, projection);
		assertEquals(3, (int) after.amount());
		assertEquals("the product is kept", before.product()
				.id(), after.product()
						.id());
		assertEquals("the purchase is kept", before.purchase()
				.id(), after.purchase()
						.id());
		assertEquals("the price is kept", before.price(), after.price());
	}

	/** An item's price is its product's: changing the product changes it. */
	@Test
	public void update_toAnotherProduct_takesThatProductsPrice() {
		var pv = ProjectionValues.INSTANCE;
		assertTrue(repo().update(new PurchaseItem()
				.withId(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID)
				.withProduct(new Product()
						.withId(DBReset.WILSON_BALL_ID))));

		var after = repo().fetchById(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID, new PurchaseItem()
				.withPrice(pv.f64)
				.withProduct(new Product()
						.withId(pv.i64)));
		assertEquals(DBReset.WILSON_BALL_ID, after.product()
				.id());
		assertEquals("the Wilson ball's price, not the coffee maker's", 45.30, after.price(), 0.001);
	}

	@Test
	public void deleteWithEmptyCriteria_isRefused() {
		// empty criteria translate to noCondition(): the DELETE would wipe the whole table. The guard refuses it — not
		// a foreign key that happens to stop it
		var refused = assertThrows(InvalidRequestException.class, () -> repo().delete(new PurchaseItemCriteria()));
		assertTrue(refused.getMessage(), refused.getMessage().contains("without"));
		assertEquals(3, repo().count(new PurchaseItemCriteria()));
	}

	@Test
	public void deleteByPurchaseItemId() {
		int deleted = repo().delete(new PurchaseItemCriteria()
				.withPurchaseItemId(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID));
		assertEquals(1, deleted);
		assertEquals(2, repo().count(new PurchaseItemCriteria()));
	}

	@Test
	public void deleteByPurchaseId() {
		int deleted = repo().delete(new PurchaseItemCriteria()
				.withPurchaseId(DBReset.ADMIN_SECOND_PURCHASE_ID));
		assertEquals(2, deleted);
		assertEquals(1, repo().count(new PurchaseItemCriteria()));
	}

	@Test
	public void deleteByUserId_crossEntityExists() {
		int deleted = repo().delete(new PurchaseItemCriteria()
				.withUserId(DBReset.ADMIN_ID));
		assertEquals(3, deleted);
		assertEquals(0, repo().count(new PurchaseItemCriteria()));
	}

	@Test
	public void deleteByUserId_noResults() {
		int deleted = repo().delete(new PurchaseItemCriteria()
				.withUserId(DBReset.JOHN_DOE_ID));
		assertEquals(0, deleted);
		assertEquals(3, repo().count(new PurchaseItemCriteria()));
	}

	@Test
	public void deleteNonExistent_returnsZero() {
		int deleted = repo().delete(new PurchaseItemCriteria()
				.withPurchaseItemId(Long.MAX_VALUE));
		assertEquals(0, deleted);
	}

	// :: Fields that are not the key

	@Test
	public void filterByAmount() {
		// Every seed item has amount 1: the pair below shows the filter on both sides of the cutoff,
		// which is what tells "filtered" apart from "returned everything".
		var all = repo().fetch(new PurchaseItemCriteria().amount().ge(1));
		var none = repo().fetch(new PurchaseItemCriteria().amount().ge(2));

		assertEquals(3, all.size());
		assertEquals(0, none.size());
	}

	@Test
	public void filterByPrice_range() {
		var items = repo().fetch(new PurchaseItemCriteria().price().between(2.0, 50.0));

		for (var item : items) {
			assertTrue("price outside the range: " + item.price(), item.price() >= 2.0 && item.price() <= 50.0);
		}
	}

	@Test
	public void filterByPrice_and_amount_combineWithAnd() {
		var criteria = new PurchaseItemCriteria();
		criteria.price().gt(1.0);
		criteria.amount().eq(1);

		for (var item : repo().fetch(criteria)) {
			assertTrue(item.price() > 1.0);
			assertEquals(Integer.valueOf(1), item.amount());
		}
	}
}
