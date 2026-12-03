package br.com.wdc.store.test.repository;

import static org.junit.Assert.*;

import java.time.OffsetDateTime;
import java.util.List;

import org.junit.Test;

import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.framework.domain.projection.ProjectionList;
import br.com.wdc.framework.domain.projection.ProjectionValues;
import br.com.wdc.store.domain.product.Product;
import br.com.wdc.store.domain.purchase.Purchase;
import br.com.wdc.store.domain.purchase.PurchaseCriteria;
import br.com.wdc.store.domain.purchase.PurchaseRepository;
import br.com.wdc.store.domain.purchaseitem.PurchaseItem;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemCriteria;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemRepository;
import br.com.wdc.store.domain.user.User;
import br.com.wdc.store.scripts.sgbd.DBReset;

public abstract class AbstractPurchaseRepositoryTest {

	protected abstract PurchaseRepository repo();

	protected abstract PurchaseItemRepository purchaseItemRepo();

	private Purchase purchaseProjectionWithUser() {
		var pv = ProjectionValues.INSTANCE;
		var prj = new Purchase()
				.withId(pv.i64)
				.withBuyDate(pv.offsetDateTime)
				.withUser(new User()
						.withId(pv.i64));
		return prj;
	}

	// :: fetch

	@Test
	public void fetchAll_returnsSeededPurchases() {
		List<Purchase> purchases = repo().fetch(new PurchaseCriteria());
		assertEquals(2, purchases.size());
	}

	@Test
	public void fetchByProduct_returnsThePurchasesThatContainIt() {
		var criteria = new PurchaseCriteria()
				.withProductId(DBReset.WILSON_BALL_ID);
		var purchases = repo().fetch(criteria);
		assertEquals(1, purchases.size());
		assertEquals(DBReset.ADMIN_SECOND_PURCHASE_ID, purchases.getFirst().id());
		assertEquals(1, repo().count(criteria));
		assertEquals(1, repo().fetchPage(criteria, 0, 10).items().size());
	}

	@Test
	public void fetchPage_ofNoRows_isRefused() {
		// a page of 0 rows would be the whole table, and a negative page a negative offset
		assertThrows(InvalidRequestException.class, () -> repo().fetchPage(new PurchaseCriteria(), 0, 0));
		assertThrows(InvalidRequestException.class, () -> repo().fetchPage(new PurchaseCriteria(), -1, 10));
	}

	@Test
	public void fetchById_returnsCorrectPurchase() {
		var purchase = repo().fetchById(DBReset.ADMIN_FIRST_PURCHASE_ID, purchaseProjectionWithUser());
		assertNotNull(purchase);
		assertNotNull(purchase.buyDate());
		assertNotNull(purchase.user());
		assertEquals(DBReset.ADMIN_ID, purchase.user().id());
	}

	@Test
	public void fetchById_nonExistent_returnsNull() {
		var purchase = repo().fetchById(Long.MAX_VALUE, null);
		assertNull(purchase);
	}

	@Test
	public void fetchWithProjection_onlyRequestedFields() {
		var pv = ProjectionValues.INSTANCE;
		var projection = new Purchase()
				.withId(pv.i64)
				.withBuyDate(pv.offsetDateTime);

		var purchase = repo().fetchById(DBReset.ADMIN_FIRST_PURCHASE_ID, projection);
		assertNotNull(purchase);
		assertEquals(DBReset.ADMIN_FIRST_PURCHASE_ID, purchase.id());
		assertNotNull(purchase.buyDate());
	}

	@Test
	public void fetchByUserId() {
		var criteria = new PurchaseCriteria()
				.withUserId(DBReset.ADMIN_ID)
				.withProjection(purchaseProjectionWithUser());
		var purchases = repo().fetch(criteria);
		assertEquals(2, purchases.size());
		for (var p : purchases) {
			assertEquals(DBReset.ADMIN_ID, p.user().id());
		}
	}

