package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExternalResource;

import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.store.domain.StoreTransactions;
import br.com.wdc.store.domain.product.Product;
import br.com.wdc.store.domain.product.ProductCriteria;
import br.com.wdc.store.domain.product.ProductRepository;
import br.com.wdc.store.domain.purchase.Purchase;
import br.com.wdc.store.domain.purchaseitem.PurchaseItem;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemCriteria;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemRepository;
import br.com.wdc.store.domain.user.User;
import br.com.wdc.store.domain.user.UserRepository;
import br.com.wdc.framework.domain.security.PasswordVerifiers;
import br.com.wdc.store.scripts.sgbd.DBReset;
import br.com.wdc.store.test.util.ResetDatabaseRule;
import br.com.wdc.store.test.util.TestEnvironment;

/**
 * What the REST API answers to a body no client of this project sends — sent here as raw HTTP — and what the data
 * guard keeps out of the tables: the request is refused (400), and the table stays readable.
 */
public class DataGuardRestTest {

    @ClassRule
    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.REST);

    @Rule
    public ExternalResource resetDb = new ResetDatabaseRule(env);

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private static HttpResponse<String> post(String path, String body) throws IOException, InterruptedException {
        return HTTP.send(HttpRequest.newBuilder(URI.create(env.baseUrl() + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    /**
     * Half of a surrogate pair, escaped in valid JSON: stored, it made every listing of the table fail (the database
     * could not read the row back).
     */
    @Test
    public void halfASurrogatePair_isRefused_andTheTableStaysReadable() throws Exception {
        var insert = post("/api/repo/product/insert", "{\"name\":\"\\ud800\",\"price\":1.0,\"description\":\"x\"}");
        assertEquals(insert.body(), 400, insert.statusCode());

        var listing = post("/api/repo/product/fetch", "{}");
        assertEquals(listing.body(), 200, listing.statusCode());
        assertEquals(4, env.productRepo().count(new ProductCriteria()));
    }

    @Test
    public void halfASurrogatePair_isRefusedLocallyToo() {
        assertThrows(InvalidRequestException.class, () -> ProductRepository.BEAN.get().insert(new Product()
                .withName("x\udc00")
                .withPrice(1.0)
                .withDescription("x")));
        assertEquals(4, ProductRepository.BEAN.get().count(new ProductCriteria()));
    }

    @Test
    public void malformedJson_isABadRequest() throws Exception {
        for (var body : new String[] { "{", "{\"name\":", "[1,2", "{\"price\":NaN}", "{\"price\":Infinity}", "nul" }) {
            var response = post("/api/repo/product/insert", body);
            assertEquals(body + " -> " + response.body(), 400, response.statusCode());
        }
    }

    @Test
    public void notANumber_isRefusedOnBothSides() {
        var nan = new Product()
                .withName("x")
                .withPrice(Double.NaN)
                .withDescription("x");
        assertThrows(InvalidRequestException.class, () -> ProductRepository.BEAN.get().insert(nan));
        assertThrows(InvalidRequestException.class, () -> env.productRepo().insert(new Product()
                .withName("x")
                .withPrice(Double.POSITIVE_INFINITY)
                .withDescription("x")));
    }

    /** A number out of its column's range is the request's fault: 400, not 500. */
    @Test
    public void aNumberOutOfItsFieldsRange_isABadRequest() throws Exception {
        var response = post("/api/repo/product/insert",
                "{\"name\":\"huge\",\"price\":1e20,\"description\":\"too dear\"}");
        assertEquals(response.body(), 400, response.statusCode());
    }

    /** A text longer than its column holds is refused as the request's fault, whoever writes it. */
    @Test
    public void aTextLongerThanItsField_isRefused() {
        assertThrows(InvalidRequestException.class, () -> UserRepository.BEAN.get()
                .insert(new User()
                        .withUserName("x".repeat(300))
                        .withPassword(PasswordVerifiers.fromPassword("long"))
                        .withName("Long Login")));
    }

    /** A reference to a row that does not exist is the request's fault: 400, not 500. */
    @Test
    public void aMissingReference_isABadRequest() throws Exception {
        var response = post("/api/repo/purchase-item/insert",
                "{\"amount\":1,\"purchase\":{\"id\":" + Long.MAX_VALUE + "},\"product\":{\"id\":"
                        + DBReset.COFFEE_MAKER_ID + "}}");
        assertEquals(response.body(), 400, response.statusCode());
    }

    /**
     * H2 renders the item's {@code RETURNING} as {@code SELECT ... FROM FINAL TABLE (INSERT ...)}, which, failing a
     * foreign key in autocommit, throws and keeps the row. In a transaction — where every write belongs — the failure
     * leaves nothing behind.
     */
    @Test
    public void aFailedItemInsertInATransaction_leavesNoRow() {
        var items = PurchaseItemRepository.BEAN.get();
        int before = items.count(new PurchaseItemCriteria());

        assertThrows(InvalidRequestException.class, () -> StoreTransactions.BEAN.get().required(tx -> items.insert(
                new PurchaseItem()
                        .withAmount(1)
                        .withPurchase(new Purchase()
                                .withId(Long.MAX_VALUE))
                        .withProduct(new Product()
                                .withId(DBReset.COFFEE_MAKER_ID)))));

        assertEquals(before, items.count(new PurchaseItemCriteria()));
    }

    @Test
    public void anEmptyImage_isNoImage_onBothSides() {
        for (var repo : new ProductRepository[] { ProductRepository.BEAN.get(), env.productRepo() }) {
            assertTrue(repo.updateImage(DBReset.COFFEE_MAKER_ID, new byte[0]));
            assertEquals(null, repo.fetchImage(DBReset.COFFEE_MAKER_ID));
            assertTrue(repo.updateImage(DBReset.COFFEE_MAKER_ID, new byte[] { 1, 2 }));
            assertTrue(repo.updateImage(DBReset.COFFEE_MAKER_ID, null));
            assertEquals(null, repo.fetchImage(DBReset.COFFEE_MAKER_ID));
        }
    }

    @Test
    public void theImageTravelsInTheEntity() {
        var image = new byte[] { (byte) 0x89, 'P', 'N', 'G', 0, (byte) 0xff };
        var product = new Product()
                .withName("Lamp")
                .withPrice(9.5)
                .withDescription("A lamp")
                .withImage(image);

        assertTrue(env.productRepo().insert(product));

        var read = env.productRepo().fetchById(product.id(), ProductRepository.BEAN.get().newProjection()
                .withImage(new byte[0]));
        assertTrue(java.util.Arrays.equals(image, read.image()));
        assertTrue(java.util.Arrays.equals(image, ProductRepository.BEAN.get().fetchImage(product.id())));
    }
}
