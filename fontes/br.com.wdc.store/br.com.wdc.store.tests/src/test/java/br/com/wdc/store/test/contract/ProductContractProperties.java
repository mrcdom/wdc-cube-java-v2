package br.com.wdc.store.test.contract;

import static br.com.wdc.store.test.contract.ContractRun.bytes;
import static br.com.wdc.store.test.contract.ContractRun.text;
import static br.com.wdc.store.test.contract.Gen.label;
import static br.com.wdc.store.test.contract.Gen.limits;
import static br.com.wdc.store.test.contract.Gen.offsets;
import static br.com.wdc.store.test.contract.Gen.orderOrNone;
import static br.com.wdc.store.test.contract.Gen.prices;
import static br.com.wdc.store.test.contract.Gen.refs;
import static br.com.wdc.store.test.contract.Gen.texts;
import static br.com.wdc.store.test.contract.Gen.weighted;

import java.util.ArrayList;
import java.util.List;

import br.com.wdc.framework.domain.projection.ProjectionValues;
import br.com.wdc.store.domain.product.Product;
import br.com.wdc.store.domain.product.ProductCriteria;
import br.com.wdc.store.domain.product.ProductRepository;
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
 * The product repository answers the same through the REST API as it does locally: the same generated sequence of
 * operations runs against the server's repository and then, from the seed again, against the HTTP client, and every
 * answer and the final table must match.
 */
class ProductContractProperties {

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

    @Property(tries = 200)
    void localAndRestAgree(@ForAll("operations") List<Op> operations) {
        env.resetDatabase();
        var local = run(ContractRun.local(), ProductRepository.BEAN.get(), operations);
        env.resetDatabase();
        var rest = run(ContractRun.rest(), env.productRepo(), operations);
        ContractRun.assertAgree(local, rest);
    }

    private static ContractRun run(ContractRun run, ProductRepository repo, List<Op> operations) {
        var ids = new ArrayList<Long>();
        for (var p : repo.fetch(new ProductCriteria()
                .withOrderBy(ProductCriteria.OrderBy.OLDEST_FIRST))) {
            ids.add(p.id());
        }
        for (var op : operations) {
            run.record(op.toString(), () -> op.apply(repo, ids));
        }
        run.record("final table", () -> {
            var rows = new ArrayList<String>();
            for (var p : repo.fetch(new ProductCriteria()
                    .withOrderBy(ProductCriteria.OrderBy.OLDEST_FIRST))) {
                rows.add(render(p, ids) + " image=" + bytes(repo.fetchImage(p.id())));
            }
            return String.join("\n    ", rows);
        });
        return run;
    }

    // :: Operations

    sealed interface Op {
        String apply(ProductRepository repo, List<Long> ids);
    }

    record Values(String name, Double price, String description, byte[] image) {
        Product toProduct() {
            return new Product()
                    .withName(name)
                    .withPrice(price)
                    .withDescription(description)
                    .withImage(image);
        }

        @Override
        public String toString() {
            return "{name=" + text(name) + ", price=" + price + ", description=" + text(description) + ", image="
                    + bytes(image) + "}";
        }
    }

    /** The fields a projection marks: bit 0 id, 1 name, 2 price, 3 description, 4 image. */
    static Product projection(int mask) {
        var pv = ProjectionValues.INSTANCE;
        return new Product()
                .withId((mask & 1) != 0 ? pv.i64 : null)
                .withName((mask & 2) != 0 ? pv.str : null)
                .withPrice((mask & 4) != 0 ? pv.f64 : null)
                .withDescription((mask & 8) != 0 ? pv.str : null)
                .withImage((mask & 16) != 0 ? pv.bin : null);
    }

    record Insert(Values values) implements Op {
        public String apply(ProductRepository repo, List<Long> ids) {
            var product = values.toProduct();
            boolean ok = repo.insert(product);
            if (ok && product.id() != null) {
                ids.add(product.id());
            }
            return ok + " id=" + label(product.id(), ids);
        }
    }

    enum UpdateMode {
        ONLY_VALUES, AGAINST_OLD_STATE, WITH_PROJECTION
    }

    record Update(Ref ref, Values values, UpdateMode mode, int mask) implements Op {
        public String apply(ProductRepository repo, List<Long> ids) {
            var id = ref.resolve(ids);
            var product = values.toProduct()
                    .withId(id);
            return switch (mode) {
                case ONLY_VALUES -> String.valueOf(repo.update(product));
                case AGAINST_OLD_STATE -> String.valueOf(repo.update(product, repo.fetchById(id, null)));
                case WITH_PROJECTION -> String.valueOf(repo.update(product, null, projection(mask)));
            };
        }
    }

    record UpdateImage(Ref ref, byte[] image) implements Op {
        public String apply(ProductRepository repo, List<Long> ids) {
            return String.valueOf(repo.updateImage(ref.resolve(ids), image));
        }