	@Test
	public void fetchByUserId_noResults() {
		var purchases = repo().fetch(new PurchaseCriteria()
				.withUserId(DBReset.JOHN_DOE_ID));
		assertTrue(purchases.isEmpty());
	}

	@Test
	public void fetchByPurchaseId() {
		var purchases = repo().fetch(new PurchaseCriteria()
				.withPurchaseId(DBReset.ADMIN_SECOND_PURCHASE_ID));
		assertEquals(1, purchases.size());
		assertEquals(DBReset.ADMIN_SECOND_PURCHASE_ID, purchases.get(0).id());
	}

	@Test
	public void fetchWithOffsetAndLimit() {
		var purchases = repo().fetch(new PurchaseCriteria()
				.withOrderBy(PurchaseCriteria.OrderBy.OLDEST_FIRST), 0, 1);
		assertEquals(1, purchases.size());
	}

	@Test
	public void fetchWithOrderAscending() {
		var purchases = repo().fetch(new PurchaseCriteria()
				.withOrderBy(PurchaseCriteria.OrderBy.OLDEST_FIRST));
		assertEquals(2, purchases.size());
		assertTrue(purchases.get(0).id() <= purchases.get(1).id());
	}

	@Test
	public void fetchWithOrderDescending() {
		var purchases = repo().fetch(new PurchaseCriteria()
				.withOrderBy(PurchaseCriteria.OrderBy.NEWEST_FIRST));
		assertEquals(2, purchases.size());
		assertTrue(purchases.get(0).id() >= purchases.get(1).id());
	}

	// :: count

	@Test
	public void countAll_returnsTwo() {
		int count = repo().count(new PurchaseCriteria());
		assertEquals(2, count);
	}

	@Test
	public void countByUserId() {
		int count = repo().count(new PurchaseCriteria()
				.withUserId(DBReset.ADMIN_ID));
		assertEquals(2, count);
	}

	@Test
	public void countNonExistent_returnsZero() {
		int count = repo().count(new PurchaseCriteria()
				.withPurchaseId(Long.MAX_VALUE));
		assertEquals(0, count);
	}

	// :: insert

	@Test
	public void insert_newPurchase() {
		var purchase = new Purchase()
				.withBuyDate(OffsetDateTime.now())
				.withUser(new User()
						.withId(DBReset.JOHN_DOE_ID));

		boolean inserted = repo().insert(purchase);
		assertTrue(inserted);
		assertNotNull(purchase.id());

		var fetched = repo().fetchById(purchase.id(), purchaseProjectionWithUser());
		assertNotNull(fetched);
		assertEquals(DBReset.JOHN_DOE_ID, fetched.user().id());
	}

	/**
	 * After an insert the purchase holds what is recorded: the date as the column keeps it, and each item its key and the
	 * price the server took from the product — in-process, and through the API's answer.
	 */
	@Test
	public void afterAnInsert_thePurchaseAndItsItemsHoldWhatIsRecorded() {
		var purchase = new Purchase()
				.withBuyDate(OffsetDateTime.parse("2026-03-10T12:00:00.123456789-03:00"))
				.withUser(new User()
						.withId(DBReset.JOHN_DOE_ID))
				.withItems(List.of(new PurchaseItem()
						.withProduct(new Product()
								.withId(DBReset.WILSON_BALL_ID))
						.withAmount(2)));

		assertTrue(repo().insert(purchase));

		var item = purchase.items()
				.get(0);
		assertNotNull("the item's key", item.id());
		assertEquals("the product's price", Double.valueOf(45.30), item.price());
		var fetched = repo().fetchById(purchase.id(), purchaseProjectionWithUser());
		assertEquals(fetched.buyDate(), purchase.buyDate());
	}

