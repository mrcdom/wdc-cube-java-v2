package br.com.wdc.store.persistence.impl.repository;

import static br.com.wdc.framework.domain.repository.Repository.changed;
import static br.com.wdc.store.persistence.impl.scheme.Sequences.SQ_PRODUCT;
import static br.com.wdc.store.persistence.impl.scheme.Tables.EN_PRODUCT;

import java.util.Arrays;
import java.util.List;

import org.jooq.Condition;
import org.jooq.SortField;
import org.jooq.impl.DSL;

import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.framework.domain.exception.NotFoundException;
import br.com.wdc.framework.domain.projection.ProjectionValues;
import br.com.wdc.framework.domain.repository.RowCap;
import br.com.wdc.framework.jooq.CriterionTranslator;
import br.com.wdc.framework.jooq.JsonChildQueryBuilder;
import br.com.wdc.framework.jooq.JsonQuery;
import br.com.wdc.framework.jooq.JsonQueryBuilder;
import br.com.wdc.framework.persistence.transaction.TransactionScope;
import br.com.wdc.store.domain.StoreTransactions;
import br.com.wdc.store.domain.product.Product;
import br.com.wdc.store.domain.product.ProductCriteria;
import br.com.wdc.store.domain.product.ProductRepository;
import br.com.wdc.store.persistence.impl.scheme.tables.EnProduct;
import br.com.wdc.store.persistence.impl.util.BaseRepositoryImpl;

public class ProductRepositoryImpl extends BaseRepositoryImpl implements ProductRepository {
    
    // @formatter:off
    public static final JsonQuery<Product, EnProduct> QUERY = new JsonQueryBuilder<Product, EnProduct>()
            .setAlias("p")
            .setBeanFactory(Product::new)
            .setTableFactory(EN_PRODUCT::as)
            .setDSLContextSupplier(ProductRepositoryImpl::dsl)
            .setOrdering(ProductRepositoryImpl::orderingOf)
            .addI64("id", p -> p.id(), (p, v) -> p.withId(v), t -> t.ID)
            .addStr("name", p -> p.name(), (p, v) -> p.withName(v), t -> t.NAME)
            .addF64("price", p -> p.price(), (p, v) -> p.withPrice(v), t -> t.PRICE)
            .addStr("description", p -> p.description(), (p, v) -> p.withDescription(v), t -> t.DESCRIPTION)
            .addBin("image", p -> p.image(), (p, v) -> p.withImage(v), t -> t.IMAGE)
            .build();
    // @formatter:on

    /**
     * Translates the requested ordering into {@code ORDER BY}, against the given table.
     *
     * <p>
     * This is where a provisioned ordering becomes columns: the criteria name the effect, and the choice of columns — and
     * of the tie-breaker — lives in the repository, which is what knows the schema. Every ordering by a non-unique field
     * breaks ties by the key; without that, two runs of the same query could return the rows in different orders.
     * </p>
     *
     * <p>
     * Takes {@code Object} because it is also called from another repository's child collection, where the criteria may
     * not be of this type — in that case, as with no order asked for, by key.
     * </p>
     */
    public static List<SortField<?>> orderingOf(EnProduct t, Object criteriaObj) {
        if (!(criteriaObj instanceof ProductCriteria criteria) || criteria.orderBy() == null) {
            return List.of(t.ID.asc()); // none asked for: by key — a slice of rows in no order is no page
        }
        return switch (criteria.orderBy()) {
        case OLDEST_FIRST -> List.of(t.ID.asc());
        case NEWEST_FIRST -> List.of(t.ID.desc());
        case NAME_A_TO_Z -> List.of(t.NAME.asc(), t.ID.asc());
        case CHEAPEST_FIRST -> List.of(t.PRICE.asc(), t.ID.asc());
        case MOST_EXPENSIVE_FIRST -> List.of(t.PRICE.desc(), t.ID.asc());
        };
    }

    // :: Query helpers

    public static Condition applyConditions(JsonChildQueryBuilder<?, EnProduct> cq) {
        if (cq.getCriteria() instanceof ProductCriteria productCriteria) {
            return new ApplyConditions(cq.getChildTable()).apply(productCriteria);
        }
        return DSL.noCondition();
    }

