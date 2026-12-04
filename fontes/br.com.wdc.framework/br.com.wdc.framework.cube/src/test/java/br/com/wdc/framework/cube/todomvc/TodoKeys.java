package br.com.wdc.framework.cube.todomvc;

import br.com.wdc.framework.cube.CubeIntent;
import br.com.wdc.framework.cube.CubePlace;

/** {@code /lists/:listId/todo/:id}: the detail of a todo, over its list. */
class TodoKeys extends ListKeys {

    static final CubePlace PLACE = ListKeys.PLACE.child("todo", TodoPresenter::new);

    private static final String ID = "td-id";

    TodoKeys(TodoApp app) {
        this(app, null);
    }

    TodoKeys(TodoApp app, CubeIntent intent) {
        super(app, intent, PLACE);
    }

    Long todoId() {
        return intent().getParameterAsLong(ID, null);
    }

    TodoKeys withTodoId(Long id) {
        intent().setParameter(ID, id);
        return this;
    }
}
