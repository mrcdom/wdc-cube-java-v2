package br.com.wdc.store.test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExternalResource;

import br.com.wdc.framework.commons.http.HttpTransport;
import br.com.wdc.framework.domain.exception.BusinessException;
import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.framework.domain.exception.TransactionConflictException;
import br.com.wdc.framework.domain.transaction.TransactionContext;
import br.com.wdc.framework.domain.transaction.TransactionService;
import br.com.wdc.framework.domain.transaction.TransactionSystemException;
import br.com.wdc.framework.domain.transaction.UnknownTransactionException;
import br.com.wdc.store.domain.product.Product;
import br.com.wdc.store.domain.product.ProductCodec;
import br.com.wdc.store.domain.product.ProductCriteria;
import br.com.wdc.store.domain.purchase.Purchase;
import br.com.wdc.store.domain.purchase.PurchaseCriteria;
import br.com.wdc.store.domain.purchaseitem.PurchaseItem;
import br.com.wdc.store.domain.user.User;
import br.com.wdc.store.persistence.client.HttpFailure;
import br.com.wdc.store.persistence.client.HttpProductRepository;
import br.com.wdc.store.persistence.client.NoResponseException;
import br.com.wdc.store.persistence.client.OkHttpTransport;
import br.com.wdc.store.persistence.client.RestTransactionService;
import br.com.wdc.store.persistence.rest.RemoteTransactions;
import br.com.wdc.store.scripts.sgbd.DBReset;
import br.com.wdc.store.test.util.ResetDatabaseRule;
import br.com.wdc.store.test.util.TestEnvironment;

/**
 * Verifies the client-driven <b>remote transaction coordinator</b> over REST: several HTTP writes take part in the
 * same physical transaction on the server (same {@code txId}), committing or rolling back atomically.
 *
 * <p>
 * Uses the {@code TestEnvironment} in REST mode (embedded Javalin + HTTP repositories) and a
 * {@link RestTransactionService} over the same transport as the repositories.
 * </p>
 */
public class RemoteTransactionRestTest {

