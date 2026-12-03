package br.com.wdc.store.view.remote.shell.cn1.views;

import com.codename1.components.ToastBar;
import com.codename1.ui.Container;
import com.codename1.ui.layouts.BorderLayout;

import br.com.wdc.store.view.remote.shell.cn1.StoreCn1RemoteApp;
import br.com.wdc.store.view.remote.shell.cn1.bridge.AbstractCn1View;
import br.com.wdc.store.view.remote.shell.cn1.bridge.BridgeSession;
import br.com.wdc.store.view.remote.shell.cn1.i18n.Texts;
import br.com.wdc.store.view.remote.shell.cn1.util.Cn1Dom;
import br.com.wdc.store.view.remote.shell.cn1.util.Json;
import br.com.wdc.store.view.remote.shell.cn1.widgets.Slot;

/**
 * App root (classId {@value #CLASS_ID}) — mounts the content view (login or home) and shows each unexpected error of
 * the presenters ({@code errorMessage}) as a toast over it.
 */
public class RootCn1View extends AbstractCn1View {

    public static final String CLASS_ID = "f2d345c4a610";

    private Slot slot;

    /** The count of the last unexpected error shown: a toast goes out only for a new one. */
    private int shownErrorSeq;

    public RootCn1View(String vsid, BridgeSession session, StoreCn1RemoteApp app) {
        super(vsid, session, app);
    }

    @Override
    protected Container build() {
        return Cn1Dom.render(new BorderLayout(), (dom, r) -> {
            slot = dom.slot(BorderLayout.CENTER);
        });
    }

    /**
     * Shows a new unexpected error as a toast, and <b>mounts</b> the content screen (login/home). The action that
     * failed changed nothing, so the content stays. The child's data update is dispatched by the bridge (the flush
     * dispatches doUpdate per received scope), so there is no manual propagation here.
     */
    @Override
    public void doUpdate() {
        int errorSeq = Json.intOf(scope(), "errorSeq");
        if (errorSeq != shownErrorSeq) {
            shownErrorSeq = errorSeq;
            String message = Texts.message(scope().get("errorMessage"));
            if (!message.isEmpty()) {
                ToastBar.showErrorMessage(message);
            }
        }
        slot.mount(childElement(Json.str(scope(), "contentViewId")));
    }
}
