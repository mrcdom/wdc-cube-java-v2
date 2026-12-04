package br.com.wdc.framework.cube.todomvc;

import br.com.wdc.framework.cube.Prop;
import br.com.wdc.framework.cube.Scope;

/** The page frame: what the root shows, and the notices any presenter emits (R9). */
public final class AppScope extends Scope {

    public final Prop<Scope> content = prop();

    /**
     * The last notice, and how many were emitted: the view shows it as a toast when the count changes. Kept by a failed
     * navigation: a notice it emitted explains what happened, next to the failure.
     */
    public final Prop<String> notice = keptProp(null);
    public final Prop<Integer> noticeSeq = keptProp(0);

    /** How many unexpected errors were alerted: the view shows a toast when it changes. */
    public final Prop<Integer> errorSeq = prop(0);
}