    private static Condition applyConditions(EnProduct t, ProductCriteria criteria) {
        return new ApplyConditions(t).apply(criteria);
    }

    // :: ProductRepository implementation

    @Override
    public boolean insert(Product product) {
        var price = decimal(product.price());
        var dsl = dsl();

        if (product.id() == null) {
            product.withId(dsl.nextval(SQ_PRODUCT));
        }

        var step = dsl.insertInto(EN_PRODUCT)
                .set(EN_PRODUCT.ID, product.id());

        if (product.name() != null) {
            step.set(EN_PRODUCT.NAME, product.name());
        }
        if (price != null) {
            step.set(EN_PRODUCT.PRICE, price);
        }
        if (product.description() != null) {
            // the bean keeps what is recorded
            product.withDescription(ProductDescriptions.sanitized(product.description()));
            step.set(EN_PRODUCT.DESCRIPTION, product.description());
        }
        if (imageOrNull(product.image()) != null) {
            step.set(EN_PRODUCT.IMAGE, product.image());
        }

        // the price as the column keeps it (2.675 is recorded as 2.68), so the bean holds what a fetch would read; like
        // every write, in a transaction (see PurchaseItemRepositoryImpl.insertRow on RETURNING in H2)
        var inserted = step.returning(EN_PRODUCT.PRICE)
                .fetchOne();
        if (inserted == null) {
            return false;
        }
        var recorded = inserted.get(EN_PRODUCT.PRICE);
        product.withPrice(recorded == null ? null : recorded.doubleValue());
        return true;
    }

    @Override
    public boolean update(Product newBean, Product oldBean, Product projection) {
        if (newBean == null) {
            throw new InvalidRequestException("update of Product without the new state");
        }

        if (newBean.id() == null) {
            throw new InvalidRequestException("update of Product without the key (id)");
        }

        if (projection == null) {
            // the image too: a field with a value is written, as through the API
            projection = this.newProjection()
                    .withImage(ProjectionValues.INSTANCE.bin);
            if (oldBean == null) {
                oldBean = new Product(); // neither a projection nor the old state: the fields with a value
            }
        }

        var dsl = dsl();
        var step = dsl.update(EN_PRODUCT).set(EN_PRODUCT.ID, newBean.id());

        boolean hasChanges = false;

        if (changed(newBean, oldBean, projection, p -> p.name())) {
            step.set(EN_PRODUCT.NAME, newBean.name());
            hasChanges = true;
        }
        if (changed(newBean, oldBean, projection, p -> p.price())) {
            step.set(EN_PRODUCT.PRICE, decimal(newBean.price()));
            hasChanges = true;
        }
        if (changed(newBean, oldBean, projection, p -> p.description())) {
            step.set(EN_PRODUCT.DESCRIPTION, ProductDescriptions.sanitized(newBean.description()));
            hasChanges = true;
        }
        var imageChanged = changed(newBean, oldBean, projection, p -> p.image());
        if (imageChanged) {
            step.set(EN_PRODUCT.IMAGE, imageOrNull(newBean.image()));
            hasChanges = true;
        }

        if (!hasChanges) {
            return false;
        }

        var updated = step.where(EN_PRODUCT.ID.eq(newBean.id())).execute() > 0;
        if (imageChanged) {
            afterCommit(() -> ProductImageCache.changed(newBean.id()));
        }
        return updated;
    }

    @Override
    public int delete(ProductCriteria criteria) {
        // The field always exists; what matters is whether it is set. Without this guard, empty criteria would
        // translate to noCondition() and the DELETE would wipe the whole table.
        if (criteria == null || !criteria.hasProductId()) {
            throw new InvalidRequestException("delete of Product without the key (id)");
        }

        var deleted = dsl()
                .deleteFrom(EN_PRODUCT)
                .where(applyConditions(EN_PRODUCT, criteria))
                .execute();
        afterCommit(ProductImageCache::changedAll);
        return deleted;
    }

    @Override
    public int count(ProductCriteria criteria) {
        return dsl().selectCount()
                .from(EN_PRODUCT)
                .where(applyConditions(EN_PRODUCT, criteria))
                .fetchOne()
                .value1();
    }

