package br.com.wdc.store.view.teavm.views;

import static br.com.wdc.store.view.teavm.commons.Swc.*;
import static br.com.wdc.store.view.teavm.commons.VNode.*;

import org.teavm.jso.dom.html.HTMLDocument;

import br.com.wdc.store.presentation.presenter.RootScope;
import br.com.wdc.store.view.teavm.app.StoreTeaVMApplication;
import br.com.wdc.store.view.teavm.commons.I18n;
import br.com.wdc.store.view.teavm.commons.SelUtility;
import br.com.wdc.store.view.teavm.commons.Toast;
import br.com.wdc.store.view.teavm.commons.VNode;

public class RootView extends AbstractVDomView<RootScope> {

    @SuppressWarnings({"java:S1214", "static-access"})
    private interface Sel {
        SelUtility u = SelUtility.INSTANCE;

        String ROOT = clsx(u.FLEX_COL, u.H_FULL, u.OVERFLOW_HIDDEN);
        String CONTENT = clsx(u.FLEX_COL, u.FLEX_GROW, u.MIN_H_0);
    }

    private boolean appended;

    /** The count of the last unexpected error shown: a toast goes out only for a new one. */
    private int shownErrorSeq;

    public RootView(StoreTeaVMApplication app, RootScope scope) {
        super("root", app, scope,
                HTMLDocument.current().createElement("sp-theme"));
    }

    @Override
    public void doUpdate() {
        super.doUpdate();
        if (!this.appended) {
            HTMLDocument.current().getBody().appendChild(this.element);
            this.appended = true;
        }
    }

    @Override
    protected VNode render() {
        var contentElement = this.viewOf(this.scope.content.get()) instanceof AbstractViewTeaVM<?> v ? v.getElement() : null;
        // An unexpected error: a toast over the content, once per error (the count tells a new one)
        var errorSeq = this.scope.errorSeq.get();
        if (errorSeq != this.shownErrorSeq) {
            this.shownErrorSeq = errorSeq;
            Toast.error(I18n.text(this.scope.errorMessage.get()));
        }
        // @formatter:off
        return spTheme("light", "medium", "spectrum")
          .cls(Sel.ROOT)
          .children(
            slot(contentElement)
              .cls(Sel.CONTENT));
        // @formatter:on
    }
}
