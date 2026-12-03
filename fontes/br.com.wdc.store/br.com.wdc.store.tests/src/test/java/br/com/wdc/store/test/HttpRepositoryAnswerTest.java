package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import br.com.wdc.framework.commons.http.HttpTransport;
import br.com.wdc.framework.domain.exception.BusinessException;
import br.com.wdc.store.domain.product.Product;
import br.com.wdc.store.domain.product.ProductCodec;
import br.com.wdc.store.domain.product.ProductCriteria;
import br.com.wdc.store.persistence.client.HttpProductRepository;

/**
 * An HTTP repository reads its API's answers only: one without what the call must bring — a proxy's page that happens
 * to be JSON, another service at the address — fails, instead of reading as "nothing found" or "nothing changed".
 */
public class HttpRepositoryAnswerTest {

    /** A transport that answers every JSON post with the same body. */
    private static HttpProductRepository answering(String body) {
        return new HttpProductRepository(new HttpTransport() {

            @Override
            public String postJson(String path, String json) {
                return body;
            }

            @Override
            public String postJsonNullable(String path, String json) {
                return body;
            }

            @Override
            public String postJsonPublic(String path, String json) {
                return body;
            }

            @Override
            public String postJsonWithAuth(String path, String json, String token) {
                return body;
            }

            @Override
            public String getJson(String path) {
                return body;
            }

            @Override
            public byte[] getBytes(String path) {
                return new byte[0];
            }

            @Override
            public boolean putBytes(String path, byte[] data) {
                return false;
            }
        }, new ProductCodec());
    }

    @Test
    public void anAnswerWithoutWhatTheCallBrings_fails() {
        var stranger = answering("{\"status\":\"ok\"}");

        assertThrows(BusinessException.class, () -> stranger.fetch(new ProductCriteria()));
        assertThrows(BusinessException.class, () -> stranger.fetchPage(new ProductCriteria(), 0, 10));
        assertThrows(BusinessException.class, () -> stranger.count(new ProductCriteria()));
        assertThrows(BusinessException.class, () -> stranger.insert(new Product()
                .withName("x")));
        assertThrows(BusinessException.class, () -> stranger.update(new Product()
                .withId(1L)
                .withName("x"), null, null));
        assertThrows(BusinessException.class, () -> stranger.delete(new ProductCriteria().withProductId(1L)));
    }

    @Test
    public void theApisOwnAnswers_areRead() {
        assertEquals(0, answering("{\"items\":[]}").fetch(new ProductCriteria())
                .size());
        assertEquals(3, answering("{\"count\":3}").count(new ProductCriteria()));
        assertEquals(false, answering("{\"success\":false}").update(new Product()
                .withId(1L)
                .withName("x"), null, null));
    }
}
