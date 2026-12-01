package br.com.wdc.store.view.swt;

import java.util.Collection;

import br.com.wdc.framework.cube.AbstractPresenter;
import br.com.wdc.framework.cube.PresenterBase;
import br.com.wdc.framework.cube.Scope;

/** Whether a scope is still in use by the presenters of the application. */
public final class LiveScopes {

    private LiveScopes() {
        // NOOP
    }

    /**
     * Whether the scope belongs to one of the presenters: it is the scope of one, or a segment or row held, up its
     * owners ({@link Scope#owner}), by the scope of one. A released presenter is no longer among them.
     */
    public static boolean isLive(Scope scope, Collection<? extends PresenterBase> presenters) {
        if (scope == null) {
            return false;
        }
        var top = scope;
        while (top.owner() != null) {
            top = top.owner();
        }
        for (var presenter : presenters) {
            if (presenter instanceof AbstractPresenter<?> bound && bound.scope() == top) {
                return true;
            }
        }
        return false;
    }
}
