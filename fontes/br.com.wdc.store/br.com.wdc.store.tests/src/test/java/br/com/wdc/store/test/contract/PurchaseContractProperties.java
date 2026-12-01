package br.com.wdc.store.test.contract;

import static br.com.wdc.store.test.contract.ContractRun.text;
import static br.com.wdc.store.test.contract.Gen.label;
import static br.com.wdc.store.test.contract.Gen.limits;
import static br.com.wdc.store.test.contract.Gen.offsets;
import static br.com.wdc.store.test.contract.Gen.orderOrNone;
import static br.com.wdc.store.test.contract.Gen.prices;
import static br.com.wdc.store.test.contract.Gen.refs;
import static br.com.wdc.store.test.contract.Gen.weighted;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import br.com.wdc.framework.domain.projection.ProjectionValues;
import br.com.wdc.store.domain.product.Product;
import br.com.wdc.store.domain.product.ProductCriteria;
import br.com.wdc.store.domain.product.ProductRepository;
import br.com.wdc.store.domain.purchase.Purchase;
import br.com.wdc.store.domain.purchase.PurchaseCriteria;
import br.com.wdc.store.domain.purchase.PurchaseRepository;
import br.com.wdc.store.domain.purchaseitem.PurchaseItem;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemCriteria;
import br.com.wdc.store.domain.purchaseitem.PurchaseItemRepository;
import br.com.wdc.store.domain.user.User;
import br.com.wdc.store.domain.user.UserCriteria;
import br.com.wdc.store.domain.user.UserRepository;
import br.com.wdc.store.test.contract.Gen.Ref;
import br.com.wdc.store.test.util.TestEnvironment;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.lifecycle.AfterContainer;
import net.jqwik.api.lifecycle.BeforeContainer;

/**
 * The purchase and purchase item repositories answer the same through the REST API as they do locally (see
 * {@link ProductContractProperties}): the two together, since an item belongs to a purchase and a purchase is read
 * with its items.
 */
class PurchaseContractProperties {

    private static TestEnvironment env;

    @BeforeContainer
    static void start() {
        env = new TestEnvironment(TestEnvironment.Mode.REST);
        env.start();
    }

    @AfterContainer
    static void stop() {
        env.stop();
    }

    /** The repositories of one side, and the ids each kind of row appeared with. */
    record Side(PurchaseRepository purchases, PurchaseItemRepository items, List<Long> userIds, List<Long> productIds,
            List<Long> purchaseIds, List<Long> itemIds) {
    }

    @Property(tries = 200)
    void localAndRestAgree(@ForAll("operations") List<Op> operations) {
        env.resetDatabase();
        var local = run(ContractRun.local(), PurchaseRepository.BEAN.get(), PurchaseItemRepository.BEAN.get(), operations);
        env.resetDatabase();
        var rest = run(ContractRun.rest(), env.purchaseRepo(), env.purchaseItemRepo(), operations);
        ContractRun.assertAgree(local, rest);
    }

    private static ContractRun run(ContractRun run, PurchaseRepository purchases, PurchaseItemRepository items, List<Op> operations) {
        // Users and products are read on the server: their ids are the same on both sides after the reset
        var userIds = new ArrayList<Long>();
        for (var u : UserRepository.BEAN.get().fetch(new UserCriteria()
                .withOrderBy(UserCriteria.OrderBy.OLDEST_FIRST))) {
            userIds.add(u.id());
        }
        var productIds = new ArrayList<Long>();
        for (var p : ProductRepository.BEAN.get().fetch(new ProductCriteria()
                .withOrderBy(ProductCriteria.OrderBy.OLDEST_FIRST))) {
            productIds.add(p.id());
        }
        var side = new Side(purchases, items, userIds, productIds, new ArrayList<>(), new ArrayList<>());
        for (var p : purchases.fetch(new PurchaseCriteria()
                .withOrderBy(PurchaseCriteria.OrderBy.OLDEST_FIRST))) {
            side.purchaseIds().add(p.id());
        }
        for (var i : items.fetch(new PurchaseItemCriteria()
                .withOrderBy(PurchaseItemCriteria.OrderBy.OLDEST_FIRST))) {
            side.itemIds().add(i.id());
        }

        for (var op : operations) {
            run.record(op.toString(), () -> op.apply(side));
        }
        run.record("final purchases", () -> String.join("\n    ", purchases.fetch(new PurchaseCriteria()
                .withOrderBy(PurchaseCriteria.OrderBy.OLDEST_FIRST)
                .withProjection(deepPurchase())).stream().map(p -> render(p, side)).toList()));
        run.record("final items", () -> String.join("\n    ", items.fetch(new PurchaseItemCriteria()
                .withOrderBy(PurchaseItemCriteria.OrderBy.OLDEST_FIRST)
                .withProjection(deepItem())).stream().map(i -> render(i, side)).toList()));
        return run;
    }

