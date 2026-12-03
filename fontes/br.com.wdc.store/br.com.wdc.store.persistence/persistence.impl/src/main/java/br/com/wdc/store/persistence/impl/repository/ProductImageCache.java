package br.com.wdc.store.persistence.impl.repository;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import br.com.wdc.framework.commons.function.Registration;
import br.com.wdc.framework.commons.log.Log;

/**
 * The product images this instance already read, so that each one comes from the database once. It keeps at most
 * {@value #MAX_SIZE}: past it, the one least recently used goes.
 *
 * <p>
 * {@link ProductRepositoryImpl} fills it only on reads outside a transaction, which see committed data, and drops an
 * image after the commit of the transaction that changed it: dropping it earlier would let a read in between, which
 * still sees the old image, put it back. A delete of products drops them all.
 * </p>
 * <p>
 * The images changed here are told to whoever listens ({@link #onChanged}: the mesh between backend instances), and
 * the ones changed on another instance are dropped here with {@link #evict} and {@link #clear}, which tell no one.
 * </p>
 */
public final class ProductImageCache {

    private static final Log LOG = Log.getLogger(ProductImageCache.class);

    static final int MAX_SIZE = 200;

    private static final Map<Long, byte[]> IMAGES = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, byte[]> eldest) {
            return size() > MAX_SIZE;
        }
    });

    private static final CopyOnWriteArrayList<Consumer<Long>> LISTENERS = new CopyOnWriteArrayList<>();

    /**
     * Counts every drop. A read takes it before the database ({@link #generation}) and keeps what it read only if no
     * drop came meanwhile ({@link #put}): an image changed while it was being read — here or on another instance — is
     * not put back by the read that saw the old one.
     */
    private static final AtomicLong DROPS = new AtomicLong();

    private ProductImageCache() {
        // NOOP
    }

    /**
     * Calls {@code listener} after each image changed here, with the product's id, or {@code null} when every image
     * may have changed.
     */
    public static Registration onChanged(Consumer<Long> listener) {
        LISTENERS.add(listener);
        return () -> LISTENERS.remove(listener);
    }

    /** Drops the image of {@code productId}, changed on another instance. */
    public static void evict(Long productId) {
        DROPS.incrementAndGet();
        IMAGES.remove(productId);
    }

    /** Drops every image. */
    public static void clear() {
        DROPS.incrementAndGet();
        IMAGES.clear();
    }

    static byte[] get(Long productId) {
        return IMAGES.get(productId);
    }

    /** Taken before reading an image from the database, and given back to {@link #put}. */
    static long generation() {
        return DROPS.get();
    }

    /** Keeps the image read, unless a drop came after {@code generation} — then what was read may be the old one. */
    static void put(Long productId, byte[] image, long generation) {
        if (image == null || DROPS.get() != generation) {
            return;
        }
        IMAGES.put(productId, image);
        if (DROPS.get() != generation) {
            IMAGES.remove(productId, image); // a drop came between the check and the put
        }
    }

    /** The image of {@code productId} changed here. */
    static void changed(Long productId) {
        DROPS.incrementAndGet();
        IMAGES.remove(productId);
        tell(productId);
    }

    /** Every image may have changed here. */
    static void changedAll() {
        DROPS.incrementAndGet();
        IMAGES.clear();
        tell(null);
    }

    private static void tell(Long productId) {
        for (var listener : LISTENERS) {
            try {
                listener.accept(productId);
            } catch (RuntimeException e) {
                LOG.warn("An image change listener failed", e);
            }
        }
    }
}
