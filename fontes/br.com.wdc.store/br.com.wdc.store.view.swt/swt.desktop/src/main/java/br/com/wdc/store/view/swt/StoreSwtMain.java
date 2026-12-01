package br.com.wdc.store.view.swt;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StackLayout;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

import br.com.wdc.framework.commons.concurrent.ScheduledExecutor;
import br.com.wdc.framework.commons.log.Log;
import br.com.wdc.framework.commons.log.Slf4jLogFactory;
import br.com.wdc.framework.commons.util.Defer;
import br.com.wdc.framework.domain.security.CryptoProvider;
import br.com.wdc.framework.domain.security.JceCryptoProvider;
import br.com.wdc.store.domain.StoreConfig;
import br.com.wdc.store.i18n.StoreMessages;
import br.com.wdc.store.persistence.impl.LocalDataSource;
import br.com.wdc.store.persistence.impl.StoreRepositoryBootstrap;
import br.com.wdc.store.presentation.StorageKeys;
import br.com.wdc.store.presentation.presenter.RootKeys;
import br.com.wdc.store.scripts.sgbd.DBCreate;
import br.com.wdc.store.view.swt.util.I18n;
import br.com.wdc.store.view.swt.util.ProductImageCache;

public class StoreSwtMain {

    private static final Log LOG = Log.getLogger(StoreSwtMain.class);

    /** Kept alive for the app lifetime — NSApplication retains it after setApplicationIconImage. */
    @SuppressWarnings({"unused", "java:S1450", "java:S1068"})
    private static Image dockIconImage;

    private final Defer cleanUp = new Defer();
    private final Path workDir;
    private ScheduledExecutorService executorService;
    private volatile StoreSwtApplication app;
    private boolean devMode;

    /** Entry point: {@code [--workdir=<folder>]}, or {@code STORE_WORKDIR} ({@link StoreConfig}). */
    public static void main(String[] args) {
        Path workDir;
        try {
            workDir = StoreConfig.resolveWorkDir(args, System.getenv());
        } catch (IllegalStateException e) {
            System.err.println(e.getMessage());
            System.exit(2);
            return;
        }
        Log.setFactory(new Slf4jLogFactory());
        installGtkFonts();
        new StoreSwtMain(workDir).run();
    }

    public StoreSwtMain(Path workDir) {
        this.workDir = workDir;
    }

    /**
     * On GTK/Linux, SWT's {@code display.loadFont()} adds the font to fontconfig
     * app-fonts but Pango's font map cache is NOT refreshed in the same JVM session.
     * Pre-installing fonts to {@code ~/.local/share/fonts/} and running
     * {@code fc-cache -f} ensures they are visible to Pango before Display is created.
     */
    private static void installGtkFonts() {
        if (!"gtk".equals(org.eclipse.swt.SWT.getPlatform())) return;
        try {
            var fontsDir = Path.of(System.getProperty("user.home"), ".local", "share", "fonts");
            Files.createDirectories(fontsDir);
            var fontResource = StoreSwtMain.class.getClassLoader()
                    .getResourceAsStream("fonts/bootstrap-icons.ttf");
            if (fontResource == null) {
                LOG.warn("bootstrap-icons.ttf not found in classpath, icons will not render");
                return;
            }
            var dest = fontsDir.resolve("bootstrap-icons.ttf");
            try (fontResource) {
                Files.copy(fontResource, dest, StandardCopyOption.REPLACE_EXISTING);
            }
            var result = new ProcessBuilder("fc-cache", "-f", fontsDir.toString())
                    .redirectErrorStream(true)
                    .start();
            result.waitFor();
            LOG.info("GTK fonts installed to {}", dest);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOG.warn("Failed to pre-install GTK fonts: {}", e.getMessage());
        } catch (IOException e) {
            LOG.warn("Failed to pre-install GTK fonts: {}", e.getMessage());
        }
    }

    private void run() {
        try {
            init(cleanUp);
        } catch (Exception e) {
            LOG.error("Failed to initialize application", e);
            System.exit(1);
        }

        var display = Display.getDefault();
        try {
            // macOS: must be called AFTER Display.getDefault() — Display's constructor calls
            // NSApplicationLoad() which reinitialises NSApplication and overrides any
            // icon set via -Xdock:icon or apple.awt.application.icon.
            var appIcon = loadAppIcon(display);
            setDockIcon(appIcon);

            var shell = new Shell(display, SWT.SHELL_TRIM);
            if (appIcon != null) {
                shell.setImage(appIcon);
            }
            shell.setText(I18n.text(StoreMessages.APP_NAME));
            shell.setSize(800, 820);

            var monitor = display.getPrimaryMonitor().getBounds();
            var size = shell.getSize();
            shell.setLocation((monitor.width - size.x) / 2, (monitor.height - size.y) / 2);

            shell.setLayout(new StackLayout());

            this.app = new StoreSwtApplication(display, shell);
            cleanUp.push(this.app::release);

            // A failure in a listener is logged and alerted; the event loop goes on
            display.setRuntimeExceptionHandler(caught -> this.app.alertFromUiThread("UI event", caught));
            display.setErrorHandler(caught -> this.app.alertFromUiThread("UI event", caught));

            this.app.setDevMode(this.devMode);
            this.app.start();

            // The user's sign-in comes back with the persistent token, when the root presenter starts (tryAutoLogin)
            var savedIntent = tryRestoreIntent();
            if (savedIntent != null) {
                this.app.safeGo(savedIntent);
            } else {
                this.app.runPresenterAction(() -> new RootKeys(this.app).flip());
            }
            this.app.runPresenterAction(() -> this.app.markAllViewsDirty());

            shell.open();

            while (!shell.isDisposed()) {
                if (!display.readAndDispatch()) {
                    display.sleep();
                }
            }
        } finally {
            try {
                stop();
            } catch (RuntimeException caught) {
                LOG.error("Failed to shut down cleanly", caught);
            } finally {
                if (!display.isDisposed()) {
                    display.dispose();
                }
            }
        }
    }

