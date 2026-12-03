package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.Before;
import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExternalResource;

import br.com.wdc.framework.domain.exception.AccessDeniedException;
import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.framework.domain.projection.ProjectionValues;
import br.com.wdc.framework.domain.security.PasswordVerifiers;
import br.com.wdc.store.domain.product.Product;
import br.com.wdc.store.domain.product.ProductCriteria;
import br.com.wdc.store.domain.purchase.Purchase;
import br.com.wdc.store.domain.purchase.PurchaseCriteria;
import br.com.wdc.store.domain.purchaseitem.PurchaseItem;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemCriteria;
import br.com.wdc.store.domain.user.User;
import br.com.wdc.store.domain.user.UserRepository;
import br.com.wdc.store.scripts.sgbd.DBReset;
import br.com.wdc.store.test.util.ResetDatabaseRule;
import br.com.wdc.store.test.util.RestSession;
import br.com.wdc.store.test.util.TestEnvironment;

/**
 * Purchases, purchase items and products over the REST API with authentication on: what each role reaches through
 * {@code PurchaseDataPolicy}, {@code PurchaseItemDataPolicy} and {@code ProductDataPolicy}, and the relations between
 * them — a purchase's user goes through the user policy, its items through the item policy.
 *
 * <p>
 * The seed's purchases are the ADMIN's; each test has {@code jdoe} (CUSTOMER) buy a coffee maker first, through the
 * same insert the checkout uses, and adds a MANAGER ({@code mmajor}).
 * </p>
 */
public class PurchaseDataPolicyRestTest {