    // :: Projections and rendering

    static PurchaseItem deepItem() {
        var pv = ProjectionValues.INSTANCE;
        return new PurchaseItem()
                .withId(pv.i64)
                .withAmount(pv.i32)
                .withPrice(pv.f64)
                .withPurchase(new Purchase()
                        .withId(pv.i64))
                .withProduct(new Product()
                        .withId(pv.i64)
                        .withName(pv.str));
    }

    static Purchase deepPurchase() {
        var pv = ProjectionValues.INSTANCE;
        return new Purchase()
                .withId(pv.i64)
                .withBuyDate(pv.offsetDateTime)
                .withUser(new User()
                        .withId(pv.i64)
                        .withName(pv.str))
                .withItems(pv.singletonList(deepItem(), new PurchaseItemCriteria()
                        .withOrderBy(PurchaseItemCriteria.OrderBy.OLDEST_FIRST)));
    }

    static String render(Purchase p, Side side) {
        var items = p.items() == null ? "null" : p.items().stream().map(i -> render(i, side)).toList().toString();
        return "Purchase{id=" + label(p.id(), side.purchaseIds()) + ", buyDate=" + dateOf(p.buyDate()) + ", user="
                + (p.user() == null ? "null" : label(p.user().id(), side.userIds()) + "/" + text(p.user().name()))
                + ", items=" + items + "}";
    }

    static String render(PurchaseItem i, Side side) {
        return "Item{id=" + label(i.id(), side.itemIds()) + ", amount=" + i.amount() + ", price=" + i.price()
                + ", purchase=" + (i.purchase() == null ? "null" : label(i.purchase().id(), side.purchaseIds()))
                + ", product=" + (i.product() == null ? "null"
                        : label(i.product().id(), side.productIds()) + "/" + text(i.product().name()))
                + "}";
    }

    // :: Operations

    sealed interface Op {
        String apply(Side side);
    }

    enum UpdateMode {
        ONLY_VALUES, AGAINST_OLD_STATE, WITH_PROJECTION
    }

    /**
     * A purchase inserted without a date is dated by the server when recorded: the two sides record it a few
     * milliseconds apart, so a date of the last minutes reads as "now".
     */
    static String dateOf(OffsetDateTime date) {
        if (date != null && Math.abs(java.time.Duration.between(date, OffsetDateTime.now())
                .toMinutes()) < 5) {
            return "now";
        }
        return String.valueOf(date);
    }

    record InsertPurchase(Ref user, OffsetDateTime buyDate) implements Op {
        public String apply(Side side) {
            var purchase = new Purchase()
                    .withBuyDate(buyDate)
                    .withUser(user == null ? null : new User()
                            .withId(user.resolve(side.userIds())));
            boolean ok = side.purchases().insert(purchase);
            if (ok && purchase.id() != null) {
                side.purchaseIds().add(purchase.id());
            }
            return ok + " id=" + label(purchase.id(), side.purchaseIds());
        }
    }

