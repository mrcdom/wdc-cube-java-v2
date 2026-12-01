package br.com.wdc.store.test.fault;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicLong;

import br.com.wdc.framework.persistence.transaction.RemoteTransactionCoordinatorImpl;
import br.com.wdc.framework.persistence.transaction.RemoteTransactionOptions;
import br.com.wdc.store.domain.product.Product;
import br.com.wdc.store.domain.product.ProductCodec;
import br.com.wdc.store.domain.product.ProductCriteria;
import br.com.wdc.store.domain.product.ProductRepository;
import br.com.wdc.store.persistence.client.HttpProductRepository;
import br.com.wdc.store.persistence.client.RestTransactionService;
import br.com.wdc.store.persistence.rest.RemoteTransactions;
import br.com.wdc.store.test.util.TestEnvironment;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.lifecycle.AfterContainer;
import net.jqwik.api.lifecycle.BeforeContainer;

/**
 * Writes through the REST API, in remote transactions and outside them, with the server's database failing at one JDBC
 * operation ({@link FaultyDataSource}): what the client was told is what the database holds, and once the request is
 * over no connection is left borrowed and no remote transaction left open.
 */
class RemoteDatabaseFaultProperties {

    private static TestEnvironment env;
    private static FaultyDataSource faulty;
    private static RemoteTransactionCoordinatorImpl coordinator;
    private static final AtomicLong NAMES = new AtomicLong();

    @BeforeContainer
    static void start() {
        env = new TestEnvironment(TestEnvironment.Mode.REST)
                .withDataSource(ds -> faulty = new FaultyDataSource(ds));
        env.start();
        env.resetDatabase();
        coordinator = new RemoteTransactionCoordinatorImpl(() -> faulty, RemoteTransactionOptions.defaults()
                .withIdleTimeoutMs(0));
        RemoteTransactions.COORDINATOR.set(coordinator);
    }

    @AfterContainer
    static void stop() {
        env.stop();
    }

    @Property(tries = 1000)
    void whatTheClientWasTold_isWhatTheDatabaseHolds(@ForAll boolean inTransaction,
            @ForAll @IntRange(min = 1, max = 3) int writes, @ForAll @IntRange(min = 0, max = 30) int failAt)
            throws Exception {
        var transactions = new RestTransactionService(env.transport());
        var products = new HttpProductRepository(env.transport(), new ProductCodec());
        var names = new ArrayList<String>();
        for (int i = 0; i < (inTransaction ? writes : 1); i++) {
            names.add("remote-db-fault-" + NAMES.incrementAndGet());
        }
        String told;
        faulty.failAt(failAt);
        try {
            if (inTransaction) {
                transactions.required(tx -> names.forEach(name -> insert(products, name)));
            } else {
                insert(products, names.getFirst());
            }
            told = "ok";
        } catch (RuntimeException failed) {
            told = "failed: " + failed;
        } finally {
            faulty.disarm();
        }
        var trace = faulty.trace();
        Thread.sleep(2);
        coordinator.reapExpired();
        var problems = new ArrayList<String>();
        var counts = names.stream().map(RemoteDatabaseFaultProperties::count).toList();
        var expected = told.equals("ok") ? 1 : 0;
        if (counts.stream().anyMatch(c -> c != expected)) {
            problems.add("the client was told '" + told + "' but the database holds " + counts + " of " + names);
        }
        if (coordinator.stats().openNow() != 0) {
            problems.add(coordinator.stats().openNow() + " remote transaction(s) left open");
        }
        if (faulty.open() != 0) {
            problems.add(faulty.open() + " connection(s) left borrowed");
        }
        if (!problems.isEmpty()) {
            throw new AssertionError(String.join("\n", problems) + "\ntold: " + told + "\nJDBC operations:\n  "
                    + String.join("\n  ", trace));
        }
    }

    private static void insert(HttpProductRepository products, String name) {
        products.insert(new Product()
                .withName(name)
                .withPrice(1.0)
                .withDescription("written while the server's database fails"));
    }

    private static int count(String name) {
        return ProductRepository.BEAN.get()
                .count(new ProductCriteria()
                        .withName(name));
    }
}
