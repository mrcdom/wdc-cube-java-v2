package br.com.wdc.store.view.remote.shell.cn1.views;

import java.util.function.Consumer;

import com.codename1.ui.Container;
import com.codename1.ui.FontImage;
import com.codename1.ui.layouts.BorderLayout;

import br.com.wdc.store.view.remote.shell.cn1.Sel;
import br.com.wdc.store.view.remote.shell.cn1.StoreCn1RemoteApp;
import br.com.wdc.store.view.remote.shell.cn1.bridge.AbstractCn1View;
import br.com.wdc.store.view.remote.shell.cn1.bridge.BridgeSession;
import br.com.wdc.store.view.remote.shell.cn1.i18n.Texts;
import br.com.wdc.store.view.remote.shell.cn1.util.Cn1Dom;
import br.com.wdc.store.view.remote.shell.cn1.util.Guard;
import br.com.wdc.store.view.remote.shell.cn1.util.Json;
import br.com.wdc.store.view.remote.shell.cn1.widgets.Slot;

/**
 * App root (classId {@value #CLASS_ID}) — mounts the content view (login or home) and shows the presenters'
 * unexpected-error message ({@code errorMessage}) above it.
 */
public class RootCn1View extends AbstractCn1View {

    public static final String CLASS_ID = "f2d345c4a610";

    private static final Sel sel = Sel.INSTANCE;

    private Container error;
    private Consumer<String> errorText;
    private Slot slot;

    public RootCn1View(String vsid, BridgeSession session, StoreCn1RemoteApp app) {
        super(vsid, session, app);
    }

    @Override
    protected Container build() {
        return Cn1Dom.render(new BorderLayout(), (dom, r) -> {
            error = dom.boxX(BorderLayout.NORTH, alert -> {
                alert.setUIID(sel.ROOT_ERROR);
                dom.label(l -> {
                    l.setUIID(sel.ROOT_ERROR_ICON);
                    FontImage.setMaterialIcon(l, FontImage.MATERIAL_ERROR_OUTLINE, 4f);
                });
                errorText = Guard.text(dom.spanLabel(s -> s.setTextUIID(sel.ROOT_ERROR_TEXT)));
            });
            slot = dom.slot(BorderLayout.CENTER);
        });
    }

    /**
     * Shows the error message, when there is one, and <b>mounts</b> the content screen (login/home). The child's
     * data update is dispatched by the bridge (the flush dispatches doUpdate per received scope), so there is no
     * manual propagation here.
     */
    @Override
    public void doUpdate() {
        String message = Texts.message(scope().get("errorMessage"));
        errorText.accept(message);
        Guard.visible(error, !message.isEmpty());
        slot.mount(childElement(Json.str(scope(), "contentViewId")));
    }
}