    record UpdatePurchase(Ref ref, Ref user, OffsetDateTime buyDate, UpdateMode mode, int mask) implements Op {
        public String apply(Side side) {
            var id = ref.resolve(side.purchaseIds());
            var purchase = new Purchase()
                    .withId(id)
                    .withBuyDate(buyDate)
                    .withUser(user == null ? null : new User()
                            .withId(user.resolve(side.userIds())));
            var repo = side.purchases();
            return switch (mode) {
                case ONLY_VALUES -> String.valueOf(repo.update(purchase));
                case AGAINST_OLD_STATE -> String.valueOf(repo.update(purchase, repo.fetchById(id, null)));
                case WITH_PROJECTION -> {
                    var pv = ProjectionValues.INSTANCE;
                    yield String.valueOf(repo.update(purchase, null, new Purchase()
                            .withId((mask & 1) != 0 ? pv.i64 : null)
                            .withBuyDate((mask & 2) != 0 ? pv.offsetDateTime : null)
                            .withUser((mask & 4) != 0 ? new User()
                                    .withId(pv.i64) : null)));
                }
            };
        }
    }

    enum PurchaseKey {
        PURCHASE_ID, USER_ID, PRODUCT_ID
    }

    record DeletePurchases(PurchaseKey key, Ref ref) implements Op {
        public String apply(Side side) {
            var c = new PurchaseCriteria();
            switch (key) {
                case PURCHASE_ID -> c.withPurchaseId(ref.resolve(side.purchaseIds()));
                case USER_ID -> c.withUserId(ref.resolve(side.userIds()));
                case PRODUCT_ID -> c.withProductId(ref.resolve(side.productIds()));
            }
            return String.valueOf(side.purchases().delete(c));
        }
    }

    record InsertItem(Ref purchase, Ref product, Integer amount, Double price) implements Op {
        public String apply(Side side) {
            var item = new PurchaseItem()
                    .withAmount(amount)
                    .withPrice(price)
                    .withPurchase(purchase == null ? null : new Purchase()
                            .withId(purchase.resolve(side.purchaseIds())))
                    .withProduct(product == null ? null : new Product()
                            .withId(product.resolve(side.productIds())));
            boolean ok = side.items().insert(item);
            if (ok && item.id() != null) {
                side.itemIds().add(item.id());
            }
            return ok + " id=" + label(item.id(), side.itemIds());
        }
    }

    record UpdateItem(Ref ref, Ref purchase, Ref product, Integer amount, Double price, UpdateMode mode, int mask)
            implements Op {
        public String apply(Side side) {
            var id = ref.resolve(side.itemIds());
            var item = new PurchaseItem()
                    .withId(id)
                    .withAmount(amount)
                    .withPrice(price)
                    .withPurchase(purchase == null ? null : new Purchase()
                            .withId(purchase.resolve(side.purchaseIds())))
                    .withProduct(product == null ? null : new Product()
                            .withId(product.resolve(side.productIds())));
            var repo = side.items();
            return switch (mode) {
                case ONLY_VALUES -> String.valueOf(repo.update(item));
                case AGAINST_OLD_STATE -> String.valueOf(repo.update(item, repo.fetchById(id, null)));
                case WITH_PROJECTION -> {
                    var pv = ProjectionValues.INSTANCE;
                    yield String.valueOf(repo.update(item, null, new PurchaseItem()
                            .withId((mask & 1) != 0 ? pv.i64 : null)
                            .withAmount((mask & 2) != 0 ? pv.i32 : null)
                            .withPrice((mask & 4) != 0 ? pv.f64 : null)
                            .withPurchase((mask & 8) != 0 ? new Purchase()
                                    .withId(pv.i64) : null)
                            .withProduct((mask & 16) != 0 ? new Product()
                                    .withId(pv.i64) : null)));
                }
            };
        }
    }

    enum ItemKey {
        ITEM_ID, PURCHASE_ID, PRODUCT_ID, USER_ID
    }

    record DeleteItems(ItemKey key, Ref ref) implements Op {
        public String apply(Side side) {
            return String.valueOf(side.items().delete(itemCriteria(key, ref, side)));
        }
    }

    static PurchaseItemCriteria itemCriteria(ItemKey key, Ref ref, Side side) {
        var c = new PurchaseItemCriteria();
        switch (key) {
            case ITEM_ID -> c.withPurchaseItemId(ref.resolve(side.itemIds()));
            case PURCHASE_ID -> c.withPurchaseId(ref.resolve(side.purchaseIds()));
            case PRODUCT_ID -> c.withProductId(ref.resolve(side.productIds()));
            case USER_ID -> c.withUserId(ref.resolve(side.userIds()));
        }
        return c;
    }

