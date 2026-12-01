package br.com.wdc.store.view.vaadin;

import com.vaadin.flow.component.AttachEvent;
import com.vaadin.flow.component.ClientCallable;
import com.vaadin.flow.component.DetachEvent;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.router.Route;

import br.com.wdc.framework.commons.log.Log;
import br.com.wdc.store.presentation.presenter.RootKeys;

@Route("")
public class MainLayout extends Div {

    private static final long serialVersionUID = 4950391997168214131L;
    private static final Log LOG = Log.getLogger(MainLayout.class);

    private transient StoreVaadinApplication app;

    public MainLayout() {
        setSizeFull();
        addClassName("main-layout");
    }

    @Override
    protected void onAttach(AttachEvent attachEvent) {
        super.onAttach(attachEvent);

        var ui = attachEvent.getUI();

        // The store's design tokens, then the application stylesheet that maps Lumo onto them
        ui.getPage().addStyleSheet("styles/tokens.css");
        ui.getPage().addStyleSheet("styles/app.css");

        // A reloaded page (F5) takes back its application, found by the signed location in its address; any other
        // page starts an application of its own
        ui.getPage().executeJs("return window.location.hash")
                .then(String.class, hash -> {
                    if (hash != null && hash.startsWith("#") && hash.length() > 1) {
                        var signedIntent = hash.substring(1);
                        var cached = StoreVaadinApplication.restoreFromCache(signedIntent);
                        if (cached != null) {
                            // Restore existing app — presenters are preserved, only Vaadin components are recreated
                            this.app = cached;
                            this.app.reattach(ui, this);
                            var location = this.app.getIntentSigner().stripSignature(signedIntent);
                            LOG.info("Application restored from cache, re-navigating to: {}", location);
                            try {
                                this.app.go(location);
                            } catch (Exception e) {
                                LOG.error("Failed to restore navigation to: {}", location, e);
                            }
                            return;
                        }
                    }
                    // No cache hit — start fresh
                    initFreshApp(ui);
                });

        // Listen for browser back/forward via popstate on hash changes
        ui.getPage().executeJs(
                "window.addEventListener('popstate', () => {" +
                "  const hash = window.location.hash;" +
                "  if (hash && hash.length > 1) {" +
                "    $0.$server.onHashChanged(hash.substring(1));" +
                "  }" +
                "});", getElement());
    }

    private void initFreshApp(com.vaadin.flow.component.UI ui) {
        this.app = new StoreVaadinApplication(ui);
        this.app.setRootContainer(this);
        new RootKeys(this.app).flip();
    }

    @ClientCallable
    private void onHashChanged(String hash) {
        if (this.app != null && hash != null && !hash.isBlank()) {
            LOG.debug("Browser back/forward to: {}", hash);
            this.app.handleBrowserNavigation(hash);
        }
    }

    @Override
    protected void onDetach(DetachEvent detachEvent) {
        if (this.app != null) {
            // Only the page that holds the application lets it go; one another page took back is that page's. A
            // cached application waits a while for a reload to take it back.
            if (this.app.getUI() == detachEvent.getUI() && !this.app.detached()) {
                this.app.release();
            }
            this.app = null;
        }
        super.onDetach(detachEvent);
    }
}