    private void init(Defer cleanUp) throws Exception {
        var config = StoreConfig.Internals.load(workDir);
        this.devMode = config.getBoolean("dev.mode", false);

        CryptoProvider.BEAN.set(new JceCryptoProvider());
        cleanUp.push(() -> CryptoProvider.BEAN.set(null));

        // Daemon threads: a timer left behind does not keep the process alive after the window closes
        this.executorService = Executors.newScheduledThreadPool(2, task -> {
            var thread = new Thread(task, "store-scheduler");
            thread.setDaemon(true);
            return thread;
        });
        cleanUp.push(() -> {
            this.executorService.shutdownNow();
            this.executorService = null;
        });

        // The tasks run as presenter actions; the ones due before the application exists run on the timer's thread
        ScheduledExecutor.BEAN.set(new ScheduledExecutorSwtAdapter(this.executorService, task -> {
            var current = this.app;
            if (current != null) {
                current.runPresenterAction(task);
            } else {
                task.run();
            }
        }));
        cleanUp.push(() -> ScheduledExecutor.BEAN.set(null));

        var dataDir = StoreConfig.getDataDir();
        var db = LocalDataSource.fromConfig(config, dataDir);

        StoreRepositoryBootstrap.initialize(db.dataSource(), config.getBoolean("database.logSql", false),
                db.dialect(), cleanUp);

        // A product image changed in this process: the window reads it again
        var imageChanges = br.com.wdc.store.persistence.impl.repository.ProductImageCache.onChanged(productId -> {
            if (productId != null) {
                ProductImageCache.getInstance().evict(productId);
            } else {
                ProductImageCache.getInstance().clear();
            }
        });
        cleanUp.push(imageChanges::remove);

        try (var connection = db.dataSource().getConnection()) {
            var command = new DBCreate()
                    .withConnection(connection);
            if (config.getBoolean("database.reset", false)) {
                command.withReset();
            }
            command.run();
        }

        LOG.info("Backend initialized with database {}", db.url());
    }

    /**
     * Sets the macOS Dock icon via {@code NSApplication.setApplicationIconImage()}.
     *
     * <p>Must be called <em>after</em> {@code Display.getDefault()} — SWT's Display constructor
     * calls {@code NSApplicationLoad()} which reinitialises {@code NSApplication} and resets any
     * icon previously set through {@code -Xdock:icon} or {@code apple.awt.application.icon}.
     *
     * <p>Uses SWT's own Cocoa internal bindings via reflection. The created {@code Image} is kept
     * in {@link #dockIconImage} for the app lifetime; {@code NSApplication} retains the underlying
     * {@code NSImage} after the call.
     */
    @SuppressWarnings("java:S3011")
    private static void setDockIcon(Image appIcon) {
        if (appIcon == null) {
            return;
        }
        dockIconImage = appIcon;
        try {
            var nsImageClass = Class.forName("org.eclipse.swt.internal.cocoa.NSImage");
            var handleField  = Image.class.getDeclaredField("handle");
            handleField.setAccessible(true);
            var nsImage = nsImageClass.getDeclaredConstructor(long.class)
                    .newInstance(handleField.getLong(appIcon));

            var nsAppClass = Class.forName("org.eclipse.swt.internal.cocoa.NSApplication");
            var sharedApp  = nsAppClass.getMethod("sharedApplication").invoke(null);
            nsAppClass.getMethod("setApplicationIconImage", nsImageClass).invoke(sharedApp, nsImage);
        } catch (Exception e) {
            LOG.debug("Could not set Dock icon via NSApplication: {}", e.getMessage());
        }
    }

    private static Image loadAppIcon(Display display) {
        try (var stream = StoreSwtMain.class.getResourceAsStream("/images/app-icon.png")) {
            if (stream == null) {
                LOG.debug("app-icon.png not found in classpath");
                return null;
            }
            return new Image(display, new ImageData(stream).scaledTo(512, 512));
        } catch (IOException e) {
            LOG.debug("Could not load app icon: {}", e.getMessage());
            return null;
        }
    }

    private void stop() {
        cleanUp.run();
    }

    /** The address the user left, when there is a persistent token to sign in with; the presenters check both. */
    private String tryRestoreIntent() {
        var storage = this.app.clientPersistentStore();
        var token = storage.secure().get(StorageKeys.AUTH_TOKEN);
        if (token == null || token.isBlank()) return null;

        var savedIntent = storage.get("session.intent");
        if (savedIntent == null || savedIntent.isBlank()) return null;

        // Don't restore login intent — let the root decide
        if (savedIntent.startsWith("login")) return null;

        return savedIntent;
    }
}
