package br.com.wdc.store.view.vaadin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;

import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.server.VaadinRequest;
import com.vaadin.flow.server.VaadinService;
import com.vaadin.flow.server.VaadinSession;

import br.com.wdc.framework.commons.log.Log;
import br.com.wdc.framework.commons.storage.ClientStorage;
import br.com.wdc.framework.commons.storage.InMemoryClientStorage;
import br.com.wdc.framework.cube.CubePresenter;
import br.com.wdc.framework.cube.Scope;
import br.com.wdc.store.presentation.StoreApplication;
import br.com.wdc.store.presentation.presenter.RootScope;
import br.com.wdc.store.presentation.presenter.open.login.LoginScope;
import br.com.wdc.store.presentation.presenter.restricted.cart.CartScope;
import br.com.wdc.store.presentation.presenter.restricted.home.HomeScope;
import br.com.wdc.store.presentation.presenter.restricted.products.ProductScope;
import br.com.wdc.store.presentation.presenter.restricted.receipt.ReceiptScope;
import br.com.wdc.store.view.vaadin.impl.CartViewVaadin;
import br.com.wdc.store.view.vaadin.impl.HomeViewVaadin;
import br.com.wdc.store.view.vaadin.impl.LoginViewVaadin;
import br.com.wdc.store.view.vaadin.impl.ProductViewVaadin;
import br.com.wdc.store.view.vaadin.impl.ProductsPanelViewVaadin;
import br.com.wdc.store.view.vaadin.impl.PurchasesPanelViewVaadin;
import br.com.wdc.store.view.vaadin.impl.ReceiptViewVaadin;
import br.com.wdc.store.view.vaadin.impl.RootViewVaadin;
import br.com.wdc.store.view.vaadin.impl.cart.CartItemViewVaadin;
import br.com.wdc.store.view.vaadin.util.I18n;
import br.com.wdc.store.view.vaadin.util.IntentSigner;

public class StoreVaadinApplication extends StoreApplication implements AppCache.Cached {

    private static final Log LOG = Log.getLogger(StoreVaadinApplication.class);

    /** The session attribute that holds its {@link AppCache}. */
    static final String CACHE_ATTRIBUTE = AppCache.class.getName();

    /** The view of each scope class: the presenters', the segments' and the rows'. */
    private static final Map<Class<?>, BiFunction<StoreVaadinApplication, Scope, AbstractViewVaadin<?>>> VIEWS = Map.of(
            RootScope.class, (app, s) -> new RootViewVaadin(app, (RootScope) s),
            LoginScope.class, (app, s) -> new LoginViewVaadin(app, (LoginScope) s),
            HomeScope.class, (app, s) -> new HomeViewVaadin(app, (HomeScope) s),
            ProductScope.class, (app, s) -> new ProductViewVaadin(app, (ProductScope) s),
            CartScope.class, (app, s) -> new CartViewVaadin(app, (CartScope) s),
            ReceiptScope.class, (app, s) -> new ReceiptViewVaadin(app, (ReceiptScope) s),
            CartScope.CartItemScope.class, (app, s) -> new CartItemViewVaadin(app, (CartScope.CartItemScope) s),
            HomeScope.ProductsPanelScope.class, (app, s) -> new ProductsPanelViewVaadin(app, (HomeScope.ProductsPanelScope) s),
            HomeScope.PurchasesPanelScope.class, (app, s) -> new PurchasesPanelViewVaadin(app, (HomeScope.PurchasesPanelScope) s));

    /** The view of each scope drawn, until it is released. */
    private final Map<Scope, AbstractViewVaadin<?>> views = Collections.synchronizedMap(new IdentityHashMap<>());

    private UI ui;
    private Div rootContainer;
    private final Map<String, AbstractViewVaadin<?>> dirtyViewMap = new ConcurrentHashMap<>();
    private final AtomicBoolean navigatingFromBrowser = new AtomicBoolean(false);
    private final IntentSigner intentSigner = new IntentSigner();
    private final I18n i18n;
    /** The applications of this one's browser session; {@code null} outside a session. */
    private final AppCache<StoreVaadinApplication> cache;

    @Override
    protected Map<Integer, CubePresenter> createPresenterMap() {
        return new ConcurrentHashMap<>();
    }

