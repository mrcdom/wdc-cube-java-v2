package br.com.wdc.store.persistence.client;

import br.com.wdc.framework.commons.http.HttpTransport;
import br.com.wdc.framework.domain.codec.ModelCodec;
import br.com.wdc.store.domain.purchase.Purchase;
import br.com.wdc.store.domain.purchase.PurchaseCriteria;
import br.com.wdc.store.domain.purchase.PurchaseRepository;

public class HttpPurchaseRepository extends HttpRepository<Purchase, PurchaseCriteria, Long> implements PurchaseRepository {

    public HttpPurchaseRepository(HttpTransport transport, ModelCodec<Purchase, PurchaseCriteria> codec) {
        super(transport, codec, "/api/repo/purchase");
    }

    /** The date as recorded, and each item's key and price, which the server decides: in the order they were sent. */
    @Override
    protected void adoptRecorded(Purchase purchase, Purchase recorded) {
        purchase.withBuyDate(recorded.buyDate());
        var sent = purchase.items();
        var answered = recorded.items();
        if (sent == null || answered == null || sent.size() != answered.size()) {
            return;
        }
        for (int i = 0; i < sent.size(); i++) {
            var item = sent.get(i);
            item.withId(answered.get(i)
                    .id())
                    .withPrice(answered.get(i)
                            .price())
                    .withPurchase(purchase);
        }
    }
}
