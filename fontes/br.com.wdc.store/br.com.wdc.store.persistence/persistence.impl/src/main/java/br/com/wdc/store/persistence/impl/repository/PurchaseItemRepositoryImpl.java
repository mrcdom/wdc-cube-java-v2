package br.com.wdc.store.persistence.impl.repository;

import static br.com.wdc.framework.domain.repository.Repository.changed;
import static br.com.wdc.store.persistence.impl.scheme.Sequences.SQ_PURCHASEITEM;
import static br.com.wdc.store.persistence.impl.scheme.tables.EnProduct.EN_PRODUCT;
import static br.com.wdc.store.persistence.impl.scheme.tables.EnPurchase.EN_PURCHASE;
import static br.com.wdc.store.persistence.impl.scheme.tables.EnPurchaseitem.EN_PURCHASEITEM;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;

import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.SortField;
import org.jooq.impl.DSL;

import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.framework.domain.repository.RowCap;
import br.com.wdc.framework.jooq.CriterionTranslator;
import br.com.wdc.framework.jooq.JsonChildQueryBuilder;
import br.com.wdc.framework.jooq.JsonQuery;
import br.com.wdc.framework.jooq.JsonQueryBuilder;
import br.com.wdc.store.domain.purchaseitem.PurchaseItem;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemCriteria;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemRepository;
import br.com.wdc.store.persistence.impl.scheme.tables.EnPurchaseitem;
import br.com.wdc.store.persistence.impl.util.BaseRepositoryImpl;

public class PurchaseItemRepositoryImpl extends BaseRepositoryImpl  implements PurchaseItemRepository {

    // @formatter:off
    public static final JsonQuery<PurchaseItem, EnPurchaseitem> QUERY = new JsonQueryBuilder<PurchaseItem, EnPurchaseitem>()
            .setAlias("pi")
            .setBeanFactory(PurchaseItem::new)
            .setTableFactory(EN_PURCHASEITEM::as)
            .setDSLContextSupplier(PurchaseItemRepositoryImpl::dsl)
            .setOrdering(PurchaseItemRepositoryImpl::orderingOf)
            .setProjectionCheck(PurchaseItemRepositoryImpl::checkProjection)
            .addI64("id", pi -> pi.id(), (pi, v) -> pi.withId(v), t -> t.ID)
            .addI32("amount", pi -> pi.amount(), (pi, v) -> pi.withAmount(v), t -> t.AMOUNT)
            .addF64("price", pi -> pi.price(), (pi, v) -> pi.withPrice(v), t -> t.PRICE)
            .lazy(qb -> { qb
            	.addBeanField("purchase", pi -> pi.purchase(), (pi, v) -> pi.withPurchase(v), PurchaseRepositoryImpl.QUERY, cq -> {
            		var enPurchaseItem = cq.getSuperTable();
            		var enPurchase = cq.getChildTable();
            		
            		cq.dsl().where()
            			.and(enPurchase.ID.eq(enPurchaseItem.PURCHASEID))
            			.and(PurchaseRepositoryImpl.applyConditions(cq));
            	},
            	key -> key.addI64("id", t -> t.PURCHASEID))
            	.addBeanField("product", pi -> pi.product(), (pi, v) -> pi.withProduct(v), ProductRepositoryImpl.QUERY, cq -> {
            		var enPurchaseItem = cq.getSuperTable();
            		var enProduct = cq.getChildTable();
            		
            		cq.dsl().where()
            			.and(enProduct.ID.eq(enPurchaseItem.PRODUCTID))
            			.and(ProductRepositoryImpl.applyConditions(cq));
            	},
            	key -> key.addI64("id", t -> t.PRODUCTID));
            })
            .build();
    // @frmatter:on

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
    /**
     * What a query that starts from the items must not be asked for: an item's purchase does not bring its items. The
     * purchase is the way back of the purchase's items, so each of the N items would carry all N — and from there the
     * way round could be followed again, any number of times. (The repository of purchases says the same of the
     * queries that start from it.)
     */
    private static void checkProjection(PurchaseItem projection) {
        var purchase = projection.purchase();
        if (purchase != null && purchase.items() != null && !purchase.items()
                .isEmpty()) {
            throw new InvalidRequestException("An item's purchase does not bring the purchase's items");
        }
    }

    public static List<SortField<?>> orderingOf(EnPurchaseitem t, Object criteriaObj) {
        if (!(criteriaObj instanceof PurchaseItemCriteria criteria) || criteria.orderBy() == null) {
            return List.of(t.ID.asc()); // none asked for: by key — a slice of rows in no order is no page
        }
        return switch (criteria.orderBy()) {
        case OLDEST_FIRST -> List.of(t.ID.asc());
        case NEWEST_FIRST -> List.of(t.ID.desc());
        case MOST_EXPENSIVE_FIRST -> List.of(t.PRICE.desc(), t.ID.asc());
        case LARGEST_QUANTITY_FIRST -> List.of(t.AMOUNT.desc(), t.ID.asc());
        };
    }

