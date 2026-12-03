package br.com.wdc.store.view.remote.shell.teavm.views;

import static br.com.wdc.store.view.teavm.commons.Swc.spTheme;
import static br.com.wdc.store.view.teavm.commons.VNode.clsx;
import static br.com.wdc.store.view.teavm.commons.VNode.slot;

import br.com.wdc.store.presentation.presenter.RootScope;
import br.com.wdc.store.view.remote.shell.teavm.bridge.AbstractRemoteView;
import br.com.wdc.store.view.teavm.commons.I18n;
import br.com.wdc.store.view.teavm.commons.SelUtility;
import br.com.wdc.store.view.teavm.commons.Toast;
import br.com.wdc.store.view.teavm.commons.VNode;

/**
 * Root view: hosts the current content view (login or home) and shows each unexpected error as a toast. Equivalent to RootView in remote.shell.react and
 * RootViewVDom in teavm.web.
 */
public class RootView extends AbstractRemoteView {

    public static final String VIEW_ID = RootScope.CLASS_ID;

    @SuppressWarnings({ "java:S1214", "static-access" })
    private interface Sel {
        SelUtility u = SelUtility.INSTANCE;

        String ROOT = clsx(u.FLEX_COL, u.H_FULL, u.OVERFLOW_HIDDEN);
        String CONTENT = clsx(u.FLEX_COL, u.FLEX_GROW, u.MIN_H_0);
    }

    /** The count of the last unexpected error shown: a toast goes out only for a new one. */
    private int shownErrorSeq;

    public RootView(String vsid) {
        super(vsid, "sp-theme");
        getElement().setAttribute("color", "light");
        getElement().setAttribute("scale", "medium");
        getElement().setAttribute("system", "spectrum");
        getElement().setAttribute("class", Sel.ROOT);
    }

    @Override
    protected VNode render() {
        var scope = scope();
        var contentVsid = scope.getString("contentViewId");
        var contentEl = getChildViewElement(contentVsid);
        // An unexpected error: a toast over the content, once per error (the count tells a new one)
        var errorSeq = scope.getInt("errorSeq");
        if (errorSeq != this.shownErrorSeq) {
            this.shownErrorSeq = errorSeq;
            Toast.error(I18n.text(getMessage("errorMessage")));
        }

        // @formatter:off
        return spTheme("light", "medium", "spectrum").cls(Sel.ROOT).children(
          slot(contentEl).cls(Sel.CONTENT));
        // @formatter:on
    }
}