	@Test
	public void insert_keepsTheInstantWhateverTheOffset() {
		var instant = OffsetDateTime.parse("2026-03-10T12:00:00Z");
		for (var offset : List.of("+05:00", "-03:00", "Z")) {
			var buyDate = instant.withOffsetSameInstant(java.time.ZoneOffset.of(offset));
			var purchase = new Purchase()
					.withBuyDate(buyDate)
					.withUser(new User()
							.withId(DBReset.JOHN_DOE_ID));
			assertTrue(repo().insert(purchase));

			var fetched = repo().fetchById(purchase.id(), purchaseProjectionWithUser());
			assertEquals("Offset " + offset, instant.toInstant(), fetched.buyDate().toInstant());
		}
	}

	@Test
	public void mostRecentFirst_followsTheInstantNotTheLocalTime() {
		// The later purchase has the earlier local time: 12:01Z is 09:01 at -03:00, 12:00Z is 17:00 at +05:00
		var earlier = new Purchase()
				.withBuyDate(OffsetDateTime.parse("2026-03-10T17:00:00+05:00"))
				.withUser(new User()
						.withId(DBReset.JOHN_DOE_ID));
		var later = new Purchase()
				.withBuyDate(OffsetDateTime.parse("2026-03-10T09:01:00-03:00"))
				.withUser(new User()
						.withId(DBReset.JOHN_DOE_ID));
		assertTrue(repo().insert(earlier));
		assertTrue(repo().insert(later));

		var ids = repo().fetch(new PurchaseCriteria()
				.withUserId(DBReset.JOHN_DOE_ID)
				.withOrderBy(PurchaseCriteria.OrderBy.MOST_RECENT_PURCHASE_FIRST))
				.stream().map(Purchase::id).toList();
		assertEquals(List.of(later.id(), earlier.id()), ids);
	}

	// :: update

	@Test
	public void update_existingPurchase() {
		var prj = purchaseProjectionWithUser();
		var original = repo().fetchById(DBReset.ADMIN_FIRST_PURCHASE_ID, prj);
		assertNotNull(original);

		var updated = new Purchase()
				.withId(original.id())
				.withBuyDate(OffsetDateTime.now())
				.withUser(new User()
						.withId(DBReset.JANE_ROE_ID));

		boolean result = repo().update(updated, original);
		assertTrue(result);

		var fetched = repo().fetchById(DBReset.ADMIN_FIRST_PURCHASE_ID, prj);
		assertEquals(DBReset.JANE_ROE_ID, fetched.user().id());
	}

	// :: delete

	@Test
	public void deleteByPurchaseId() {
		// First delete purchase items to avoid FK constraint
		purchaseItemRepo().delete(new PurchaseItemCriteria()
				.withPurchaseId(DBReset.ADMIN_FIRST_PURCHASE_ID));

		int deleted = repo().delete(new PurchaseCriteria()
				.withPurchaseId(DBReset.ADMIN_FIRST_PURCHASE_ID));
		assertEquals(1, deleted);
		assertEquals(1, repo().count(new PurchaseCriteria()));
	}

	@Test
	public void deleteByUserId() {
		purchaseItemRepo().delete(new PurchaseItemCriteria()
				.withUserId(DBReset.ADMIN_ID));

		int deleted = repo().delete(new PurchaseCriteria()
				.withUserId(DBReset.ADMIN_ID));
		assertEquals(2, deleted);
		assertEquals(0, repo().count(new PurchaseCriteria()));
	}

	@Test
	public void update_withoutProjectionNorOldState_writesOnlyTheFieldsWithAValue() {
		var date = OffsetDateTime.parse("2020-02-03T04:05:06Z");
		assertTrue(repo().update(new Purchase()
				.withId(DBReset.ADMIN_FIRST_PURCHASE_ID)
				.withBuyDate(date)));

		var after = repo().fetchById(DBReset.ADMIN_FIRST_PURCHASE_ID, purchaseProjectionWithUser());
		assertEquals(date.toInstant(), after.buyDate()
				.toInstant());
		assertEquals("the buyer is kept", DBReset.ADMIN_ID, after.user()
				.id());
	}

