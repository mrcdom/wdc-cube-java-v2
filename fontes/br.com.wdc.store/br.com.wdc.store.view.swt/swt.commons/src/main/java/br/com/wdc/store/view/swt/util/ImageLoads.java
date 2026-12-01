package br.com.wdc.store.view.swt.util;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongFunction;

import br.com.wdc.framework.commons.log.Log;

/**
 * The images of the products, each read once, away from the UI thread.
 * <p>
 * {@link #get} answers at once: the image when it is ready, {@code null} while it loads or when the product has none.
 * The first ask starts the read on the {@code background} executor; the bytes are turned into an image on the
 * {@code ui} executor, and whoever asked while it loaded is told then, to draw again. A product with no image, or
 * whose read or decoding failed, keeps a {@code null} entry: it is not read again, and its failure is logged once,
 * until {@link #evict} or {@link #clear} drops it.
 * <p>
 * The entries are touched on the UI thread only: {@link #get} is called there, and {@link #evict} and {@link #clear}
 * go through the {@code ui} executor, since they may come from any thread.
 *
 * @param <T> the image type ({@code org.eclipse.swt.graphics.Image} in the application)
 */
final class ImageLoads<T> {

    private static final Log LOG = Log.getLogger(ImageLoads.class);

    private sealed interface Entry<T> {
    }

    /** Being read: who to tell when it is ready. */
    private record Pending<T>(Set<Runnable> waiters) implements Entry<T> {
    }

    /** Read: the image, or {@code null} for none (missing or failed). */
    private record Ready<T>(T image) implements Entry<T> {
    }

    private final Map<Long, Entry<T>> entries = new HashMap<>();
    private final LongFunction<byte[]> fetch;
    private final Function<byte[], T> decode;
    private final Consumer<T> dispose;
    private final Executor background;
    private final Executor ui;

    ImageLoads(LongFunction<byte[]> fetch, Function<byte[], T> decode, Consumer<T> dispose, Executor background,
            Executor ui) {
        this.fetch = fetch;
        this.decode = decode;
        this.dispose = dispose;
        this.background = background;
        this.ui = ui;
    }

    /**
     * The image of the product; {@code null} while it loads or when there is none. On the UI thread.
     *
     * @param onReady run (on the UI thread) when the image this call started or waits for is ready; {@code null} for
     *                no one
     */
    T get(long productId, Runnable onReady) {
        var entry = this.entries.get(productId);
        if (entry instanceof Ready<T> ready) {
            return ready.image();
        }
        if (entry instanceof Pending<T> pending) {
            if (onReady != null) {
                pending.waiters().add(onReady);
            }
            return null;
        }
        var pending = new Pending<T>(new LinkedHashSet<>());
        if (onReady != null) {
            pending.waiters().add(onReady);
        }
        this.entries.put(productId, pending);
        try {
            this.background.execute(() -> this.load(productId, pending));
        } catch (RejectedExecutionException caught) {
            LOG.warn("Could not start reading the image of product {}: {}", productId, caught.toString());
            this.entries.put(productId, new Ready<>(null));
        }
        return null;
    }

    /** Drops the image of the product (it changed): the next ask reads it again. From any thread. */
    void evict(long productId) {
        this.ui.execute(() -> this.disposeEntry(this.entries.remove(productId)));
    }

    /** Drops every image. From any thread. */
    void clear() {
        this.ui.execute(this::disposeAll);
    }

    /** Disposes every image now. On the UI thread. */
    void disposeAll() {
        var dropped = new ArrayList<>(this.entries.values());
        this.entries.clear();
        for (var entry : dropped) {
            this.disposeEntry(entry);
        }
    }

    private void load(long productId, Pending<T> pending) {
        byte[] bytes = null;
        RuntimeException failure = null;
        try {
            bytes = this.fetch.apply(productId);
        } catch (RuntimeException caught) {
            failure = caught;
        }
        var read = bytes;
        var failed = failure;
        this.ui.execute(() -> this.settle(productId, pending, read, failed));
    }

    private void settle(long productId, Pending<T> pending, byte[] bytes, RuntimeException failure) {
        if (this.entries.get(productId) != pending) {
            // Evicted while it was read: the bytes may be the old image
            return;
        }
        T image = null;
        if (failure != null) {
            LOG.warn("Could not read the image of product {}: {}", productId, failure.toString());
        } else if (bytes != null && bytes.length > 0) {
            try {
                image = this.decode.apply(bytes);
            } catch (RuntimeException caught) {
                LOG.warn("Could not decode the image of product {}: {}", productId, caught.toString());
            }
        }
        this.entries.put(productId, new Ready<>(image));
        for (var waiter : pending.waiters()) {
            try {
                waiter.run();
            } catch (RuntimeException caught) {
                LOG.warn("Telling that the image of product {} is ready failed", productId, caught);
            }
        }
    }

    private void disposeEntry(Entry<T> entry) {
        if (entry instanceof Ready<T> ready && ready.image() != null) {
            this.dispose.accept(ready.image());
        }
    }
}
