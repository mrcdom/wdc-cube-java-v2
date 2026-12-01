package br.com.wdc.store.test.repository;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExternalResource;

import br.com.wdc.framework.domain.projection.ProjectionValues;
import br.com.wdc.store.domain.purchase.Purchase;
import br.com.wdc.store.domain.purchase.PurchaseCriteria;
import br.com.wdc.store.domain.purchase.PurchaseRepository;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemRepository;
import br.com.wdc.store.domain.user.User;
import br.com.wdc.store.test.util.ResetDatabaseRule;
import br.com.wdc.store.test.util.TestEnvironment;

public class RestPurchaseRepositoryTest extends AbstractPurchaseRepositoryTest {

	@ClassRule
	public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.REST);

	@Rule
	public ExternalResource resetDb = new ResetDatabaseRule(env);

	@Override
	protected PurchaseRepository repo() {
		return env.purchaseRepo();
	}

	@Override
	protected PurchaseItemRepository purchaseItemRepo() {
		return env.purchaseItemRepo();
	}

	/** What no role may read is not read through the API even with security off: a buyer's password verifier. */
	@Test
	public void aBuyersPassword_isNotRead_evenWithoutSecurity() {
		var pv = ProjectionValues.INSTANCE;
		var purchases = repo().fetch(new PurchaseCriteria()
				.withProjection(new Purchase()
						.withUser(new User()
								.withName(pv.str)
								.withPassword(pv.str))));
		assertFalse(purchases.isEmpty());
		for (var purchase : purchases) {
			assertNotNull(purchase.user()
					.name());
			assertNull(purchase.user()
					.password());
		}
	}
}
