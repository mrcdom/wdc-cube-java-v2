package br.com.wdc.store.view.swt;

import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

import br.com.wdc.framework.cube.Scope;

/**
 * Minimal contract that {@link AbstractViewSwt} depends on from its host application.
 * <p>
 * Implemented by {@code StoreSwtApplication} (local desktop) and
 * {@code StoreSwtRemoteApp} (remote shell), allowing the shared SWT view
 * classes in {@code swt.commons} to be reused in both contexts.
 */
public interface SwtApp {

    /** The SWT {@link Display} driving the UI event loop. */
    Display getDisplay();

    /** The main application {@link Shell}. Used by {@code RootViewSwt} to attach itself. */
    Shell getShell();

    /**
     * A hidden off-screen {@link Composite} where views are created before
     * being slotted into the visible layout.
     */
    Composite getOffscreen();

    /**
     * Schedules {@code view} for a repaint on the next frame tick.
     * Must be callable from any thread.
     */
    void markDirty(AbstractViewSwt view);

    /**
     * Registers a {@link Composite} as the root pane in the application shell.
     * Called by {@code RootViewSwt} when it is first mounted.
     */
    void setRootPane(Composite pane);

    /**
     * Dispatches {@code action} for execution.
     * <ul>
     *   <li><b>Local mode</b>: runs on the dedicated presenter worker thread.</li>
     *   <li><b>Remote mode</b>: runs inline (WS submit is non-blocking).</li>
     * </ul>
     */
    void runAction(Runnable action);

    /**
     * Called when a view action throws an unexpected exception.
     * Default implementation does nothing (override to show error dialogs).
     */
    default void onActionError(String context, Throwable e) {
        // Default: silent — implementations may override to show a dialog
    }

    /**
     * The view that draws a scope; {@code null} for none. The local application makes it from its catalog the first
     * time; the remote shell looks up the view the host referred to when the scope was rebuilt.
     */
    AbstractViewSwt viewOf(Scope scope);

    /**
     * No view holds this one any more. The local application releases it; the remote shell waits for the host, which
     * says which views are gone.
     */
    void viewLeft(AbstractViewSwt view);

    /**
     * Whether the view still draws a scope the presenters use, asked on the action thread before an action of the view
     * runs. The local application checks that the scope, or the scope that holds it, belongs to a live presenter; the
     * remote shell leaves that to the host.
     */
    default boolean drawsLiveScope(AbstractViewSwt view) {
        return true;
    }

    /** The view was released: it no longer draws a scope. */
    void forgetView(AbstractViewSwt view);
}