    record FetchPurchase(Ref ref, int itemsOffset, int itemsLimit, PurchaseItemCriteria.OrderBy itemsOrder)
            implements Op {
        public String apply(Side side) {
            var pv = ProjectionValues.INSTANCE;
            var projection = deepPurchase()
                    .withItems(pv.singletonList(deepItem(), new PurchaseItemCriteria()
                            .withOrderBy(itemsOrder))
                            .withOffset(itemsOffset)
                            .withLimit(itemsLimit));
            var p = side.purchases().fetchById(ref.resolve(side.purchaseIds()), projection);
            return p == null ? "null" : render(p, side);
        }
    }

    enum PurchaseFilter {
        USER_ID, PRODUCT_ID, BUY_DATE_BETWEEN, BUY_DATE_LT, PURCHASE_ID_IN
    }

    record SearchPurchases(PurchaseFilter filter, List<Ref> refs, OffsetDateTime a, OffsetDateTime b,
            PurchaseCriteria.OrderBy order, int offset, int limit) implements Op {
        PurchaseCriteria criteria(Side side) {
            var c = new PurchaseCriteria()
                    .withOrderBy(order);
            var first = refs.isEmpty() ? new Ref(-1) : refs.get(0);
            switch (filter) {
                case USER_ID -> c.withUserId(first.resolve(side.userIds()));
                case PRODUCT_ID -> c.withProductId(first.resolve(side.productIds()));
                case BUY_DATE_BETWEEN -> c.buyDate().between(a, b);
                case BUY_DATE_LT -> c.buyDate().lt(a);
                case PURCHASE_ID_IN -> c.purchaseId().in(refs.stream().map(r -> r.resolve(side.purchaseIds()))
                        .toList());
            }
            return c;
        }

        public String apply(Side side) {
            var found = side.purchases().fetch(criteria(side)
                    .withProjection(deepPurchase()), offset, limit).stream().map(p -> render(p, side)).toList();
            return "count=" + side.purchases().count(criteria(side)) + " " + found;
        }
    }

    enum ItemFilter {
        AMOUNT_GT, PRICE_BETWEEN, KEY
    }

    record SearchItems(ItemFilter filter, ItemKey key, Ref ref, Integer amount, Double a, Double b,
            PurchaseItemCriteria.OrderBy order, int offset, int limit) implements Op {
        PurchaseItemCriteria criteria(Side side) {
            var c = filter == ItemFilter.KEY ? itemCriteria(key, ref, side) : new PurchaseItemCriteria();
            c.withOrderBy(order);
            switch (filter) {
                case AMOUNT_GT -> c.amount().gt(amount);
                case PRICE_BETWEEN -> c.price().between(a, b);
                case KEY -> {
                }
            }
            return c;
        }

        public String apply(Side side) {
            var found = side.items().fetch(criteria(side)
                    .withProjection(deepItem()), offset, limit).stream().map(i -> render(i, side)).toList();
            return "count=" + side.items().count(criteria(side)) + " " + found;
        }
    }

    // :: Generators

    @Provide
    Arbitrary<List<Op>> operations() {
        return Arbitraries.frequencyOf(
                weighted(4, insertPurchase()),
                weighted(2, updatePurchase()),
                weighted(1, deletePurchases()),
                weighted(5, insertItem()),
                weighted(3, updateItem()),
                weighted(1, deleteItems()),
                weighted(2, fetchPurchase()),
                weighted(2, searchPurchases()),
                weighted(2, searchItems()))
                .list()
                .ofMinSize(1)
                .ofMaxSize(14);
    }

    static Arbitrary<Ref> refOrNone() {
        return refs().injectNull(0.1);
    }

