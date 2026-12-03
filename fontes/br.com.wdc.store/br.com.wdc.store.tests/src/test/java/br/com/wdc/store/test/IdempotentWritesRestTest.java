package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExternalResource;

import br.com.wdc.framework.domain.exception.TransactionConflictException;
import br.com.wdc.framework.domain.transaction.UnknownTransactionException;
import br.com.wdc.framework.persistence.transaction.RemoteTransactionCoordinator;
import br.com.wdc.store.domain.product.ProductCriteria;
import br.com.wdc.store.domain.product.ProductRepository;
import br.com.wdc.store.persistence.rest.RemoteTransactions;
import br.com.wdc.store.test.util.ResetDatabaseRule;
import br.com.wdc.store.test.util.TestEnvironment;

/**
 * A write runs once per request id ({@code X-Request-Id}), method and address, however many times the request arrives — as when a browser
 * sends a call again on its own after the connection it reused dropped — and a remote transaction is opened under the
 * id its client chose, so that a begin whose answer was lost can be rolled back by it.
 */
public class IdempotentWritesRestTest {

    @ClassRule
    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.REST);

    @Rule
    public ExternalResource resetDb = new ResetDatabaseRule(env);

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private record Answer(int status, String body) {
    }

    private static Answer post(String path, String body, String clientId, String requestId, String txId)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create(env.baseUrl() + path))
                .header("Content-Type", "application/json")
                .header("X-Client-Id", clientId);
        if (requestId != null) {
            request.header("X-Request-Id", requestId);
        }
        if (txId != null) {
            request.header("X-Tx-Id", txId);
        }
        var response = HTTP.send(request.POST(HttpRequest.BodyPublishers.ofString(body))
                .build(), HttpResponse.BodyHandlers.ofString());
        return new Answer(response.statusCode(), response.body());
    }

    private static Answer insert(String name, String clientId, String requestId) throws Exception {
        return insert(name, clientId, requestId, null);
    }

    private static Answer insert(String name, String clientId, String requestId, String txId) throws Exception {
        return post("/api/repo/product/insert", "{\"name\":\"" + name + "\",\"price\":1.5,\"description\":\"d\"}",
                clientId, requestId, txId);
    }

    private static int count(String name) {
        return ProductRepository.BEAN.get()
                .count(new ProductCriteria()
                        .withName(name));
    }

    private static String newId() {
        return UUID.randomUUID()
                .toString();
    }

    @Test
    public void theSameRequestTwice_writesOnce_andAnswersTheSame() throws Exception {
        var client = newId();
        var request = newId();
        var first = insert("idem-twice", client, request);
        var again = insert("idem-twice", client, request);
        assertEquals(2, first.status() / 100);
        assertEquals(first, again);
        assertEquals(1, count("idem-twice"));
    }

    @Test
    public void anotherRequestId_isAnotherWrite() throws Exception {
        var client = newId();
        insert("idem-other", client, newId());
        insert("idem-other", client, newId());
        assertEquals(2, count("idem-other"));
    }

    @Test
    public void theSameIdFromAnotherClient_isAnotherWrite() throws Exception {
        var request = newId();
        var mine = insert("idem-owner", newId(), request);
        var theirs = insert("idem-owner", newId(), request);
        assertNotEquals(mine.body(), theirs.body());
        assertEquals(2, count("idem-owner"));
    }

    @Test
    public void theSameIdOnAnotherAddress_isAnotherWrite() throws Exception {
        var client = newId();
        var request = newId();
        var body = "{\"name\":\"idem-address\",\"price\":1.5,\"description\":\"d\"}";
        var first = post("/api/repo/product/insert", body, client, request, null);
        var withQuery = post("/api/repo/product/insert?again=1", body, client, request, null);
        assertEquals(2, first.status() / 100);
        assertEquals(2, withQuery.status() / 100);
        assertNotEquals(first.body(), withQuery.body());
        assertEquals(2, count("idem-address"));
    }

    @Test
    public void aRequestThatFailed_isCarriedOutAgain() throws Exception {
        var client = newId();
        var request = newId();
        var broken = post("/api/repo/product/insert", "{\"name\":\"idem-fail\",\"price\":\"x\"}", client, request,
                null);
        assertEquals(400, broken.status());
        var fixed = insert("idem-fail", client, request);
        assertEquals(2, fixed.status() / 100);
        assertEquals(1, count("idem-fail"));
    }

    @Test
    public void copiesArrivingTogether_writeOnce() throws Exception {
        var client = newId();
        var request = newId();
        try (var pool = Executors.newFixedThreadPool(8)) {
            var copies = new ArrayList<Callable<Answer>>();
            for (int i = 0; i < 8; i++) {
                copies.add(() -> insert("idem-together", client, request));
            }
            var answers = new ArrayList<Answer>();
            for (var f : pool.invokeAll(copies)) {
                answers.add(f.get());
            }
            answers.forEach(a -> assertEquals(answers.getFirst(), a));
        }
        assertEquals(1, count("idem-together"));
    }

    @Test
    public void inARemoteTransaction_theRepeatJoinsItOnce() throws Exception {
        var client = newId();
        var txId = newId();
        assertEquals(200, post("/api/tx/begin", "{\"txId\":\"" + txId + "\"}", client, null, null).status());
        var request = newId();
        insert("idem-tx", client, request, txId);
        insert("idem-tx", client, request, txId);
        assertEquals(200, post("/api/tx/commit", "{}", client, null, txId).status());
        assertEquals(1, count("idem-tx"));
    }

    // :: Transactions under the client's id

    private static RemoteTransactionCoordinator coordinator() {
        return RemoteTransactions.COORDINATOR.get();
    }

    @Test
    public void theSameBeginTwice_isTheSameTransaction() throws Exception {
        var client = newId();
        var txId = newId();
        var first = post("/api/tx/begin", "{\"txId\":\"" + txId + "\"}", client, null, null);
        var again = post("/api/tx/begin", "{\"txId\":\"" + txId + "\"}", client, null, null);
        assertEquals(first, again);
        assertEquals(200, post("/api/tx/rollback", "{}", client, null, txId).status());
        assertEquals("rolledback", coordinator().status(txId, "anon:" + client));
    }

    @Test
    public void anIdAnotherClientHolds_isRefused() throws Exception {
        var txId = newId();
        var holder = newId();
        assertEquals(200, post("/api/tx/begin", "{\"txId\":\"" + txId + "\"}", holder, null, null).status());
        assertEquals(409, post("/api/tx/begin", "{\"txId\":\"" + txId + "\"}", newId(), null, null).status());
        assertEquals(200, post("/api/tx/rollback", "{}", holder, null, txId).status());
    }

    @Test
    public void aRollbackBeforeTheBegin_refusesTheBeginArrivingLate() throws Exception {
        var client = newId();
        var txId = newId();
        // the client lost the begin's answer and rolled it back; the begin had not arrived
        assertEquals(200, post("/api/tx/rollback", "{}", client, null, txId).status());
        assertEquals(409, post("/api/tx/begin", "{\"txId\":\"" + txId + "\"}", client, null, null).status());
        assertEquals("rolledback", coordinator().status(txId, "anon:" + client));
    }

    @Test
    public void aBeginWithoutAnId_orWithAnOddOne_isRefused() throws Exception {
        assertEquals(400, post("/api/tx/begin", "{}", newId(), null, null).status());
        assertEquals(400, post("/api/tx/begin", "{\"txId\":\"a b\"}", newId(), null, null).status());
        assertEquals(400, post("/api/tx/begin", "{\"txId\":\"" + "x".repeat(65) + "\"}", newId(), null, null)
                .status());
    }

    @Test
    public void aCommitOfAnIdNeverBegun_isStillUnknown() {
        assertThrows(UnknownTransactionException.class,
                () -> coordinator().commit(newId(), "anon:" + newId()));
        assertThrows(TransactionConflictException.class, () -> {
            var client = "anon:" + newId();
            var txId = newId();
            coordinator().rollback(txId, client);
            coordinator().commit(txId, client);
        });
    }
}