    // :: Query helpers
    
    public static Condition applyConditions(JsonChildQueryBuilder<?, EnPurchaseitem> cq) {
    	if (cq.getCriteria() instanceof PurchaseItemCriteria purchaseItemCriteria) {
    	    return new ApplyConditions(cq.getChildTable()).apply(purchaseItemCriteria);
    	}
    	return DSL.noCondition();
    }

    private static Condition applyConditions(EnPurchaseitem t, PurchaseItemCriteria criteria) {
        return new ApplyConditions(t).apply(criteria);
    }

    // :: PurchaseItemRepository implementation

    @Override
    public boolean insert(PurchaseItem item) {
        return insertRow(dsl(), item);
    }

    /**
     * Inserts the item — on its own, or as part of a new purchase ({@code PurchaseRepositoryImpl.insert}).
     *
     * <p>
     * <b>The price is decided here, on the server.</b> The item is recorded with the price of its product, read by a
     * subquery in the same {@code INSERT}, so it is the price at the moment the row is written; a price the item
     * carries is not used, whoever sent it. The REST data policy does not let a customer send one at all. The price
     * recorded comes back through {@code RETURNING} and is put on the item.
     * </p>
     * <p>
     * Like every write, it belongs in a transaction: H2 renders {@code RETURNING} as
     * {@code SELECT ... FROM FINAL TABLE (INSERT ...)}, which, failing a foreign key in autocommit, throws and still
     * keeps the row. In a transaction the failure rolls it back.
     * </p>
     */
    static boolean insertRow(DSLContext dsl, PurchaseItem item) {
        decimal(item.price()); // not used, but a price no column holds is refused as everywhere else
        if (item.id() == null) {
            item.withId(dsl.nextval(SQ_PURCHASEITEM));
        }

        var step = dsl.insertInto(EN_PURCHASEITEM)
                .set(EN_PURCHASEITEM.ID, item.id());

        if (item.purchase() != null && item.purchase().id() != null) {
            step.set(EN_PURCHASEITEM.PURCHASEID, item.purchase().id());
        }
        if (item.product() != null && item.product().id() != null) {
            step.set(EN_PURCHASEITEM.PRODUCTID, item.product().id());
        }
        if (item.amount() != null) {
            requireAtLeastOne(item.amount());
            step.set(EN_PURCHASEITEM.AMOUNT, item.amount());
        }
        var price = priceOf(item);
        if (price != null) {
            step.set(EN_PURCHASEITEM.PRICE, price);
        }

        var inserted = step.returning(EN_PURCHASEITEM.PRICE)
                .fetchOne();
        if (inserted == null) {
            return false;
        }
        var recorded = inserted.get(EN_PURCHASEITEM.PRICE);
        item.withPrice(recorded == null ? null : recorded.doubleValue());
        return true;
    }

    /** The price of a new item: its product's, as a subquery; {@code null} without a product. */
    private static Field<BigDecimal> priceOf(PurchaseItem item) {
        if (item.product() == null || item.product().id() == null) {
            return null;
        }
        return productPrice(DSL.val(item.product().id()));
    }

    private static Field<BigDecimal> productPrice(Field<Long> productId) {
        return DSL.field(DSL.select(EN_PRODUCT.PRICE)
                .from(EN_PRODUCT)
                .where(EN_PRODUCT.ID.eq(productId)));
    }

    @Override
    public boolean update(PurchaseItem newBean, PurchaseItem oldBean, PurchaseItem projection) {
        if (newBean == null) {
            throw new InvalidRequestException("update of PurchaseItem without the new state");
        }

        if (newBean.id() == null) {
            throw new InvalidRequestException("update of PurchaseItem without the key (id)");
        }

        if (projection == null) {
            projection = this.newProjection();
            if (oldBean == null) {
                oldBean = new PurchaseItem(); // neither a projection nor the old state: the fields with a value
            }
        }

        if (changed(newBean, oldBean, projection, PurchaseItem::price)) {
            decimal(newBean.price()); // not written, but a price asked for that no column holds is refused
        }

        var dsl = dsl();
        var step = dsl.update(EN_PURCHASEITEM).set(EN_PURCHASEITEM.ID, newBean.id());

        boolean hasChanges = false;

        if (changed(newBean, oldBean, projection, PurchaseItem::purchaseId)) {
            step.set(EN_PURCHASEITEM.PURCHASEID, newBean.purchaseId());
            hasChanges = true;
        }
        var productChanged = changed(newBean, oldBean, projection, PurchaseItem::productId);
        if (productChanged) {
            step.set(EN_PURCHASEITEM.PRODUCTID, newBean.productId());
            hasChanges = true;
        }
        if (changed(newBean, oldBean, projection, pi -> pi.amount())) {
            requireAtLeastOne(newBean.amount());
            step.set(EN_PURCHASEITEM.AMOUNT, newBean.amount());
            hasChanges = true;
        }
        // The price is the product's, here too: an update that touches the price or the product recomputes it from
        // the product the row ends up with, and the value sent is not used.
        if (productChanged || changed(newBean, oldBean, projection, pi -> pi.price())) {
            step.set(EN_PURCHASEITEM.PRICE, productPrice(productChanged
                    ? DSL.val(newBean.productId())
                    : EN_PURCHASEITEM.PRODUCTID));
            hasChanges = true;
        }

        if (!hasChanges) {
            return false;
        }

        return step.where(EN_PURCHASEITEM.ID.eq(newBean.id())).execute() > 0;
    }

