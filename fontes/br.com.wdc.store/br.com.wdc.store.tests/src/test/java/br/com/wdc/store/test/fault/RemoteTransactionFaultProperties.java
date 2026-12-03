package br.com.wdc.store.test.fault;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import br.com.wdc.framework.persistence.transaction.RemoteTransactionCoordinatorImpl;
import br.com.wdc.framework.persistence.transaction.RemoteTransactionOptions;
import br.com.wdc.store.domain.product.Product;
import br.com.wdc.store.domain.product.ProductCodec;
import br.com.wdc.store.domain.product.ProductCriteria;
import br.com.wdc.store.domain.product.ProductRepository;
import br.com.wdc.store.persistence.client.HttpProductRepository;
import br.com.wdc.store.persistence.client.NoResponseException;
import br.com.wdc.store.persistence.client.OkHttpTransport;
import br.com.wdc.store.persistence.client.RestTransactionService;
import br.com.wdc.store.persistence.rest.RemoteTransactions;
import br.com.wdc.store.test.fault.FaultProxy.Fault;
import br.com.wdc.store.test.util.TestEnvironment;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.Tuple;
import net.jqwik.api.lifecycle.AfterContainer;
import net.jqwik.api.lifecycle.BeforeContainer;
import net.jqwik.api.statistics.Statistics;

/**
 * Writes through the REST API, in remote transactions and outside them, over a network that loses requests and
 * responses, delivers a request twice, or has a gateway answer 502 in place of the server ({@link FaultProxy}). What the client was told must be what the database holds:
 * <ul>
 * <li>a block that returned committed all of its writes, each once;</li>
 * <li>a block that failed with an answer from the server committed none;</li>
 * <li>a block that failed for lack of an answer ({@link NoResponseException}) committed all or none — never a part,
 * never a write twice;</li>
 * <li>and no remote transaction is left holding a connection once the abandoned ones are swept.</li>
 * </ul>
 */
class RemoteTransactionFaultProperties {

    private static TestEnvironment env;
    private static FaultProxy proxy;
    private static RemoteTransactionCoordinatorImpl coordinator;
    private static final AtomicLong NAMES = new AtomicLong();

    @BeforeContainer
    static void start() throws Exception {
        env = new TestEnvironment(TestEnvironment.Mode.REST);
        env.start();
        env.resetDatabase();
        // abandoned at once: the next begin sweeps what a lost response left open, so the run ends with none open. (A
        // begin delivered twice then sweeps the transaction its first copy opened, and is refused as finished: the
        // block fails, with nothing written — never so with the real idle timeout.)
        coordinator = new RemoteTransactionCoordinatorImpl(env::dataSource, RemoteTransactionOptions.defaults()
                .withIdleTimeoutMs(0));
        RemoteTransactions.COORDINATOR.set(coordinator);
        proxy = new FaultProxy(URI.create(env.baseUrl())
                .getPort());
    }

    @AfterContainer
    static void stop() throws Exception {
        proxy.close();
        env.stop();
    }

    /** A block of writes the client runs: in a remote transaction, or a single write outside one. */
    record Action(boolean inTransaction, int writes) {
        @Override
        public String toString() {
            return inTransaction ? "tx(" + writes + " inserts)" : "insert";
        }
    }

    @Property(tries = 300)
    void whatTheClientWasTold_isWhatTheDatabaseHolds(@ForAll("actions") List<Action> actions,
            @ForAll("faults") List<Fault> faults, @ForAll boolean keepAlive) throws Exception {
        var transport = new OkHttpTransport(proxy.baseUrl());
        var transactions = new RestTransactionService(transport);
        var products = new HttpProductRepository(transport, new ProductCodec());
        proxy.keepAlive(keepAlive);
        proxy.plan(faults);
        var story = new ArrayList<String>();
        story.add(keepAlive ? "(connections kept alive)" : "(a connection per request)");
        for (var action : actions) {
            var names = new ArrayList<String>();
            for (int i = 0; i < action.writes(); i++) {
                names.add("fault-" + NAMES.incrementAndGet());
            }
            String told;
            try {
                if (action.inTransaction()) {
                    transactions.required(tx -> names.forEach(name -> insert(products, name)));
                } else {
                    insert(products, names.getFirst());
                }
                told = "ok";
            } catch (NoResponseException lost) {
                told = "no answer";
            } catch (RuntimeException failed) {
                told = "failed: " + failed.getClass().getSimpleName() + ": " + failed.getMessage();
            }
            story.add(action + " -> " + told);
            Statistics.collect(action.inTransaction() ? "tx" : "solo",
                    told.startsWith("failed") ? told.substring(0, Math.min(told.length(), 140)).replaceAll("[0-9a-f-]{36}", "<id>") : told);
            var held = countByName(names);
            var counts = names.stream().map(held::get).toList();
            var expected = switch (told) {
                case "ok" -> counts.stream().allMatch(c -> c == 1);
                case "no answer" -> counts.stream().allMatch(c -> c == 0) || counts.stream().allMatch(c -> c == 1);
                default -> counts.stream().allMatch(c -> c == 0);
            };
            if (!expected) {
                throw new AssertionError("the client was told '" + told + "' but the database holds " + counts
                        + " of " + names + "\nactions: " + story + "\nrequests: " + String.join("\n  ",
                                proxy.log()));
            }
        }
        Thread.sleep(2);
        coordinator.reapExpired();
        var open = coordinator.stats().openNow();
        if (open != 0) {
            throw new AssertionError(open + " remote transaction(s) still open after the sweep\nactions: " + story
                    + "\nrequests: " + String.join("\n  ", proxy.log()));
        }
    }

    private static void insert(HttpProductRepository products, String name) {
        products.insert(new Product()
                .withName(name)
                .withPrice(1.0)
                .withDescription("written under faults"));
    }

    /** How many rows of each name the database holds, read on the server's side. */
    private static Map<String, Integer> countByName(List<String> names) {
        var counts = new HashMap<String, Integer>();
        names.forEach(name -> counts.put(name, ProductRepository.BEAN.get()
                .count(new ProductCriteria()
                        .withName(name))));
        return counts;
    }

    @Provide
    Arbitrary<List<Action>> actions() {
        var tx = Arbitraries.integers()
                .between(1, 3)
                .map(n -> new Action(true, n));
        var solo = Arbitraries.just(new Action(false, 1));
        return Arbitraries.frequencyOf(Tuple.of(3, tx), Tuple.of(1, solo))
                .list()
                .ofMinSize(1)
                .ofMaxSize(4);
    }

    @Provide
    Arbitrary<List<Fault>> faults() {
        return Arbitraries.frequency(Tuple.of(6, Fault.PASS), Tuple.of(1, Fault.DROP_REQUEST), Tuple.of(1,
                Fault.DROP_RESPONSE), Tuple.of(1, Fault.DUPLICATE), Tuple.of(1, Fault.BAD_GATEWAY))
                .list()
                .ofMaxSize(12);
    }
}