    @Override
    public List<Product> fetch(ProductCriteria criteria, int offset, int limit) {
        var queryLimit = RowCap.queryLimit(offset, limit);
        var prjBean = projectionFrom(criteria);

        return RowCap.fetched(limit, QUERY.fetchToList(prjBean, (t, q) -> {
            var cond = applyConditions(t, criteria);
            var step = q.where(cond);

            step.orderBy(orderingOf(t, criteria));

            step.limit(queryLimit);
            if (offset > 0) {
                step.offset(offset);
            }
        }));
    }


    @Override
    public byte[] fetchImage(Long productId) {
        requireKey(productId, "image of a product");
        var inTransaction = TransactionScope.isActive();
        if (!inTransaction) {
            var cached = ProductImageCache.get(productId);
            if (cached != null) {
                return cached;
            }
        }

        var generation = ProductImageCache.generation();
        var prjBean = new Product()
                .withId(0L)
                .withImage(new byte[0]);

        var product = QUERY.fetchOne(prjBean, (t, q) -> q.where(t.ID.eq(productId)));
        if (product == null) {
            throw new NotFoundException("Product not found: " + productId);
        }
        if (!inTransaction) {
            ProductImageCache.put(productId, product.image(), generation);
        }
        return product.image();
    }

    /** The cached image is dropped after the commit of the transaction that changed it (see {@link ProductImageCache}). */
    @Override
    public boolean updateImage(Long productId, byte[] image) {
        requireKey(productId, "image of a product");
        var updated = dsl()
                .update(EN_PRODUCT)
                .set(EN_PRODUCT.IMAGE, imageOrNull(image))
                .where(EN_PRODUCT.ID.eq(productId))
                .execute() > 0;
        afterCommit(() -> ProductImageCache.changed(productId));
        return updated;
    }

    /** An empty image is no image: both are stored as {@code NULL}, and read back as {@code null}. */
    private static byte[] imageOrNull(byte[] image) {
        return image == null || image.length == 0 ? null : image;
    }

    /**
     * Drops every cached image. For whoever writes the product table without this repository, such as the database
     * reset.
     */
    public static void clearImageCache() {
        ProductImageCache.changedAll();
    }

    /** Runs {@code task} after the commit of the current transaction, or at once without one. */
    private static void afterCommit(Runnable task) {
        var transactions = StoreTransactions.BEAN.get();
        if (transactions != null) {
            transactions.afterCommit(task);
        } else {
            task.run();
        }
    }

    // :: Internal

    private Product projectionFrom(ProductCriteria criteria) {
        if (criteria != null && criteria.projection() != null) {
            var prj = criteria.projection();
            // Always include id
            if (prj.id() == null) {
                prj.withId(0L);
            }
            return prj;
        }
        return this.newProjection();
    }

    static class ApplyConditions {

        EnProduct enProduct;

        ApplyConditions(EnProduct t) {
            this.enProduct = t;
        }

        /**
         * The conditions for the fields that are set.
         *
         * <p>
         * Walking the fields and assembling the {@code AND} live in {@link CriterionTranslator}; here is only what is
         * specific to the entity — the column of each field. Empty criteria result in {@code noCondition()}, not in a
         * false condition, which would turn "no filter" into "no results".
         * </p>
         */
        public Condition apply(ProductCriteria criteria) {
            if (criteria == null) {
                return DSL.noCondition();
            }
            return CriterionTranslator.and(Arrays.asList(
                    CriterionTranslator.translate(enProduct.ID, criteria.productId()),
                    CriterionTranslator.translate(enProduct.NAME, criteria.name()),
                    // The column is NUMERIC; the domain speaks Double. The conversion belongs to the field, not the
                    // operator, so it applies equally to eq, between and in.
                    CriterionTranslator.translate(enProduct.PRICE, criteria.price(), BaseRepositoryImpl::decimal),
                    CriterionTranslator.translate(enProduct.DESCRIPTION, criteria.description()),
                    CriterionTranslator.anyOf(criteria.anyOf(), this::apply)));
        }
    }
}