    @Override
    public int delete(PurchaseItemCriteria criteria) {
        // Items go by any of their fields (a purchase's, say), but not by none: empty criteria translate to
        // noCondition(), and the DELETE would wipe every item
        if (criteria == null || !(criteria.hasPurchaseItemId() || criteria.hasPurchaseId() || criteria.hasProductId()
                || criteria.hasAmount() || criteria.hasPrice() || criteria.hasUserId() || criteria.hasAnyOf())) {
            throw new InvalidRequestException("delete of PurchaseItem without any criterion");
        }
        return dsl().deleteFrom(EN_PURCHASEITEM)
                .where(applyConditions(EN_PURCHASEITEM, criteria))
                .execute();
    }

    @Override
    public int count(PurchaseItemCriteria criteria) {
        return dsl()
                .selectCount()
                .from(EN_PURCHASEITEM)
                .where(applyConditions(EN_PURCHASEITEM, criteria))
                .fetchOne()
                .value1();
    }

    @Override
    public List<PurchaseItem> fetch(PurchaseItemCriteria criteria, int offset, int limit) {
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


    // :: Internal

    /** A line of a purchase has at least one unit: zero or fewer is no purchase (and would make a negative total). */
    private static void requireAtLeastOne(Integer amount) {
        if (amount != null && amount < 1) {
            throw new InvalidRequestException("amount: at least 1");
        }
    }

    private PurchaseItem projectionFrom(PurchaseItemCriteria criteria) {
        if (criteria != null && criteria.projection() != null) {
            var prj = criteria.projection();
            if (prj.id() == null) {
                prj.withId(0L);
            }
            return prj;
        }
        return this.newProjection();
    }
    
    static class ApplyConditions {

        EnPurchaseitem enPurchaseItem;

        ApplyConditions(EnPurchaseitem t) {
            this.enPurchaseItem = t;
        }

        /**
         * The conditions for the fields that are set.
         *
         * <p>
         * Walking the fields and assembling the {@code AND} live in {@link CriterionTranslator}; here is only what is
         * specific to the entity — the column of each field and, for {@code userId}, the fact that it is not a column
         * of this table. Empty criteria result in {@code noCondition()}, not in a false condition.
         * </p>
         */
        public Condition apply(PurchaseItemCriteria criteria) {
            if (criteria == null) {
                return DSL.noCondition();
            }
            return CriterionTranslator.and(Arrays.asList(
                    CriterionTranslator.translate(this.enPurchaseItem.ID, criteria.purchaseItemId()),
                    CriterionTranslator.translate(this.enPurchaseItem.PURCHASEID, criteria.purchaseId()),
                    CriterionTranslator.translate(this.enPurchaseItem.PRODUCTID, criteria.productId()),
                    CriterionTranslator.translate(this.enPurchaseItem.AMOUNT, criteria.amount()),
                    CriterionTranslator.translate(this.enPurchaseItem.PRICE, criteria.price(), BaseRepositoryImpl::decimal),
                    existsPurchaseOfUser(criteria),
                    CriterionTranslator.anyOf(criteria.anyOf(), this::apply)));
        }

        /**
         * Items whose purchases belong to the requested user.
         *
         * <p>
         * The user owns the purchase, not the item: the condition applies to {@code EN_PURCHASE}, correlated by the
         * foreign key. For whoever builds the filter, it is still a field like the others.
         * </p>
         */
        private Condition existsPurchaseOfUser(PurchaseItemCriteria criteria) {
            if (!criteria.hasUserId()) {
                return null;
            }
            var onUser = CriterionTranslator.translate(EN_PURCHASE.USERID, criteria.userId());
            if (onUser == null) {
                return null;
            }
            return DSL.exists(DSL.selectOne()
                    .from(EN_PURCHASE)
                    .where(EN_PURCHASE.ID.eq(this.enPurchaseItem.PURCHASEID))
                    .and(onUser));
        }
    }
}
