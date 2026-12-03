package br.com.wdc.store.presentation.presenter.restricted.cart.calls;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import br.com.wdc.framework.domain.projection.ProjectionValues;
import br.com.wdc.framework.domain.resource.ResourceQuery;
import br.com.wdc.store.domain.product.Product;
import br.com.wdc.store.domain.product.ProductCriteria;
import br.com.wdc.store.domain.product.ProductRepository;

/**
 * What each of the products costs now, by product id, in one read. A product that no longer exists is not in the
 * answer.
 */
public class ProductPricesQuery extends ResourceQuery<Map<Long, Double>> {

    private Collection<Long> productIds = List.of();

    public ProductPricesQuery withProductIds(Collection<Long> productIds) {
        this.productIds = productIds;
        return this;
    }

    @Override
    public Map<Long, Double> run() {
        var ids = new LinkedHashSet<>(this.productIds);
        var prices = new LinkedHashMap<Long, Double>();
        if (ids.isEmpty()) {
            return prices;
        }
        var pv = ProjectionValues.INSTANCE;
        var criteria = new ProductCriteria()
                .withProjection(new Product()
                        .withId(pv.i64)
                        .withPrice(pv.f64));
        criteria.productId().in(List.copyOf(ids));
        for (var product : ProductRepository.BEAN.get().fetch(criteria, 0, ids.size())) {
            if (product.id() != null && product.price() != null) {
                prices.put(product.id(), product.price());
            }
        }
        return prices;
    }
}