    @ClassRule
    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.REST);

    @Rule
    public ExternalResource resetDb = new ResetDatabaseRule(env);

    private RestTransactionService tx() {
        return new RestTransactionService(env.transport());
    }

    private static Product product(String name) {
        var p = new Product()
                .withName(name)
                .withPrice(9.99)
                .withDescription(name + " desc");
        return p;
    }

    @Test
    public void commit_persistsAllWrites() {
        var p1 = product("rtx-commit-1");
        var p2 = product("rtx-commit-2");

        tx().required(t -> {
            env.productRepo().insert(p1);
            env.productRepo().insert(p2);
        });

        assertNotNull("p1 should have been committed", env.productRepo().fetchById(p1.id(), null));
        assertNotNull("p2 should have been committed", env.productRepo().fetchById(p2.id(), null));
    }

    @Test
    public void setRollbackOnly_discardsWrites() {
        var p = product("rtx-rollback-only");
        var openBefore = openOnTheServer();

        tx().required(t -> {
            env.productRepo().insert(p);
            t.setRollbackOnly();
        });

        assertNull("setRollbackOnly should roll back", env.productRepo().fetchById(p.id(), null));
        assertEquals("rolled back on the server, not left open", openBefore, openOnTheServer());
    }

    @Test
    public void requiredCall_returnsTheBlocksValue_inANewTransactionAndInsideOne() {
        assertEquals(Integer.valueOf(42), tx().requiredCall(t -> 42));
        assertEquals("inner", tx().requiredCall(outer -> tx().requiredCall(inner -> "inner")));
    }

    private static int openOnTheServer() {
        return RemoteTransactions.COORDINATOR.get()
                .stats()
                .openNow();
    }

    @Test
    public void headerlessWrite_whileRemoteTxOpen_isRejected() {
        // The client opens a remote transaction but, due to a propagation failure, does not send the X-Tx-Id on the
        // following writes. The server must REJECT the write — instead of autocommitting it outside the transaction,
        // which would leave an orphan record (broken atomicity). begin and write come from the same transport → same
        // X-Client-Id (same owner), so the guard correlates the write with the client's open transaction.
        // remote transaction open for this client
        var txId = java.util.UUID.randomUUID().toString();
        env.transport().postJson("/api/tx/begin", "{\"txId\":\"" + txId + "\"}");

        try {
            env.productRepo().insert(product("rtx-guard-orphan")); // write WITHOUT X-Tx-Id
            fail("a write without X-Tx-Id while a remote transaction is open should be rejected");
        } catch (TransactionConflictException expected) {
            // expected: 409 Conflict (transactional state conflict), not 403 (authorization) — comes back as the server's exception
        } finally {
            // the client's turn back: it has one transaction at a time
            env.transport().setTransactionIdSupplier(() -> txId);
            try {
                env.transport().postJson("/api/tx/rollback", "{}");
            } finally {
                env.transport().setTransactionIdSupplier(() -> null);
            }
        }
    }

    @Test
    public void exception_rollsBackAllWritesAtomically() {
        var p1 = product("rtx-atomic-1");
        var p2 = product("rtx-atomic-2");
        var openBefore = openOnTheServer();

        try {
            tx().required(t -> {
                env.productRepo().insert(p1);
                env.productRepo().insert(p2);
                throw new IllegalStateException("boom");
            });
            fail("the exception should have been rethrown");
        } catch (IllegalStateException expected) {
            // expected
        }

        assertNull("p1 should have been rolled back too", env.productRepo().fetchById(p1.id(), null));
        assertNull("p2 should have been rolled back too", env.productRepo().fetchById(p2.id(), null));
        assertEquals("rolled back on the server, not left open", openBefore, openOnTheServer());
    }

    @Test
    public void afterCommit_runsAfterTheRemoteCommit_andNotAfterARollback() {
        var ran = new ArrayList<String>();

        tx().required(t -> {
            env.productRepo().insert(product("rtx-after-commit"));
            tx().afterCommit(() -> ran.add("committed"));
            assertEquals(List.of(), ran);
        });
        tx().required(t -> {
            tx().afterCommit(() -> ran.add("rolled back"));
            t.setRollbackOnly();
        });

        assertEquals(List.of("committed"), ran);
    }

    @Test
    public void imageChangedInARemoteTransaction_isServedAfterTheCommit() {
        var id = DBReset.COFFEE_MAKER_ID;
        var before = env.productRepo().fetchImage(id); // the server now holds it in its cache
        var changed = new byte[] { 1, 2, 3 };

        tx().required(t -> env.productRepo().updateImage(id, changed));

        assertArrayEquals(changed, env.productRepo().fetchImage(id));
        assertNotNull(before);
    }

    @Test
    public void imageChangedInARolledBackTransaction_keepsTheOldOne() {
        var id = DBReset.COFFEE_MAKER_ID;
        var before = env.productRepo().fetchImage(id);

        tx().required(t -> {
            env.productRepo().updateImage(id, new byte[] { 1, 2, 3 });
            t.setRollbackOnly();
        });

        assertArrayEquals(before, env.productRepo().fetchImage(id));
    }

    /** Through the HTTP client, the 410 comes back as the exception the server threw. */
    @Test
    public void anUnknownTransaction_comesBackAsTheServersException() {
        var transport = new OkHttpTransport(env.baseUrl());
        transport.setTransactionIdSupplier(() -> "no-such-transaction");
        try {
            transport.postJson("/api/tx/commit", "{}");
            fail("a commit of an unknown transaction must fail");
        } catch (UnknownTransactionException expected) {
            // expected: 410
        }
    }

    /** A transaction this server does not know — ended, reaped, or held by another instance — is gone: 410. */
    @Test
    public void aCallInAnUnknownTransaction_isGone() throws Exception {
        var request = HttpRequest.newBuilder(URI.create(env.baseUrl() + "/api/tx/commit"))
                .header("X-Tx-Id", "no-such-transaction")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();

        var response = HttpClient.newHttpClient()
                .send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(410, response.statusCode());
    }

    // :: reads

    /** A read that carries the transaction's id runs in it: it sees what the transaction wrote. */
    @Test
    public void aReadInsideTheTransaction_seesItsWrites() {
        var p = product("rtx-read-own-write");

        tx().required(t -> {
            env.productRepo().insert(p);
            assertNotNull("fetch by id inside the transaction", env.productRepo().fetchById(p.id(), null));
            assertEquals("count inside the transaction", 1, env.productRepo().count(productNamed(p.name())));
        });
    }

    private static ProductCriteria productNamed(String name) {
        return new ProductCriteria()
                .withName(name);
    }

    // :: a failure inside the transaction

    /**
     * A block that joined the transaction and failed dooms it, even when its caller catches the exception and carries
     * on: the owner rolls back and throws, instead of reporting as done a write that was undone.
     */
    @Test
    public void aParticipantThatFails_doomsTheTransaction() {
        for (var join : List.<Joiner>of(TransactionService::required, TransactionService::mandatory,
                TransactionService::supports)) {
            var p = product("rtx-doomed");
            var service = tx();
            try {
                service.required(outer -> {
                    try {
                        join.run(service, inner -> {
                            env.productRepo().insert(p);
                            throw new IllegalStateException("boom");
                        });
                    } catch (IllegalStateException caughtAndIgnored) {
                        // the caller carries on
                    }
                    assertTrue("the transaction is doomed", outer.isRollbackOnly());
                });
                fail("the owner of a doomed transaction must throw");
            } catch (TransactionSystemException expected) {
                // expected
            }
            assertNull("the participant's write was rolled back", env.productRepo().fetchById(p.id(), null));
        }
    }

    private interface Joiner {
        void run(TransactionService service, java.util.function.Consumer<TransactionContext> work);
    }

    /** setRollbackOnly still rolls back without throwing. */
    @Test
    public void setRollbackOnly_doesNotThrow() {
        tx().required(TransactionContext::setRollbackOnly);
    }

    /**
     * A request that fails halfway inside the transaction (the purchase is written, its item is not) dooms it: the
     * client that catches the failure and commits gets a conflict, and nothing stays written.
     */
    @Test
    public void aRequestThatFailsInsideTheTransaction_doomsIt() {
        var before = env.purchaseRepo().count(new PurchaseCriteria());
        var purchase = new Purchase()
                .withBuyDate(java.time.OffsetDateTime.now())
                .withUser(new User()
                        .withId(DBReset.JOHN_DOE_ID))
                .withItems(List.of(new PurchaseItem()
                        .withAmount(1)
                        .withPrice(1.0)
                        .withProduct(new Product()
                                .withId(987_654_321L))));

        try {
            tx().required(t -> {
                try {
                    env.purchaseRepo().insert(purchase);
                    fail("an item of a product that does not exist must fail");
                } catch (BusinessException caughtAndIgnored) {
                    // the client carries on and commits
                }
            });
            fail("the commit of a doomed transaction must not succeed");
        } catch (TransactionConflictException expected) {
            // expected: 409
        }

        assertEquals("no purchase without its items", before, env.purchaseRepo().count(new PurchaseCriteria()));
    }

    // :: malformed requests

    /** commit, rollback and status without the X-Tx-Id header are malformed: 400. */
    @Test
    public void finishingWithoutTheHeader_isABadRequest() throws Exception {
        for (var path : List.of("/api/tx/commit", "/api/tx/rollback")) {
            var request = HttpRequest.newBuilder(URI.create(env.baseUrl() + path))
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();
            assertEquals(path, 400, send(request).statusCode());
        }
        var status = HttpRequest.newBuilder(URI.create(env.baseUrl() + "/api/tx/status"))
                .GET()
                .build();
        assertEquals("/api/tx/status", 400, send(status).statusCode());
    }

    /** Two requests at once in the same transaction: the second is a conflict (409), not a server error. */
    @Test
    public void aTransactionInUse_isAConflict() {
        var coordinator = RemoteTransactions.COORDINATOR.get();
        var txId = coordinator.begin(java.util.UUID.randomUUID().toString(), null);
        coordinator.resume(txId, null); // a request holds it
        try {
            coordinator.resume(txId, null);
            fail("a second request in the same transaction must conflict");
        } catch (TransactionConflictException expected) {
            // expected
        } finally {
            coordinator.suspend(txId);
            coordinator.rollback(txId, null);
        }
    }

    /**
     * X-Tx-Id on a server without remote transactions: the client believes it is in a transaction, so the request
     * is refused (400) instead of running outside it — a read and a write alike.
     */
    @Test
    public void aTransactionHeader_onAServerWithoutRemoteTransactions_isABadRequest() {
        var coordinator = RemoteTransactions.COORDINATOR.getAndSet(null);
        var transport = new OkHttpTransport(env.baseUrl());
        transport.setTransactionIdSupplier(() -> "some-transaction");
        try {
            var repo = new HttpProductRepository(transport, new ProductCodec());
            assertThrows(InvalidRequestException.class, () -> repo.insert(product("rtx-no-coordinator")));
            assertThrows(InvalidRequestException.class, () -> repo.fetchById(DBReset.COFFEE_MAKER_ID, null));
        } finally {
            RemoteTransactions.COORDINATOR.set(coordinator);
        }
    }

    // :: a commit whose response is lost

    /** The commit went through but its response was lost: the client asks the server, and the block succeeds. */
    @Test
    public void aLostCommitResponse_isRecognisedAsCommitted() {
        var p = product("rtx-lost-response");
        var ran = new ArrayList<String>();
        var service = new RestTransactionService(new LosingTransport(env.transport(), true));

        service.required(t -> {
            env.productRepo().insert(p);
            service.afterCommit(() -> ran.add("after commit"));
        });

        assertNotNull("committed", env.productRepo().fetchById(p.id(), null));
        assertEquals(List.of("after commit"), ran);
    }

    /** The commit request itself was lost: the transaction is still open, so the client rolls it back and fails. */
    @Test
    public void aLostCommitRequest_rollsBackAndFails() {
        var p = product("rtx-lost-request");
        var service = new RestTransactionService(new LosingTransport(env.transport(), false));

        try {
            service.required(t -> env.productRepo().insert(p));
            fail("a commit that did not reach the server must fail");
        } catch (NoResponseException expected) {
            // expected
        }

        assertNull("rolled back", env.productRepo().fetchById(p.id(), null));
    }

    /** A gateway answers the commit in the server's place (502) after the server committed: the block succeeds. */
    @Test
    public void aGatewaysAnswerToTheCommit_isRecognisedAsCommitted() {
        var p = product("rtx-gateway-commit");
        var service = new RestTransactionService(new LosingTransport(env.transport(), (path, body, server) -> {
            var answer = server.postJson(path, body);
            if (path.equals("/api/tx/commit")) {
                throw HttpFailure.of(502, "Bad Gateway");
            }
            return answer;
        }));

        service.required(t -> env.productRepo()
                .insert(p));

        assertNotNull("committed", env.productRepo()
                .fetchById(p.id(), null));
    }

    /**
     * The commit is answered with a conflict while the server is finishing it: the client's rollback is refused as being
     * finished, and the client asks again until the outcome shows — committed, a success.
     */
    @Test
    public void aCommitBeingFinished_isAskedAboutUntilItsOutcomeShows() {
        var p = product("rtx-being-finished");
        var finishing = new java.util.concurrent.atomic.AtomicBoolean();
        var service = new RestTransactionService(new LosingTransport(env.transport(), (path, body, server) -> {
            if (path.equals("/api/tx/commit")) {
                finishing.set(true);
                throw new TransactionConflictException("Remote transaction being finished; try again");
            }
            if (path.equals("/api/tx/rollback") && finishing.getAndSet(false)) {
                server.postJson("/api/tx/commit", body); // the commit under way completes on the server meanwhile
                throw new TransactionConflictException("Remote transaction being finished; try again");
            }
            return server.postJson(path, body);
        }));

        service.required(t -> env.productRepo()
                .insert(p));

        assertNotNull("committed", env.productRepo()
                .fetchById(p.id(), null));
    }

    /**
     * A gateway answers the begin in the server's place (504) after the server opened the transaction: the client rolls
     * it back by its id, and the block fails — nothing is left open, holding a connection and the user's turn.
     */
    @Test
    public void aGatewaysAnswerToTheBegin_rollsTheTransactionBack() {
        var service = new RestTransactionService(new LosingTransport(env.transport(), (path, body, server) -> {
            var answer = server.postJson(path, body);
            if (path.equals("/api/tx/begin")) {
                throw HttpFailure.of(504, "Gateway Timeout");
            }
            return answer;
        }));

        assertThrows(NoResponseException.class, () -> service.required(t -> fail("the block does not run")));
        assertEquals(0, RemoteTransactions.COORDINATOR.get()
                .stats()
                .openNow());
    }

    /**
     * A transport whose JSON posts go through {@code post}, which may forward them to the server, answer in its place,
     * or both: by default it loses the commit — its response ({@code delivered}), or the request itself.
     */
    private static final class LosingTransport implements HttpTransport {

        /** One JSON post: {@code server} is the real transport. */
        @FunctionalInterface
        interface Post {
            String apply(String path, String body, HttpTransport server);
        }

        private final HttpTransport delegate;
        private final Post post;

        LosingTransport(HttpTransport delegate, boolean delivered) {
            this(delegate, (path, body, server) -> {
                if (path.equals("/api/tx/commit")) {
                    if (delivered) {
                        server.postJson(path, body);
                    }
                    throw new NoResponseException("POST " + path, new java.io.IOException("connection reset"));
                }
                return server.postJson(path, body);
            });
        }

        LosingTransport(HttpTransport delegate, Post post) {
            this.delegate = delegate;
            this.post = post;
        }

        @Override
        public void setTransactionIdSupplier(Supplier<String> txIdSupplier) {
            delegate.setTransactionIdSupplier(txIdSupplier);
        }

        @Override
        public String postJson(String path, String body) {
            return post.apply(path, body, delegate);
        }

        @Override
        public String postJsonNullable(String path, String body) {
            return delegate.postJsonNullable(path, body);
        }

        @Override
        public String postJsonPublic(String path, String body) {
            return delegate.postJsonPublic(path, body);
        }

        @Override
        public String postJsonWithAuth(String path, String body, String token) {
            return delegate.postJsonWithAuth(path, body, token);
        }

        @Override
        public String getJson(String path) {
            return delegate.getJson(path);
        }

        @Override
        public byte[] getBytes(String path) {
            return delegate.getBytes(path);
        }

        @Override
        public boolean putBytes(String path, byte[] data) {
            return delegate.putBytes(path, data);
        }
    }

    private static HttpResponse<String> send(HttpRequest request) throws Exception {
        return HttpClient.newHttpClient()
                .send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
