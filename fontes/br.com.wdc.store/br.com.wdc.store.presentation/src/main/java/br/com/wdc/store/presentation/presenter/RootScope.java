package br.com.wdc.store.presentation.presenter;

import br.com.wdc.framework.cube.Prop;
import br.com.wdc.framework.cube.Scope;
import br.com.wdc.store.i18n.Message;

/**
 * What the root draws ({@link RootPresenter}): the scope of the presenter below, and the unexpected error of the last
 * action that failed, which the view shows as a passing notice (a toast) over what is on the screen.
 */
public class RootScope extends Scope {

    public static final String CLASS_ID = "f2d345c4a610";

    /** The scope of the presenter below (the home, the login): the view layer draws it. */
    public final Prop<Scope> content = prop();
    /** What the last unexpected error says. */
    public final Prop<Message> errorMessage = prop();
    /**
     * Counts the unexpected errors: a view shows a toast when it changes, not when the scope is sent again for another
     * reason. The same message twice is two errors, and two toasts.
     */
    public final Prop<Integer> errorSeq = prop(0);

}
