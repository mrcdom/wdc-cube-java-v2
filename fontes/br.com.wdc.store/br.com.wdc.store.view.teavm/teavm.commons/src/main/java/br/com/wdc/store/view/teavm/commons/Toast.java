package br.com.wdc.store.view.teavm.commons;

import org.teavm.jso.dom.html.HTMLDocument;
import org.teavm.jso.dom.html.HTMLElement;

/**
 * A passing notice over the page (Spectrum's {@code <sp-toast>}), outside the virtual DOM: it closes by itself and is
 * not drawn again when the view that asked for it is.
 */
public final class Toast {

    /** How long a toast stays, in milliseconds (Spectrum's least is 6000). */
    private static final int TIMEOUT_MS = 8000;

    private static HTMLElement container;

    private Toast() {
        // NOOP
    }

    /** Shows {@code message} as an error toast. */
    public static void error(String message) {
        if (message == null || message.isEmpty()) {
            return;
        }
        var document = HTMLDocument.current();
        var toast = document.createElement("sp-toast");
        toast.setAttribute("variant", "negative");
        toast.setAttribute("timeout", String.valueOf(TIMEOUT_MS));
        toast.setAttribute("open", "");
        toast.setTextContent(message);
        toast.addEventListener("close", event -> {
            if (toast.getParentNode() != null) {
                toast.getParentNode().removeChild(toast);
            }
        });
        container().appendChild(toast);
    }

    /** The toasts' place: a theme of its own (the toasts' styles), fixed at the top center of the page. */
    private static HTMLElement container() {
        if (container == null || container.getParentNode() == null) {
            var document = HTMLDocument.current();
            container = document.createElement("sp-theme");
            container.setAttribute("color", "light");
            container.setAttribute("scale", "medium");
            container.setAttribute("system", "spectrum");
            container.setAttribute("style", "position:fixed;top:16px;left:50%;transform:translateX(-50%);"
                    + "z-index:1000;display:flex;flex-direction:column;gap:8px;");
            document.getBody().appendChild(container);
        }
        return container;
    }
}
