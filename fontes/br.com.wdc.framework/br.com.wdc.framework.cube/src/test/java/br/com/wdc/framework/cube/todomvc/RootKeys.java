package br.com.wdc.framework.cube.todomvc;

import br.com.wdc.framework.cube.CubeIntent;
import br.com.wdc.framework.cube.CubeKeys;
import br.com.wdc.framework.cube.CubePlace;
import br.com.wdc.framework.cube.ScopeSlot;

/** {@code /}: goes on to the lists, or to the login with no session. */
class RootKeys extends CubeKeys<TodoApp> {

    static final CubePlace PLACE = CubePlace.root("app", RootPresenter::new);

    private static final String PARENT_SLOT = "rt-parent-slot";

    RootKeys(TodoApp app, CubeIntent intent) {
        super(app, intent, PLACE);
    }

    protected RootKeys(TodoApp app, CubeIntent intent, CubePlace place) {
        super(app, intent, place);
    }

    ScopeSlot parentSlot() {
        return intent().getSlot(PARENT_SLOT);
    }

    RootKeys withParentSlot(ScopeSlot slot) {
        intent().setSlot(PARENT_SLOT, slot);
        return this;
    }
}
