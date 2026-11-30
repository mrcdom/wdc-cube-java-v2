package br.com.wdc.store.test;

import static org.junit.Assert.*;

import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExternalResource;

import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.store.domain.product.ProductCriteria;
import br.com.wdc.store.test.util.ResetDatabaseRule;
import br.com.wdc.store.test.util.TestEnvironment;

/**
 * Criteria and slice numbers as a client sends them, over HTTP: what does not hold together is refused with a 400.
 *
 * <p>
 * The guard of a {@code delete} only asks whether the key field is set. A request on that field that the translation
 * would drop — an operator without its value, a value that does not read — left it set with no condition behind it, and
 * the {@code DELETE} went out without a {@code WHERE}. Each case here sends one of those and checks that nothing was
 * deleted.
 * </p>
 */
public class WireCriteriaRestTest {

	@ClassRule
	public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.REST);

	@Rule
	public ExternalResource resetDb = new ResetDatabaseRule(env);

	private static long products() {
		return env.productRepo().count(new ProductCriteria());
	}

	private static InvalidRequestException refused(String path, String body) {
		return assertThrows(InvalidRequestException.class, () -> env.transport().postJson(path, body));
	}

	// :: delete with a key field that would translate to nothing

	@Test
	public void delete_withAnOperatorMissingItsValue_isRefused_andDeletesNothing() {
		var before = products();

		refused("/api/repo/product/delete", "{\"productId\":{\"p\":[{\"o\":\"EQ\"}]}}");

		assertEquals(before, products());
	}

	@Test
	public void delete_withANumberSentAsEmptyText_isRefused_andDeletesNothing() {
		var before = products();

		// "" is not a number: read as null, NE null would be IS NOT NULL, which every row satisfies
		refused("/api/repo/product/delete", "{\"productId\":{\"p\":[{\"o\":\"NE\",\"v\":[\"\"]}]}}");
		refused("/api/repo/product/delete", "{\"productId\":\"\"}");

		assertEquals(before, products());
	}

	@Test
	public void delete_withTooManyValues_isRefused_andDeletesNothing() {
		var before = products();

		refused("/api/repo/product/delete", "{\"productId\":{\"p\":[{\"o\":\"EQ\",\"v\":[1,2]}]}}");

		assertEquals(before, products());
	}

	// :: requests that do not hold together

	@Test
	public void aNullOperand_whereNullNeverCompares_isRefused() {
		refused("/api/repo/product/count", "{\"price\":{\"p\":[{\"o\":\"GT\",\"v\":[null]}]}}");
		refused("/api/repo/product/count", "{\"name\":{\"p\":[{\"o\":\"ILIKE\",\"v\":[null]}]}}");
		refused("/api/repo/product/count", "{\"price\":{\"p\":[{\"o\":\"BETWEEN\",\"v\":[1.0,null]}]}}");
	}

	@Test
	public void equalityWithNull_isStillIsNull() {
		var body = env.transport().postJson("/api/repo/product/count",
				"{\"description\":{\"p\":[{\"o\":\"EQ\",\"v\":[null]}]}}");

		assertTrue("EQ null is IS NULL, and no product of the seed lacks a description: " + body,
				body.contains("\"count\":0"));
	}

	@Test
	public void likeOnAFieldThatIsNotText_isRefused_notAnInternalError() {
		var e = refused("/api/repo/product/count", "{\"price\":{\"p\":[{\"o\":\"LIKE\",\"v\":[1.0]}]}}");

		assertTrue(e.getMessage(), e.getMessage().contains("price"));
	}

	@Test
	public void aValueThatDoesNotRead_isRefused_notAnInternalError() {
		refused("/api/repo/product/count", "{\"productId\":{\"p\":[{\"o\":\"EQ\",\"v\":[\"one\"]}]}}");
	}

	// :: text searches take the text literally

	@Test
	public void containing_takesTheWildcardsLiterally() {
		assertEquals("no product name has an underscore", 0,
				env.productRepo().count(new ProductCriteria()
						.name()
						.containing("_")));
		assertEquals("no product name has a percent sign", 0,
				env.productRepo().count(new ProductCriteria()
						.name()
						.startingWith("%")));
		assertEquals(1,
				env.productRepo().count(new ProductCriteria()
						.name()
						.containing("seal")));
	}

	// :: slice numbers

	@Test
	public void sliceNumbers_areJsonIntegers() {
		refused("/api/repo/product/fetch", "{\"projection\":{\"id\":1},\"limit\":\"10\"}");
		refused("/api/repo/product/fetch", "{\"projection\":{\"id\":1},\"limit\":null}");
		refused("/api/repo/product/fetch", "{\"projection\":{\"id\":1},\"offset\":true}");
		refused("/api/repo/product/fetch", "{\"projection\":{\"id\":1},\"limit\":2.5}");
		refused("/api/repo/product/fetch-page", "{\"projection\":{\"id\":1},\"page\":\"0\",\"pageSize\":10}");
		refused("/api/repo/product/fetch-page", "{\"projection\":{\"id\":1},\"pageSize\":null}");
	}

	@Test
	public void sliceNumbers_areNotNegative() {
		refused("/api/repo/product/fetch", "{\"projection\":{\"id\":1},\"limit\":-1}");
		refused("/api/repo/product/fetch", "{\"projection\":{\"id\":1},\"offset\":-1}");
		refused("/api/repo/product/fetch-page", "{\"projection\":{\"id\":1},\"page\":-1,\"pageSize\":10}");
	}

	@Test
	public void aProjectedCollection_withANegativeSlice_isRefused() {
		refused("/api/repo/purchase/fetch",
				"{\"projection\":{\"id\":1,\"items\":{\"shape\":{\"id\":1},\"limit\":-1}}}");
		refused("/api/repo/purchase/fetch",
				"{\"projection\":{\"id\":1,\"items\":{\"shape\":{\"id\":1},\"offset\":\"2\"}}}");
	}

	@Test
	public void aQuery_returnsAtMostTheCap() {
		var e = refused("/api/repo/product/fetch", "{\"projection\":{\"id\":1},\"limit\":1001}");
		assertTrue(e.getMessage(), e.getMessage().contains("1000"));

		refused("/api/repo/product/fetch-page", "{\"projection\":{\"id\":1},\"pageSize\":1001}");
		refused("/api/repo/product/fetch-page", "{\"projection\":{\"id\":1},\"pageSize\":0}");
		refused("/api/repo/product/fetch-page", "{\"projection\":{\"id\":1}}");
	}

	@Test
	public void aQuery_withinTheCap_answers() {
		var body = env.transport().postJson("/api/repo/product/fetch", "{\"projection\":{\"id\":1}}");
		assertTrue(body, body.contains("\"items\""));

		var page = env.transport().postJson("/api/repo/product/fetch-page",
				"{\"projection\":{\"id\":1},\"page\":0,\"pageSize\":2}");
		assertTrue(page, page.contains("\"totalItems\":4"));
	}
}
