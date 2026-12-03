package br.com.wdc.framework.cube;

public interface PresenterBase {

    /**
     * The scope this presenter shows: every presenter has one, given when it is made ({@link EmptyScope} when it shows
     * nothing). The scope belongs to the application: while a navigation runs, its props' first values go to that
     * navigation's journal, and a navigation that fails gives them back.
     */
    Scope scope();

    default void commitComputedState() {
        // NOOP
    }

    default void release() {
    	// NOOP
    }

}
