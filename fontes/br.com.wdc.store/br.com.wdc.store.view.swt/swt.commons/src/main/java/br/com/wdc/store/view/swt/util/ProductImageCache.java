package br.com.wdc.store.view.swt.util;

import java.io.ByteArrayInputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.eclipse.swt.SWTException;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;

import br.com.wdc.store.domain.product.ProductRepository;

/**
 * The product images as SWT images, read from the repository away from the UI thread ({@link ImageLoads}).
 * <p>
 * A paint listener asks with {@link #getImage}: it gets the image when it is ready, or {@code null} (draw the
 * placeholder) while it loads or when the product has none; the control is redrawn once the image is ready.
 */
public class ProductImageCache {

    private static final ProductImageCache INSTANCE = new ProductImageCache();

    /** The key, in a control's data, of the redraw it is told to run when an image is ready. */
    private static final String REDRAW_KEY = ProductImageCache.class.getName() + ".redraw";

    private final ExecutorService reader = Executors.newSingleThreadExecutor(r -> {
        var thread = new Thread(r, "product-images");
        thread.setDaemon(true);
        return thread;
    });

    private volatile ImageLoads<Image> loads;

    public static ProductImageCache getInstance() {
        return INSTANCE;
    }

    /**
     * The product image; {@code null} while it loads or when the product has none. On the UI thread; {@code target}
     * is redrawn when an image it waits for is ready.
     */
    public Image getImage(Control target, long productId) {
        var image = this.loads(target.getDisplay()).get(productId, redrawOf(target));
        return image != null && !image.isDisposed() ? image : null;
    }

    /** Drops the image of a product that changed: the next ask reads it again. From any thread. */
    public void evict(long productId) {
        var current = this.loads;
        if (current != null) {
            current.evict(productId);
        }
    }

    /** Drops every image (any of them may have changed). From any thread. */
    public void clear() {
        var current = this.loads;
        if (current != null) {
            current.clear();
        }
    }

    /** Disposes every image. On the UI thread, on application shutdown. */
    public void dispose() {
        var current = this.loads;
        if (current != null) {
            current.disposeAll();
        }
    }

    private ImageLoads<Image> loads(Display display) {
        var current = this.loads;
        if (current == null) {
            synchronized (this) {
                current = this.loads;
                if (current == null) {
                    current = new ImageLoads<>(
                            ProductImageCache::fetch,
                            bytes -> new Image(display, new ImageData(new ByteArrayInputStream(bytes))),
                            Image::dispose,
                            this.reader,
                            task -> onUiThread(display, task));
                    this.loads = current;
                }
            }
        }
        return current;
    }

    private static byte[] fetch(long productId) {
        var repository = ProductRepository.BEAN.get();
        return repository != null ? repository.fetchImage(productId) : null;
    }

    private static void onUiThread(Display display, Runnable task) {
        if (display.isDisposed()) {
            return;
        }
        if (display.getThread() == Thread.currentThread()) {
            task.run();
            return;
        }
        try {
            display.asyncExec(task);
        } catch (SWTException disposed) {
            // The display went away meanwhile: nothing is drawn any more
        }
    }

    private static Runnable redrawOf(Control target) {
        if (target.getData(REDRAW_KEY) instanceof Runnable redraw) {
            return redraw;
        }
        Runnable redraw = () -> {
            if (!target.isDisposed()) {
                target.redraw();
            }
        };
        target.setData(REDRAW_KEY, redraw);
        return redraw;
    }
}