        @Override
        public String toString() {
            return "UpdateImage[" + ref + ", " + bytes(image) + "]";
        }
    }

    record Delete(Ref ref) implements Op {
        public String apply(ProductRepository repo, List<Long> ids) {
            return String.valueOf(repo.delete(new ProductCriteria()
                    .withProductId(ref.resolve(ids))));
        }
    }

    record FetchById(Ref ref, int mask) implements Op {
        public String apply(ProductRepository repo, List<Long> ids) {
            var p = repo.fetchById(ref.resolve(ids), mask == 0 ? null : projection(mask));
            return p == null ? "null" : render(p, ids);
        }
    }

    record FetchImage(Ref ref) implements Op {
        public String apply(ProductRepository repo, List<Long> ids) {
            return bytes(repo.fetchImage(ref.resolve(ids)));
        }
    }

    enum Filter {
        NAME_CONTAINING, NAME_STARTING_WITH, NAME_ILIKE, DESCRIPTION_CONTAINING, PRICE_BETWEEN, PRICE_GT, ID_NE, ID_IN
    }

    record Search(Filter filter, String fragment, Double a, Double b, List<Ref> refs, ProductCriteria.OrderBy order,
            int offset, int limit) implements Op {

        ProductCriteria criteria(List<Long> ids) {
            var c = new ProductCriteria()
                    .withOrderBy(order);
            switch (filter) {
                case NAME_CONTAINING -> c.name().containing(fragment);
                case NAME_STARTING_WITH -> c.name().startingWith(fragment);
                case NAME_ILIKE -> c.name().ilike(fragment);
                case DESCRIPTION_CONTAINING -> c.description().containing(fragment);
                case PRICE_BETWEEN -> c.price().between(a, b);
                case PRICE_GT -> c.price().gt(a);
                case ID_NE -> c.productId().ne(refs.isEmpty() ? null : refs.get(0).resolve(ids));
                case ID_IN -> c.productId().in(refs.stream().map(r -> r.resolve(ids)).toList());
            }
            return c;
        }

        public String apply(ProductRepository repo, List<Long> ids) {
            var c = criteria(ids);
            var found = repo.fetch(c, offset, limit).stream().map(p -> render(p, ids)).toList();
            return "count=" + repo.count(criteria(ids)) + " " + found;
        }

        @Override
        public String toString() {
            return "Search[" + filter + " text=" + text(fragment) + " a=" + a + " b=" + b + " refs=" + refs + " order="
                    + order + " offset=" + offset + " limit=" + limit + "]";
        }
    }

    static String render(Product p, List<Long> ids) {
        return "Product{id=" + label(p.id(), ids) + ", name=" + text(p.name()) + ", price=" + p.price() + ", description="
                + text(p.description()) + ", image=" + bytes(p.image()) + "}";
    }

    // :: Generators

    @Provide
    Arbitrary<List<Op>> operations() {
        return Arbitraries.frequencyOf(
                weighted(4, insert()),
                weighted(4, update()),
                weighted(2, updateImage()),
                weighted(1, delete()),
                weighted(2, fetchById()),
                weighted(1, fetchImage()),
                weighted(3, search()))
                .list()
                .ofMinSize(1)
                .ofMaxSize(12);
    }

    static Arbitrary<byte[]> images() {
        var some = Arbitraries.bytes()
                .array(byte[].class)
                                .ofMaxSize(24);
        return Arbitraries.frequencyOf(
                weighted(4, some),
                weighted(1, Arbitraries.just(new byte[0])),
                weighted(2, Arbitraries.just(null)));
    }

    static Arbitrary<Values> values() {
        return Combinators.combine(texts(), prices(), texts(), images())
                .as(Values::new);
    }

    static Arbitrary<Op> insert() {
        return values().map(Insert::new);
    }

    static Arbitrary<Op> update() {
        return Combinators.combine(refs(), values(), Arbitraries.of(UpdateMode.class), Arbitraries.integers()
                .between(0, 31)).as(Update::new);
    }

    static Arbitrary<Op> updateImage() {
        return Combinators.combine(refs(), images())
                .as(UpdateImage::new);
    }

    static Arbitrary<Op> delete() {
        return refs().map(Delete::new);
    }

    static Arbitrary<Op> fetchById() {
        return Combinators.combine(refs(), Arbitraries.integers()
                .between(0, 31)).as(FetchById::new);
    }

    static Arbitrary<Op> fetchImage() {
        return refs().map(FetchImage::new);
    }

    static Arbitrary<Op> search() {
        var bounds = Arbitraries.frequencyOf(
                weighted(4, Arbitraries.doubles()
                        .between(-10, 300)
                        .ofScale(2)),
                weighted(1, prices()));
        return Combinators.combine(Arbitraries.of(Filter.class), texts(), bounds, bounds, refs().list()
                .ofMaxSize(3), orderOrNone(ProductCriteria.OrderBy.class), offsets(), limits()).as(Search::new);
    }
}
