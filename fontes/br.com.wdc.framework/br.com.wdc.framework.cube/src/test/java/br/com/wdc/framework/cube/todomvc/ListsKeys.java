package br.com.wdc.framework.cube.todomvc;

import br.com.wdc.framework.cube.CubeIntent;
import br.com.wdc.framework.cube.CubePlace;

/** {@code /lists}: the user's lists; the area every list lives in, which checks the session. */
class ListsKeys extends RootKeys {

    static final CubePlace PLACE = RootKeys.PLACE.child("lists", ListsPresenter::new);

    ListsKeys(TodoApp app) {
        this(app, null);
    }

    ListsKeys(TodoApp app, CubeIntent intent) {
        this(app, intent, PLACE);
    }

    protected ListsKeys(TodoApp app, CubeIntent intent, CubePlace place) {
        super(app, intent, place);
    }
}
