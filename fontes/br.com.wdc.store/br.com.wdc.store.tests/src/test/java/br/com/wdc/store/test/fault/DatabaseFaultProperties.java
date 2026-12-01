package br.com.wdc.store.test.fault;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import br.com.wdc.framework.persistence.transaction.TransactionScope;
import br.com.wdc.store.domain.StoreTransactions;
import br.com.wdc.store.domain.product.Product;
import br.com.wdc.store.domain.product.ProductCriteria;
import br.com.wdc.store.domain.product.ProductRepository;
import br.com.wdc.store.test.util.TestEnvironment;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.lifecycle.AfterContainer;
import net.jqwik.api.lifecycle.BeforeContainer;

/**
 * Writes in-process, with the database failing at one JDBC operation ({@link FaultyDataSource}): what returned
 * committed all of its writes, what failed committed none, a {@code requiresNew} block stands on its own outcome — and
 * no connection is left borrowed, nor a transaction left bound to the thread.
 */
class DatabaseFaultProperties {

    private static TestEnvironment env;
    private static FaultyDataSource faulty;
    private static final AtomicLong NAMES = new AtomicLong();

    @BeforeContainer
    static void start() {
        env = new TestEnvironment(TestEnvironment.Mode.LOCAL)
                .withDataSource(ds -> faulty = new FaultyDataSource(ds));
        env.start();
        env.resetDatabase();
    }

    @AfterContainer
    static void stop() {
        env.stop();
    }

    enum Shape {
        /** One insert outside a transaction (autocommit). */
        SOLO,
        /** Inserts in one transaction. */
        TX,
        /** An insert, an inner {@code requiresNew} insert whose failure is caught, another insert. */
        TX_WITH_INNER
    }

    @Property(tries = 1000)
    void whatReturned_isWhatTheDatabaseHolds(@ForAll Shape shape, @ForAll @IntRange(min = 1, max = 3) int writes,
            @ForAll @IntRange(min = 0, max = 24) int failAt) {
        var outer = names(shape == Shape.SOLO ? 1 : writes);
        var inner = names(shape == Shape.TX_WITH_INNER ? 1 : 0);
        var repo = ProductRepository.BEAN.get();
        var tx = StoreTransactions.BEAN.get();
        boolean[] innerOk = { false };
        String told;
        faulty.failAt(failAt);
        try {
            switch (shape) {
                case SOLO -> insert(repo, outer.getFirst());
                case TX -> tx.required(t -> outer.forEach(name -> insert(repo, name)));
                case TX_WITH_INNER -> tx.required(t -> {
                    insert(repo, outer.getFirst());
                    try {
                        tx.requiresNew(t2 -> insert(repo, inner.getFirst()));
                        innerOk[0] = true;
                    } catch (RuntimeException innerFailed) {
                        // the inner block is on its own: the outer one carries on
                    }
                    outer.stream()
                            .skip(1)
                            .forEach(name -> insert(repo, name));
                });
            }
            told = "ok";
        } catch (RuntimeException failed) {
            told = "failed: " + failed;
        } finally {
            faulty.disarm();
        }
        var trace = faulty.trace();
        var problems = new ArrayList<String>();
        var outerCounts = outer.stream().map(DatabaseFaultProperties::count).toList();
        var expectOuter = told.equals("ok") ? 1 : 0;
        if (outerCounts.stream().anyMatch(c -> c != expectOuter)) {
            problems.add("the block was told '" + told + "' but the database holds " + outerCounts + " of " + outer);
        }
        if (!inner.isEmpty() && count(inner.getFirst()) != (innerOk[0] ? 1 : 0)) {
            problems.add("the inner block " + (innerOk[0] ? "returned" : "failed") + " but the database holds "
                    + count(inner.getFirst()) + " of " + inner);
        }
        if (faulty.open() != 0) {
            problems.add(faulty.open() + " connection(s) left borrowed");
        }
        if (TransactionScope.current() != null) {
            problems.add("a transaction left bound to the thread");
        }
        if (!problems.isEmpty()) {
            throw new AssertionError(String.join("\n", problems) + "\nJDBC operations:\n  " + String.join("\n  ",
                    trace));
        }
    }

    private static List<String> names(int n) {
        var names = new ArrayList<String>();
        for (int i = 0; i < n; i++) {
            names.add("db-fault-" + NAMES.incrementAndGet());
        }
        return names;
    }

    private static void insert(ProductRepository repo, String name) {
        repo.insert(new Product()
                .withName(name)
                .withPrice(1.0)
                .withDescription("written while the database fails"));
    }

    private static int count(String name) {
        return ProductRepository.BEAN.get()
                .count(new ProductCriteria()
                        .withName(name));
    }

    @Provide
    Arbitrary<Shape> shapes() {
        return Arbitraries.of(Shape.class);
    }
}
