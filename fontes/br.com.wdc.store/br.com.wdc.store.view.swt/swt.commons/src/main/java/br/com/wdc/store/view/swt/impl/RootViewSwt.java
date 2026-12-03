package br.com.wdc.store.view.swt.impl;

import java.util.function.Supplier;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StackLayout;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.ToolTip;

import br.com.wdc.store.i18n.StoreMessages;
import br.com.wdc.store.presentation.presenter.RootScope;
import br.com.wdc.store.view.swt.AbstractViewSwt;
import br.com.wdc.store.view.swt.SwtApp;
import br.com.wdc.store.view.swt.util.I18n;
import br.com.wdc.store.view.swt.util.SlotComposite;

public class RootViewSwt extends AbstractViewSwt {

    public Supplier<RootScope> scopeSupplier;

    private boolean notRendered = true;
    private SlotComposite contentSlot;
    private AbstractViewSwt currentContentView;
    /** The count of the last unexpected error shown: a toast goes out only for a new one. */
    private int shownErrorSeq;

    public RootViewSwt(SwtApp app) {
        super("root", app, new Composite(app.getShell(), SWT.NONE));
        this.element.setLayout(new FillLayout());

        // Register this as the root pane in the application
        this.app.setRootPane(this.element);

        // Set as topControl of the Shell's StackLayout
        var shell = this.app.getShell();
        ((StackLayout) shell.getLayout()).topControl = this.element;
        shell.layout(true, true);
    }

    @Override
    public void doUpdate() {
        if (this.notRendered) {
            initialRender();
            this.notRendered = false;
        }

        var scope = this.scopeSupplier != null ? this.scopeSupplier.get() : null;
        var newContentView = scope != null && this.viewOf(scope.content.get()) instanceof AbstractViewSwt v ? v : null;
        if (this.currentContentView != newContentView) {
            this.contentSlot.setContent(newContentView != null ? newContentView.getElement() : null);
            this.currentContentView = newContentView;
            this.app.getShell().layout(true, true);
        }

        // An unexpected error: a toast over the content, once per error (the count tells a new one). The action that
        // failed changed nothing, so nothing waits for the user to acknowledge it
        var errorSeq = scope != null ? scope.errorSeq.get() : 0;
        if (scope != null && errorSeq != this.shownErrorSeq) {
            this.shownErrorSeq = errorSeq;
            var error = scope.errorMessage.get();
            if (error != null) {
                var shell = this.app.getShell();
                shell.getDisplay().asyncExec(() -> {
                    if (shell.isDisposed()) {
                        return;
                    }
                    var toast = new ToolTip(shell, SWT.BALLOON | SWT.ICON_ERROR);
                    toast.setText(I18n.text(StoreMessages.ALERT_TITLE));
                    toast.setMessage(I18n.text(error));
                    var area = shell.getClientArea();
                    toast.setLocation(shell.toDisplay(area.x + area.width / 2, area.y + 8));
                    toast.setAutoHide(true);
                    toast.setVisible(true);
                });
            }
        }
    }

    private void initialRender() {
        this.contentSlot = new SlotComposite(this.element, this.app.getOffscreen());
        this.element.layout(true, true);
    }
}