    static Arbitrary<OffsetDateTime> dates() {
        var ordinary = Combinators.combine(
                Arbitraries.integers()
                        .between(1990, 2060),
                Arbitraries.integers()
                        .between(1, 12),
                Arbitraries.integers()
                        .between(1, 28),
                Arbitraries.integers()
                        .between(0, 86_399),
                Arbitraries.integers()
                        .between(0, 999_999_999),
                Arbitraries.integers()
                        .between(-18 * 4, 18 * 4))
                .as((y, m, d, s, nanos, quarters) -> OffsetDateTime.of(LocalDateTime.of(y, m, d, 0, 0)
                        .plusSeconds(s)
                        .withNano(nanos), ZoneOffset.ofTotalSeconds(quarters * 15 * 60)));
        var edges = Arbitraries.of(
                OffsetDateTime.parse("1970-01-01T00:00:00Z"),
                OffsetDateTime.parse("2026-03-08T02:30:00-05:00"),
                OffsetDateTime.parse("2026-11-01T01:30:00-04:00"),
                OffsetDateTime.parse("1900-01-01T00:00:00+00:00"),
                OffsetDateTime.parse("0001-01-01T00:00:00Z"),
                OffsetDateTime.parse("9999-12-31T23:59:59.999999999Z"),
                OffsetDateTime.parse("2026-06-30T23:59:59.999999999+14:00"));
        return Arbitraries.frequencyOf(
                weighted(6, ordinary),
                weighted(2, edges),
                weighted(1, Arbitraries.just(null)));
    }

    static Arbitrary<Integer> amounts() {
        return Arbitraries.frequencyOf(
                weighted(6, Arbitraries.integers()
                        .between(1, 20)),
                weighted(2, Arbitraries.of(0, -1, Integer.MAX_VALUE, Integer.MIN_VALUE)),
                weighted(1, Arbitraries.just(null)));
    }

    static Arbitrary<Integer> masks() {
        return Arbitraries.integers()
                .between(0, 31);
    }

    static Arbitrary<Op> insertPurchase() {
        return Combinators.combine(refOrNone(), dates()).as(InsertPurchase::new);
    }

    static Arbitrary<Op> updatePurchase() {
        return Combinators.combine(refs(), refOrNone(), dates(), Arbitraries.of(UpdateMode.class), masks())
                .as(UpdatePurchase::new);
    }

    static Arbitrary<Op> deletePurchases() {
        return Combinators.combine(Arbitraries.of(PurchaseKey.class), refs()).as(DeletePurchases::new);
    }

    static Arbitrary<Op> insertItem() {
        return Combinators.combine(refOrNone(), refOrNone(), amounts(), prices()).as(InsertItem::new);
    }

    static Arbitrary<Op> updateItem() {
        return Combinators.combine(refs(), refOrNone(), refOrNone(), amounts(), prices(), Arbitraries.of(
                UpdateMode.class), masks()).as(UpdateItem::new);
    }

    static Arbitrary<Op> deleteItems() {
        return Combinators.combine(Arbitraries.of(ItemKey.class), refs()).as(DeleteItems::new);
    }

    static Arbitrary<Op> fetchPurchase() {
        return Combinators.combine(refs(), offsets(), limits(), orderOrNone(PurchaseItemCriteria.OrderBy.class))
                .as(FetchPurchase::new);
    }

    static Arbitrary<Op> searchPurchases() {
        return Combinators.combine(Arbitraries.of(PurchaseFilter.class), refs().list()
                .ofMaxSize(3), dates(), dates(), orderOrNone(PurchaseCriteria.OrderBy.class), offsets(), limits())
                .as(SearchPurchases::new);
    }

    record Slice(PurchaseItemCriteria.OrderBy order, int offset, int limit) {
    }

    static Arbitrary<Op> searchItems() {
        var slices = Combinators.combine(orderOrNone(PurchaseItemCriteria.OrderBy.class), offsets(), limits())
                .as(Slice::new);
        return Combinators.combine(Arbitraries.of(ItemFilter.class), Arbitraries.of(ItemKey.class), refs(), amounts(),
                prices(), prices(), slices)
                .as((f, k, r, amount, a, b, slice) -> new SearchItems(f, k, r, amount, a, b, slice.order(), slice
                        .offset(), slice.limit()));
    }
}