	@Test
	public void deleteWithEmptyCriteria_isRefused() {
		// empty criteria translate to noCondition(): the DELETE would wipe the whole table. The guard refuses it — not
		// a foreign key that happens to stop it
		var refused = assertThrows(InvalidRequestException.class, () -> repo().delete(new PurchaseCriteria()));
		assertTrue(refused.getMessage(), refused.getMessage().contains("without"));
		assertEquals(2, repo().count(new PurchaseCriteria()));
	}

	@Test
	public void deleteNonExistent_returnsZero() {
		int deleted = repo().delete(new PurchaseCriteria()
				.withPurchaseId(Long.MAX_VALUE));
		assertEquals(0, deleted);
	}

	// :: Projected collection — order, slice and sub-criteria of the child collection.
	//    They live in the Abstract class, so they run in LOCAL and in REST: the latter proves that the shape + criteria + slice
	//    of the ProjectionList survive serialization, not just the shape.

	private PurchaseItem itemProjection() {
		var pv = ProjectionValues.INSTANCE;
		return new PurchaseItem()
				.withId(pv.i64)
				.withAmount(pv.i32)
				.withProduct(new Product()
						.withId(pv.i64));
	}

	/** The items of the purchase as the projection slices them; with no limit of its own, the most a projection asks. */
	private List<PurchaseItem> itemsOf(ProjectionList<PurchaseItem> items) {
		var pv = ProjectionValues.INSTANCE;
		if (items.getLimit() == null) {
			items.withLimit(PurchaseRepository.MAX_ITEMS);
		}
		var purchase = repo().fetchById(DBReset.ADMIN_SECOND_PURCHASE_ID,
				new Purchase()
						.withId(pv.i64)
						.withItems(items));
		assertNotNull(purchase);
		assertNotNull(purchase.items());
		return purchase.items();
	}

	private List<Long> idsOf(List<PurchaseItem> items) {
		return items.stream().map(PurchaseItem::id).toList();
	}

	private ProjectionList<PurchaseItem> items(PurchaseItemCriteria.OrderBy order) {
		var criteria = new PurchaseItemCriteria()
				.withOrderBy(order);
		return ProjectionValues.INSTANCE.singletonList(itemProjection(), criteria);
	}

	@Test
	public void collection_withoutOrder_bringsEveryItemWithinTheLimit() {
		var items = ProjectionValues.INSTANCE.singletonList(itemProjection(), new PurchaseItemCriteria());
		assertEquals(2, itemsOf(items).size());
	}

	@Test
	public void collection_ascending_orders() {
		assertEquals(List.of(DBReset.ADMIN_SECOND_PURCHASE_ITEM0_ID, DBReset.ADMIN_SECOND_PURCHASE_ITEM1_ID),
				idsOf(itemsOf(items(PurchaseItemCriteria.OrderBy.OLDEST_FIRST))));
	}

	@Test
	public void collection_descending_reverses() {
		assertEquals(List.of(DBReset.ADMIN_SECOND_PURCHASE_ITEM1_ID, DBReset.ADMIN_SECOND_PURCHASE_ITEM0_ID),
				idsOf(itemsOf(items(PurchaseItemCriteria.OrderBy.NEWEST_FIRST))));
	}

	@Test
	public void collection_limit_cuts() {
		assertEquals(List.of(DBReset.ADMIN_SECOND_PURCHASE_ITEM0_ID),
				idsOf(itemsOf(items(PurchaseItemCriteria.OrderBy.OLDEST_FIRST)
						.withLimit(1))));
	}

	@Test
	public void collection_limit_respectsOrder() {
		// Same limit, reversed order: the remaining item must be the other one.
		assertEquals(List.of(DBReset.ADMIN_SECOND_PURCHASE_ITEM1_ID),
				idsOf(itemsOf(items(PurchaseItemCriteria.OrderBy.NEWEST_FIRST)
						.withLimit(1))));
	}

	@Test
	public void collection_offset_skips() {
		assertEquals(List.of(DBReset.ADMIN_SECOND_PURCHASE_ITEM1_ID),
				idsOf(itemsOf(items(PurchaseItemCriteria.OrderBy.OLDEST_FIRST)
						.withOffset(1))));
	}