    @Override
    protected Map<String, Object> createAttributeMap() {
        return new ConcurrentHashMap<>();
    }

    public StoreVaadinApplication(UI ui) {
        this.ui = ui;
        this.i18n = new I18n(localeOf(ui));
        this.cache = cacheOf(VaadinSession.getCurrent());
    }

    /** The applications kept for {@code session}; {@code null} when there is no session or it keeps none. */
    @SuppressWarnings("unchecked")
    public static AppCache<StoreVaadinApplication> cacheOf(VaadinSession session) {
        return session != null ? (AppCache<StoreVaadinApplication>) session.getAttribute(CACHE_ATTRIBUTE) : null;
    }

    /**
     * The browser's locale, from its {@code Accept-Language}. Without an {@code I18NProvider}, Vaadin's UI and session
     * locales are the server's default, not the browser's: they are the fallback only.
     */
    private static Locale localeOf(UI ui) {
        var session = VaadinSession.getCurrent();
        if (session != null && session.getBrowser() != null && session.getBrowser().getLocale() != null) {
            return session.getBrowser().getLocale();
        }
        if (ui != null && ui.getLocale() != null) {
            return ui.getLocale();
        }
        return session != null ? session.getLocale() : null;
    }

    /** The texts and formats of this user's language, picked from the browser once. */
    public I18n i18n() {
        return this.i18n;
    }

    /**
     * The application of this browser session that signed {@code signedLocation} and no page holds now; {@code null}
     * when there is none.
     */
    public static StoreVaadinApplication restoreFromCache(String signedLocation) {
        var cache = cacheOf(VaadinSession.getCurrent());
        var restored = cache != null ? cache.restore(signedLocation) : null;
        if (restored != null) {
            LOG.info("Restored application from cache");
        }
        return restored;
    }

    /**
     * The page that held this application went away: the cache keeps it for a while, for a reload to take it back.
     *
     * @return whether it is kept; when not, the caller releases it
     */
    public boolean detached() {
        return this.cache != null && this.cache.detached(this);
    }

    @Override
    public boolean verify(String signedLocation) {
        return this.intentSigner.verify(signedLocation);
    }

    public UI getUI() {
        return this.ui;
    }

    public IntentSigner getIntentSigner() {
        return this.intentSigner;
    }

    public void setRootContainer(Div rootContainer) {
        this.rootContainer = rootContainer;
    }

    public Div getRootContainer() {
        return this.rootContainer;
    }

    @Override
    public void release() {
        if (this.cache != null) {
            this.cache.remove(this);
        }
        this.dirtyViewMap.clear();
        var rootPresenter = this.getRootPresenter();
        if (rootPresenter != null) {
            // The root view, and with it every view it holds
            var rootView = this.views.get(rootPresenter.scope);
            if (rootView != null) {
                rootView.release();
            }
        }
        // Every presenter, leaf first
        super.release();
    }

    // :: Views

    /**
     * The view that draws the scope, made the first time it is asked for: from then on, a change in the scope redraws
     * that view. {@code null} for no scope.
     */
    public AbstractViewVaadin<?> viewOf(Scope scope) {
        if (scope == null) {
            return null;
        }
        AbstractViewVaadin<?> made;
        synchronized (this.views) {
            var existing = this.views.get(scope);
            if (existing != null) {
                return existing;
            }
            var factory = VIEWS.get(scope.getClass());
            if (factory == null) {
                throw new IllegalStateException("No view registered for scope " + scope.getClass().getName());
            }
            made = factory.apply(this, scope);
            this.views.put(scope, made);
        }
        scope.setUpdater(made.updater);
        // The first drawing
        made.update();
        return made;
    }

    /** The view was released: it no longer draws its scope. */
    void forgetView(AbstractViewVaadin<?> view) {
        this.views.remove(view.scope, view);
        this.dirtyViewMap.remove(view.instanceId(), view);
    }

    /** The views drawing a scope now. */
    public List<AbstractViewVaadin<?>> liveViews() {
        synchronized (this.views) {
            return new ArrayList<>(this.views.values());
        }
    }

