package br.com.wdc.framework.cube.todomvc;

import br.com.wdc.framework.cube.CubeIntent;
import br.com.wdc.framework.cube.CubePlace;

/** {@code /lists/:listId?filter=…}: one presenter serves every list. */
class ListKeys extends ListsKeys {

    static final CubePlace PLACE = ListsKeys.PLACE.child("list", ListPresenter::new);

    private static final String ID = "ls-id";
    private static final String FILTER = "ls-filter";

    static final String ALL = "all";
    static final String ACTIVE = "active";
    static final String COMPLETED = "completed";

    ListKeys(TodoApp app) {
        this(app, null);
    }

    ListKeys(TodoApp app, CubeIntent intent) {
        this(app, intent, PLACE);
    }

    protected ListKeys(TodoApp app, CubeIntent intent, CubePlace place) {
        super(app, intent, place);
    }

    String listId() {
        return intent().getParameterAsString(ID, null);
    }

    ListKeys withListId(String id) {
        intent().setParameter(ID, id);
        return this;
    }

    /** all, active or completed; anything else is all. */
    String filter() {
        var filter = intent().getParameterAsString(FILTER, ALL);
        return ACTIVE.equals(filter) || COMPLETED.equals(filter) ? filter : ALL;
    }

    ListKeys withFilter(String filter) {
        intent().setParameter(FILTER, ALL.equals(filter) ? null : filter);
        return this;
    }
}