	@Test
	public void collection_limitAndOffset() {
		assertEquals(List.of(DBReset.ADMIN_SECOND_PURCHASE_ITEM1_ID),
				idsOf(itemsOf(items(PurchaseItemCriteria.OrderBy.OLDEST_FIRST)
						.withOffset(1)
						.withLimit(1))));
	}

	@Test
	public void collection_offsetBeyondEnd_bringsNothing() {
		assertEquals(List.of(), idsOf(itemsOf(items(PurchaseItemCriteria.OrderBy.OLDEST_FIRST)
				.withOffset(10))));
	}

	@Test
	public void collection_filtersBySubCriteria() {
		var criteria = new PurchaseItemCriteria()
				.withProductId(DBReset.WILSON_BALL_ID);
		var items = ProjectionValues.INSTANCE.singletonList(itemProjection(), criteria);

		var result = itemsOf(items);
		assertEquals(1, result.size());
		assertEquals(DBReset.WILSON_BALL_ID, result.get(0).product().id());
	}

	@Test
	public void collection_subCriteriaComposesWithSlice() {
		// The slice repeats the collection's filter — the cut applies to the already filtered set.
		var criteria = new PurchaseItemCriteria()
				.withProductId(DBReset.WILSON_BALL_ID)
				.withOrderBy(PurchaseItemCriteria.OrderBy.OLDEST_FIRST);
		var items = ProjectionValues.INSTANCE.singletonList(itemProjection(), criteria)
				.withLimit(5);

		var result = itemsOf(items);
		assertEquals(List.of(DBReset.ADMIN_SECOND_PURCHASE_ITEM0_ID), idsOf(result));
	}

	// :: Fields that are not the key

	@Test
	public void filterByBuyDate_range() {
		// The column is a TIMESTAMP without time zone and the domain speaks OffsetDateTime: the conversion happens in the translation,
		// and the range requested here is what reaches the database.
		var from = OffsetDateTime.parse("2010-01-01T00:00:00Z");
		var to = OffsetDateTime.parse("2011-12-31T23:59:59Z");

		var purchases = repo().fetch(new PurchaseCriteria().buyDate().between(from, to));

		assertEquals("both seed purchases fall within this range", 2, purchases.size());
	}

	@Test
	public void filterByBuyDate_before() {
		var cutoff = OffsetDateTime.parse("2011-01-01T00:00:00Z");
		var purchases = repo().fetch(new PurchaseCriteria().buyDate().lt(cutoff));

		assertEquals(1, purchases.size());
		assertEquals(DBReset.ADMIN_FIRST_PURCHASE_ID, purchases.get(0).id());
	}

	// :: Provisioned orderings

	@Test
	public void orderBy_mostRecentPurchaseFirst() {
		var dates = repo().fetch(new PurchaseCriteria()
				.withProjection(purchaseProjectionWithUser())
				.withOrderBy(PurchaseCriteria.OrderBy.MOST_RECENT_PURCHASE_FIRST))
				.stream().map(Purchase::buyDate).toList();

		assertEquals(dates.stream().sorted().toList().reversed(), dates);
	}

	@Test
	public void orderBy_earliestPurchaseFirst_isTheReverse() {
		var mostRecent = repo().fetch(new PurchaseCriteria()
				.withProjection(purchaseProjectionWithUser())
				.withOrderBy(PurchaseCriteria.OrderBy.MOST_RECENT_PURCHASE_FIRST))
				.stream().map(Purchase::id).toList();
		var earliest = repo().fetch(new PurchaseCriteria()
				.withProjection(purchaseProjectionWithUser())
				.withOrderBy(PurchaseCriteria.OrderBy.EARLIEST_PURCHASE_FIRST))
				.stream().map(Purchase::id).toList();

		assertEquals(earliest.reversed(), mostRecent);
	}
}
