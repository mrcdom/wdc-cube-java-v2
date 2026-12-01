package br.com.wdc.store.test.util;

import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * The test's side of a remote channel connection: the messages the host sent, in order, and every view they named.
 */
public final class RemoteChannelListener implements WebSocket.Listener {

    private static final Pattern VIEW_ID = Pattern.compile("\"#\":\"([0-9a-f]{12}:\\d+)\"");

    public final LinkedBlockingQueue<String> messages = new LinkedBlockingQueue<>();
    public final CompletableFuture<Integer> closed = new CompletableFuture<>();
    /** Every view the host sent, in the order it first came. */
    public final List<String> views = new CopyOnWriteArrayList<>();
    private final List<CharSequence> parts = new ArrayList<>();

    /** The next message, waiting up to 5 seconds; {@code null} if none came. */
    public String next() throws InterruptedException {
        return messages.poll(5, TimeUnit.SECONDS);
    }

    public void drain() {
        messages.clear();
    }

    /** The latest view of the class the host sent. */
    public String viewOf(String classId) {
        return views.stream()
                .filter(v -> v.startsWith(classId + ":"))
                .reduce((a, b) -> b)
                .orElseThrow(() -> new AssertionError("no view of " + classId + " in " + views));
    }

    /** Waits up to 5 seconds for a view of the class. */
    public void awaitView(String classId) throws InterruptedException {
        var deadline = System.currentTimeMillis() + 5_000;
        while (views.stream().noneMatch(v -> v.startsWith(classId + ":"))) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("no view of " + classId + " came; views: " + views);
            }
            Thread.sleep(20);
        }
    }

    private void collectViews(String text) {
        var m = VIEW_ID.matcher(text);
        while (m.find()) {
            if (!views.contains(m.group(1))) {
                views.add(m.group(1));
            }
        }
    }

    @Override
    public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
        parts.add(data);
        if (last) {
            var text = String.join("", parts);
            collectViews(text);
            messages.add(text);
            parts.clear();
        }
        ws.request(1);
        return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
        closed.complete(statusCode);
        return null;
    }

    @Override
    public void onError(WebSocket ws, Throwable error) {
        closed.completeExceptionally(error);
    }
}