    public void reattach(UI newUi, Div newRootContainer) {
        this.ui = newUi;
        this.rootContainer = newRootContainer;
        this.dirtyViewMap.clear();

        // Recreate Vaadin components in all views (old components are tied to destroyed UI)
        // Presenters and application state (subject, securityContext, cart) are preserved
        for (var view : this.liveViews()) {
            view.recreate();
        }
    }

    @Override
    public void updateHistory() {
        // The host draws the root presenter's scope; each view asks for the views of the scopes it holds
        var rootPresenter = this.getRootPresenter();
        if (rootPresenter != null) {
            this.viewOf(rootPresenter.scope);
        }

        // Mark all active views as dirty for UI refresh
        for (var view : this.liveViews()) {
            this.markDirty(view);
        }

        // Sync browser URL hash with current MVP intent (signed)
        try {
            var intent = this.newIntent();
            var intentStr = intent.toString();
            if (intentStr.equals(this.fragment)) {
                // Every action republishes the address; only a change becomes a history entry
                return;
            }
            this.fragment = intentStr;
            if (!navigatingFromBrowser.get()) {
                var signedUrl = intentSigner.sign(intentStr);
                this.keepUnder(signedUrl);
                Optional.ofNullable(this.ui).ifPresent(currentUi -> {
                    currentUi.access(() -> {
                        currentUi.getPage().executeJs(
                                "history.pushState(null, '', '#' + $0)", signedUrl);
                    });
                });
            }
        } catch (Exception e) {
            LOG.error("Failed to push browser history state", e);
        }
    }

    public void handleBrowserNavigation(String signedLocation) {
        if (!intentSigner.verify(signedLocation)) {
            LOG.warn("Rejected tampered URL: {}", signedLocation);
            // Re-push the current valid state to the browser
            if (this.fragment != null) {
                var signedUrl = intentSigner.sign(this.fragment);
                Optional.ofNullable(this.ui).ifPresent(currentUi -> {
                    currentUi.access(() -> {
                        currentUi.getPage().executeJs(
                                "history.replaceState(null, '', '#' + $0)", signedUrl);
                    });
                });
            }
            return;
        }

        var location = intentSigner.stripSignature(signedLocation);
        this.navigatingFromBrowser.set(true);
        try {
            this.go(location);
        } catch (Exception e) {
            LOG.error("Failed to handle browser navigation to: {}", location, e);
        } finally {
            this.navigatingFromBrowser.set(false);
        }
        // The address bar shows the location the browser went back or forward to
        this.keepUnder(signedLocation);
    }

    /** Keeps this application cached under the signature of {@code signedLocation}, the one its address shows. */
    private void keepUnder(String signedLocation) {
        if (this.cache != null) {
            this.cache.put(IntentSigner.extractSignature(signedLocation), this);
        }
    }

    @Override
    public String b64Cipher(String text) {
        throw new AssertionError("not implemented");
    }

    @Override
    public String b64Decipher(String b64Text) {
        throw new AssertionError("not implemented");
    }

    @Override
    public String getClientIp() {
        VaadinRequest request = VaadinService.getCurrentRequest();
        if (request == null) {
            return "127.0.0.1";
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    private final InMemoryClientStorage sessionStore    = new InMemoryClientStorage();
    private final InMemoryClientStorage persistentStore = new InMemoryClientStorage();

    @Override
    public ClientStorage clientSessionStore()    { return sessionStore; }

    @Override
    public ClientStorage clientPersistentStore() { return persistentStore; }

    public void markDirty(AbstractViewVaadin<?> view) {
        if (view.isReleased()) {
            return;
        }
        if (this.dirtyViewMap.putIfAbsent(view.instanceId(), view) == null) {
            this.scheduleFlush();
        }
    }

    private void scheduleFlush() {
        Optional.ofNullable(this.ui).ifPresent(currentUi -> {
            currentUi.access(this::flushDirtyViews);
        });
    }

    /** One paint cycle: the presenters commit their computed state, then the dirty views redraw. */
    private void flushDirtyViews() {
        if (this.dirtyViewMap.isEmpty()) {
            return;
        }
        this.commitComputedState();
        var iterator = this.dirtyViewMap.values().iterator();
        while (iterator.hasNext()) {
            var view = iterator.next();
            iterator.remove();
            view.redraw();
        }
    }
}
