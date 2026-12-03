package br.com.wdc.store.persistence.rest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.framework.domain.exception.TransactionConflictException;
import io.javalin.http.Context;
import io.javalin.http.Handler;

/**
 * Carries a write out once per request, however many times it arrives.
 *
 * <p>
 * A client sends each call with an id of its own ({@value #HEADER}). An HTTP client may send a call again by itself —
 * a browser does, when the connection it reused drops before the response — and the server may have carried the first
 * one out: the write would be made twice. Here the answer of a write that succeeded is kept, for its requester (the
 * remote transactions' owner key), its id, its method and its address, for {@link #RETENTION_MS}: the same call again
 * gets that answer, and is not carried out. One that comes while the first is still running waits for it.
 * </p>
 *
 * <p>
 * The address is the one the client sent: the request's path, not the route's pattern, with the query string. The same
 * id on another method, path or query string is another call, and is carried out: the contract asks for an id per
 * call, and a client that breaks it sees both writes made instead of one silently skipped.
 * </p>
 *
 * <p>
 * A write that failed is not kept: it left nothing behind (its transaction rolled back, or the remote transaction it
 * joined is doomed), so the same call again is carried out. A call with no id, or from a requester with no key
 * (security off and no {@code X-Client-Id}), runs as it comes.
 * </p>
 *
 * <p>
 * The answers live in this instance's memory: an API client stays on one instance (routed by {@code X-Client-Id},
 * docs/running-several-instances.md), and a repeated call comes right after the first.
 * </p>
 */
final class IdempotentWrites {

    static final String HEADER = "X-Request-Id";

    /** How long an answer is kept: a call sent again comes within seconds. */
    static final long RETENTION_MS = 120_000L;
    /** How many answers at most: past it, the oldest go first. */
    static final int MAX_ANSWERS = 20_000;
    /** How long a repeated call waits for the first one to finish. */
    static final long WAIT_MS = 30_000L;
    /** The longest id accepted (a UUID has 36 characters). */
    static final int MAX_ID_LENGTH = 64;
    /** A call ({@code <METHOD> <address>}) longer than this enters the key by its SHA-256, to keep the keys bounded. */
    static final int MAX_CALL_LENGTH = 256;

    static final IdempotentWrites INSTANCE = new IdempotentWrites();

    private record Answer(int status, String contentType, byte[] body) {
    }

    private static final class Entry {
        /** The answer of the write that succeeded; {@code null} when it failed. */
        final CompletableFuture<Answer> answer = new CompletableFuture<>();
        final long at = System.currentTimeMillis();
    }

    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
    private final AtomicLong lastSweep = new AtomicLong();

    /**
     * Runs {@code write} for the request, unless the same request (requester, id, method and address) already ran or is
     * running.
     */
    void run(Context ctx, String ownerKey, Handler write) throws Exception {
        var requestId = ctx.header(HEADER);
        if (requestId == null || requestId.isBlank() || ownerKey == null) {
            write.handle(ctx);
            return;
        }
        if (requestId.length() > MAX_ID_LENGTH) {
            throw new InvalidRequestException(HEADER + " longer than " + MAX_ID_LENGTH + " characters");
        }
        sweep();
        var key = ownerKey + "\n" + requestId.trim() + "\n" + callOf(ctx);
        while (true) {
            var mine = new Entry();
            var first = entries.putIfAbsent(key, mine);
            if (first == null) {
                carryOut(ctx, key, mine, write);
                return;
            }
            var answer = awaitAnswer(first, requestId);
            if (answer != null) {
                ctx.status(answer.status());
                if (answer.contentType() != null) {
                    ctx.contentType(answer.contentType());
                }
                ctx.result(answer.body());
                return;
            }
            // the first one failed and left nothing behind: this one is carried out
            entries.remove(key, first);
        }
    }

    /** What the request asks for: its method and the address as the client sent it. */
    static String callOf(Context ctx) {
        var query = ctx.queryString();
        var call = ctx.method()
                .name() + " " + ctx.path() + (query == null || query.isEmpty() ? "" : "?" + query);
        if (call.length() <= MAX_CALL_LENGTH) {
            return call;
        }
        try {
            return "sha256:" + HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256")
                            .digest(call.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException cannotHappen) {
            throw new IllegalStateException(cannotHappen);
        }
    }

    private void carryOut(Context ctx, String key, Entry mine, Handler write) throws Exception {
        try {
            write.handle(ctx);
        } catch (Exception | Error failed) {
            entries.remove(key, mine);
            mine.answer.complete(null);
            throw failed;
        }
        var status = ctx.statusCode();
        if (status / 100 != 2) {
            entries.remove(key, mine);
            mine.answer.complete(null);
            return;
        }
        var text = ctx.result();
        var body = text != null ? text.getBytes(StandardCharsets.UTF_8) : new byte[0];
        ctx.result(body);
        mine.answer.complete(new Answer(status, ctx.contentType(), body));
    }

    private static Answer awaitAnswer(Entry first, String requestId) throws InterruptedException {
        try {
            return first.answer.get(WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException stillRunning) {
            throw new TransactionConflictException("The request " + requestId + " is still being carried out");
        } catch (ExecutionException cannotHappen) {
            return null;
        }
    }

    /**
     * Lets go of the answers past their retention, and of the oldest when there are too many; at most once a second,
     * unless there are too many.
     */
    private void sweep() {
        var now = System.currentTimeMillis();
        var last = lastSweep.get();
        if (entries.size() < MAX_ANSWERS && (now - last < 1_000L || !lastSweep.compareAndSet(last, now))) {
            return;
        }
        var deadline = now - RETENTION_MS;
        entries.entrySet()
                .removeIf(e -> e.getValue().answer.isDone() && e.getValue().at < deadline);
        if (entries.size() >= MAX_ANSWERS) {
            entries.entrySet()
                    .stream()
                    .filter(e -> e.getValue().answer.isDone())
                    .sorted((a, b) -> Long.compare(a.getValue().at, b.getValue().at))
                    .limit(entries.size() - MAX_ANSWERS / 2L)
                    .toList()
                    .forEach(e -> entries.remove(e.getKey(), e.getValue()));
        }
    }

    /** How many answers are kept (for tests). */
    int size() {
        return entries.size();
    }
}