	@ClassRule
	public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.REST).withSecurity();

	@Rule
	public ExternalResource resetDb = new ResetDatabaseRule(env);

	private static final ProjectionValues PV = ProjectionValues.INSTANCE;

	private RestSession jdoe;
	private Long jdoePurchaseId;

	@Before
	public void jdoeBuysACoffeeMaker() {
		UserRepository.BEAN.get().insert(new User()
				.withUserName("mmajor")
				.withPassword(PasswordVerifiers.fromPassword("mmajor"))
				.withName("Mary Major")
				.withRoles("MANAGER"));

		jdoe = RestSession.signIn(env, "jdoe");
		var purchase = newPurchase(DBReset.JOHN_DOE_ID, new PurchaseItem()
				.withProduct(new Product()
						.withId(DBReset.COFFEE_MAKER_ID))
				.withAmount(1));
		assertTrue(jdoe.purchases().insert(purchase));
		jdoePurchaseId = purchase.id();
	}

	// :: Creating

	@Test
	public void theItemPrice_isThePriceOfItsProduct() {
		var admin = RestSession.signIn(env, "admin");

		var items = admin.items().fetch(new PurchaseItemCriteria()
				.withPurchaseId(jdoePurchaseId)
				.withProjection(new PurchaseItem()
						.withPrice(PV.f64)));

		assertEquals(1, items.size());
		assertEquals("the coffee maker's price, not one sent by the client", 199.99, items.get(0).price(), 0.001);
	}

	/** A customer's insert comes back as the customer may read it: each item with its key and the price recorded. */
	@Test
	public void aCustomersPurchase_comesBackWithWhatTheServerDecided() {
		var purchase = newPurchase(DBReset.JOHN_DOE_ID, new PurchaseItem()
				.withProduct(new Product()
						.withId(DBReset.COFFEE_MAKER_ID))
				.withAmount(2));

		assertTrue(jdoe.purchases().insert(purchase));

		var item = purchase.items().get(0);
		assertNotNull("the item's key", item.id());
		assertEquals(199.99, item.price(), 0.001);
		assertNotNull("dated by the server", purchase.buyDate());
	}

	@Test
	public void customer_cannotSendThePrice() {
		var e = assertThrows(AccessDeniedException.class, () -> jdoe.purchases().insert(newPurchase(DBReset.JOHN_DOE_ID,
				new PurchaseItem()
						.withProduct(new Product()
								.withId(DBReset.COFFEE_MAKER_ID))
						.withAmount(1)
						.withPrice(0.01))));

		assertTrue(e.getMessage(), e.getMessage().contains("price"));
	}

	@Test
	public void customer_cannotBuyForSomeoneElse() {
		assertThrows(AccessDeniedException.class, () -> jdoe.purchases().insert(newPurchase(DBReset.JANE_ROE_ID,
				new PurchaseItem()
						.withProduct(new Product()
								.withId(DBReset.COFFEE_MAKER_ID))
						.withAmount(1))));
	}

	/** The server dates a purchase, as a checkout does: a customer sends no date, and gets the time it was recorded. */
	@Test
	public void customer_cannotDateAPurchase_theServerDoes() {
		var backdated = newPurchase(DBReset.JOHN_DOE_ID, new PurchaseItem()
				.withProduct(new Product()
						.withId(DBReset.COFFEE_MAKER_ID))
				.withAmount(1))
				.withBuyDate(OffsetDateTime.parse("2020-01-01T00:00:00Z"));
		var refused = assertThrows(AccessDeniedException.class, () -> jdoe.purchases().insert(backdated));
		assertTrue(refused.getMessage(), refused.getMessage().contains("buyDate"));

		var dated = RestSession.signIn(env, "admin")
				.purchases()
				.fetchById(jdoePurchaseId, new Purchase()
						.withBuyDate(PV.offsetDateTime));
		assertTrue("recorded now: " + dated.buyDate(), Math.abs(java.time.Duration.between(dated.buyDate(),
				OffsetDateTime.now())
				.toMinutes()) < 5);
	}

	/** The key of a new row is the server's: one a client picks would be planted ahead of the sequence. */
	@Test
	public void aNewRowsKey_isAssignedByTheServer() {
		var withAKey = newPurchase(DBReset.JOHN_DOE_ID).withId(jdoePurchaseId + 100);
		var refused = assertThrows(InvalidRequestException.class, () -> jdoe.purchases().insert(withAKey));
		assertTrue(refused.getMessage(), refused.getMessage().contains("assigned by the server"));

		var itemWithAKey = newPurchase(DBReset.JOHN_DOE_ID, new PurchaseItem()
				.withId(999L)
				.withProduct(new Product()
						.withId(DBReset.COFFEE_MAKER_ID))
				.withAmount(1));
		assertThrows(InvalidRequestException.class, () -> jdoe.purchases().insert(itemWithAKey));
	}

	@Test
	public void aLineOfNoUnits_isRefused() {
		assertThrows(InvalidRequestException.class, () -> jdoe.purchases().insert(newPurchase(DBReset.JOHN_DOE_ID,
				new PurchaseItem()
						.withProduct(new Product()
								.withId(DBReset.COFFEE_MAKER_ID))
						.withAmount(-50))));
		assertThrows(InvalidRequestException.class, () -> jdoe.purchases().insert(newPurchase(DBReset.JOHN_DOE_ID,
				new PurchaseItem()
						.withProduct(new Product()
								.withId(DBReset.COFFEE_MAKER_ID))
						.withAmount(0))));
	}

	/** Without items, nothing but the purchase's own policy stands in the way: it is what refuses. */
	@Test
	public void customer_cannotBuyForSomeoneElse_evenWithoutItems() {
		var before = RestSession.signIn(env, "admin")
				.purchases()
				.count(new PurchaseCriteria());
		assertThrows(AccessDeniedException.class, () -> jdoe.purchases().insert(newPurchase(DBReset.JANE_ROE_ID)));
		assertEquals(before, RestSession.signIn(env, "admin")
				.purchases()
				.count(new PurchaseCriteria()));
	}

	/** A relation is written by its key: one that brings other fields would write them, or pass them for the key's. */
	@Test
	public void aRelation_isWrittenByItsKeyOnly() {
		assertThrows(AccessDeniedException.class, () -> jdoe.purchases().insert(new Purchase()
				.withUser(new User()
						.withId(DBReset.JOHN_DOE_ID)
						.withName("someone else"))
				.withItems(new ArrayList<>())));
		assertThrows(AccessDeniedException.class, () -> jdoe.items().insert(new PurchaseItem()
				.withPurchase(new Purchase()
						.withId(jdoePurchaseId))
				.withProduct(new Product()
						.withId(DBReset.WILSON_BALL_ID)
						.withPrice(1.0))
				.withAmount(1)));
		var admin = RestSession.signIn(env, "admin");
		assertThrows(AccessDeniedException.class, () -> admin.purchases().update(new Purchase()
				.withId(jdoePurchaseId)
				.withUser(new User()
						.withId(DBReset.JANE_ROE_ID)
						.withName("x")), new Purchase()
								.withId(jdoePurchaseId)));
	}

	/** A stored purchase is a receipt: a customer adds lines to none — its own neither — only to the one it creates. */
	@Test
	public void customer_addsItemsOnlyWithTheirNewPurchase() {
		var toMine = new PurchaseItem()
				.withPurchase(new Purchase()
						.withId(jdoePurchaseId))
				.withProduct(new Product()
						.withId(DBReset.WILSON_BALL_ID))
				.withAmount(2);
		assertThrows(AccessDeniedException.class, () -> jdoe.items().insert(toMine));

		var intoTheAdmins = new PurchaseItem()
				.withPurchase(new Purchase()
						.withId(DBReset.ADMIN_FIRST_PURCHASE_ID))
				.withProduct(new Product()
						.withId(DBReset.WILSON_BALL_ID))
				.withAmount(2);
		assertThrows(AccessDeniedException.class, () -> jdoe.items().insert(intoTheAdmins));
	}

	/**
	 * An item sent on its own with an empty purchase names no row: refused by the policy (403), not let through as the
	 * item of a purchase being created and left to the database to refuse.
	 */
	@Test
	public void anItemOnItsOwn_withAnEmptyPurchase_isRefusedByThePolicy() {
		var e = assertThrows(AccessDeniedException.class, () -> jdoe.transport()
				.postJson("/api/repo/purchase-item/insert", "{\"amount\":1,\"purchase\":{},\"product\":{\"id\":"
						+ DBReset.WILSON_BALL_ID + "}}"));
		assertTrue(e.getMessage(), e.getMessage()
				.contains("names no row"));
	}

	// :: Reading

	@Test
	public void customer_readsOnlyTheirOwnPurchases() {
		var purchases = jdoe.purchases().fetch(new PurchaseCriteria()
				.withProjection(new Purchase()
						.withBuyDate(PV.offsetDateTime)));

		assertEquals(1, purchases.size());
		assertEquals(jdoePurchaseId, purchases.get(0).id());
		assertEquals(1, jdoe.purchases().count(new PurchaseCriteria()));
	}

	@Test
	public void customer_fetchByIdOfAnotherPurchase_findsNothing_evenWithoutTheUserInTheProjection() {
		// The projection leaves the user out: the row check must not depend on what the client asked for
		assertNull(jdoe.transport().postJsonNullable("/api/repo/purchase/fetch-by-id",
				"{\"id\":" + DBReset.ADMIN_FIRST_PURCHASE_ID + ",\"projection\":{\"id\":1,\"buyDate\":\"2000-01-01T00:00:00Z\"}}"));
	}

	@Test
	public void theUserOfAPurchase_goesThroughTheUserPolicy() {
		var admin = RestSession.signIn(env, "admin");

		var e = assertThrows(AccessDeniedException.class, () -> admin.purchases().fetch(new PurchaseCriteria()
				.withProjection(new Purchase()
						.withUser(new User()
								.withName(PV.str)
								.withPassword(PV.str)))));
		assertTrue("not even an ADMIN reads a password: " + e.getMessage(), e.getMessage().contains("[password]"));

		var own = jdoe.purchases().fetchById(jdoePurchaseId, new Purchase()
				.withUser(new User()
						.withName(PV.str)));
		assertEquals("John Doe", own.user().name());
	}

	@Test
	public void theItemsOfAPurchase_goThroughTheItemPolicy() {
		var item = new PurchaseItem()
				.withAmount(PV.i32)
				.withPrice(PV.f64)
				.withProduct(new Product()
						.withName(PV.str));

		var purchase = jdoe.purchases().fetchById(jdoePurchaseId, new Purchase()
				.withBuyDate(PV.offsetDateTime)
				.withItems(PV.singletonList(item, new PurchaseItemCriteria())
						.withLimit(10)));

		assertEquals(1, purchase.items().size());
		assertEquals("Italian Design Coffee Maker", purchase.items().get(0).product().name());
		// The codec rebuilds the item's purchase as a key-only back-reference; the user under it, fetched for the row
		// check, does not come back
		assertNull(purchase.items().get(0).purchase().user());
	}

	@Test
	public void withoutProjection_aPurchaseComesAsAReceipt() {
		var json = jdoe.transport().postJsonNullable("/api/repo/purchase/fetch-by-id", "{\"id\":" + jdoePurchaseId + "}");

		assertNotNull(json);
		assertTrue("the buyer's name: " + json, json.contains("John Doe"));
		assertTrue("the items with their products: " + json, json.contains("Italian Design Coffee Maker"));
		assertTrue("the price recorded: " + json, json.contains("199.99"));
		assertFalse("the buyer's login is not in the shape: " + json, json.contains("\"userName\""));
	}

	@Test
	public void customer_readsOnlyTheItemsOfTheirOwnPurchases() {
		var page = jdoe.items().fetchPage(new PurchaseItemCriteria()
				.withProjection(new PurchaseItem()
						.withAmount(PV.i32)), 0, 10);

		assertEquals(1, page.totalItems());
		assertNull(jdoe.transport().postJsonNullable("/api/repo/purchase-item/fetch-by-id",
				"{\"id\":" + DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID + "}"));
	}

	@Test
	public void customer_countsOnlyTheItemsOfTheirOwnPurchases() {
		var admin = RestSession.signIn(env, "admin");
		var mine = jdoe.items()
				.fetch(new PurchaseItemCriteria()
						.withProjection(new PurchaseItem()
								.withAmount(PV.i32)));

		assertEquals(mine.size(), jdoe.items()
				.count(new PurchaseItemCriteria()));
		assertTrue(jdoe.items()
				.count(new PurchaseItemCriteria()) < admin.items()
						.count(new PurchaseItemCriteria()));
		assertNotNull(jdoe.items()
				.fetchById(mine.getFirst()
						.id(), new PurchaseItem()
								.withAmount(PV.i32)));
		assertNull(jdoe.items()
				.fetchById(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID, new PurchaseItem()
						.withAmount(PV.i32)));
	}

	/** What a row scope needed to read (whose purchase an item is) does not reach a client that did not ask for it. */
	@Test
	public void aRelatedRow_comesShapedAsAsked() {
		var items = jdoe.items()
				.fetch(new PurchaseItemCriteria()
						.withProjection(new PurchaseItem()
								.withAmount(PV.i32)
								.withPurchase(new Purchase()
										.withBuyDate(PV.offsetDateTime))));

		assertFalse(items.isEmpty());
		for (var item : items) {
			assertNotNull(item.purchase());
			assertNull("the purchase's user was read for the row scope, not asked for", item.purchase()
					.user());
		}
	}

	@Test
	public void manager_readsOnlyTheirOwnPurchases() {
		var manager = RestSession.signIn(env, "mmajor");

		assertTrue(manager.purchases().fetch(new PurchaseCriteria()).isEmpty());
		assertThrows(AccessDeniedException.class, () -> manager.purchases().insert(newPurchase(DBReset.JOHN_DOE_ID,
				new PurchaseItem()
						.withProduct(new Product()
								.withId(DBReset.COFFEE_MAKER_ID))
						.withAmount(1))));
	}

	// :: A purchase is a receipt

	@Test
	public void customer_cannotChangeOrDeleteAPurchase() {
		assertThrows(AccessDeniedException.class, () -> jdoe.purchases().update(new Purchase()
				.withId(jdoePurchaseId)
				.withBuyDate(OffsetDateTime.now()), new Purchase()
						.withId(jdoePurchaseId)));
		assertThrows(AccessDeniedException.class, () -> jdoe.purchases().delete(new PurchaseCriteria()
				.withPurchaseId(jdoePurchaseId)));
		assertThrows(AccessDeniedException.class, () -> jdoe.items().update(new PurchaseItem()
				.withId(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID)
				.withAmount(99), new PurchaseItem()
						.withId(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID)));
	}

	@Test
	public void customer_cannotDeleteAnItem() {
		assertThrows(AccessDeniedException.class, () -> jdoe.items().delete(new PurchaseItemCriteria()
				.withPurchaseItemId(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID)));
		assertEquals(1, RestSession.signIn(env, "admin")
				.items()
				.count(new PurchaseItemCriteria()
						.withPurchaseItemId(DBReset.ADMIN_FIRST_PURCHASE_ITEM0_ID)));
	}

	@Test
	public void admin_changesAndDeletesPurchases() {
		var admin = RestSession.signIn(env, "admin");

		assertTrue(admin.purchases().update(new Purchase()
				.withId(jdoePurchaseId)
				.withBuyDate(OffsetDateTime.parse("2020-01-01T10:00:00Z")), new Purchase()
						.withId(jdoePurchaseId)));
		assertEquals(1, admin.purchases().delete(new PurchaseCriteria()
				.withPurchaseId(jdoePurchaseId)));
	}

	// :: Products

	@Test
	public void everyRoleReadsTheCatalog_onlyAdminAndManagerChangeIt() {
		assertEquals(4, jdoe.products().fetch(new ProductCriteria()).size());

		assertThrows(AccessDeniedException.class, () -> jdoe.products().update(new Product()
				.withId(DBReset.COFFEE_MAKER_ID)
				.withPrice(1.0), new Product()
						.withId(DBReset.COFFEE_MAKER_ID)));
		assertThrows(AccessDeniedException.class,
				() -> jdoe.products().updateImage(DBReset.COFFEE_MAKER_ID, new byte[] { 1, 2, 3 }));

		var manager = RestSession.signIn(env, "mmajor");
		assertTrue(manager.products().update(new Product()
				.withId(DBReset.COFFEE_MAKER_ID)
				.withPrice(189.99), new Product()
						.withId(DBReset.COFFEE_MAKER_ID)));
		assertNotNull(manager.products().fetchById(DBReset.COFFEE_MAKER_ID, new Product()
				.withPrice(PV.f64)));
		assertFalse(manager.products().fetch(new ProductCriteria()
				.withOrderBy(ProductCriteria.OrderBy.CHEAPEST_FIRST)).isEmpty());
	}

	@Test
	public void customer_cannotCreateOrDeleteProducts() {
		assertThrows(AccessDeniedException.class, () -> jdoe.products().insert(new Product()
				.withName("Counterfeit")
				.withPrice(1.0)));
		assertThrows(AccessDeniedException.class, () -> jdoe.products().delete(new ProductCriteria()
				.withProductId(DBReset.FLASH_DRIVE_2GB_ID)));
		assertEquals(4, jdoe.products()
				.count(new ProductCriteria()));
	}

	// :: Helpers

	/** A purchase as a checkout sends it: the buyer and the items, with no date — the server dates it. */
	private static Purchase newPurchase(Long userId, PurchaseItem... items) {
		return new Purchase()
				.withUser(new User()
						.withId(userId))
				.withItems(new ArrayList<>(List.of(items)));
	}
}
