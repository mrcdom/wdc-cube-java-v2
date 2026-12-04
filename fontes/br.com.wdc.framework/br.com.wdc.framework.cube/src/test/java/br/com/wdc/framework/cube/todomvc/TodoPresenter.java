package br.com.wdc.framework.cube.todomvc;

import br.com.wdc.framework.cube.AbstractCubePresenter;
import br.com.wdc.framework.cube.CubeIntent;
import br.com.wdc.framework.cube.ScopeSlot;

/** {@code /lists/:listId/todo/:id}: the detail of a todo, a dialog over the list. */
final class TodoPresenter extends AbstractCubePresenter<TodoApp, TodoScope> {

    private ScopeSlot ownerSlot;

    TodoPresenter(TodoApp app) {
        super(app, new TodoScope());
        this.scope.onClose = action(this::close);
    }

    @Override
    public boolean applyParameters(CubeIntent intent, boolean initialization, boolean deepest) {
        var keys = new TodoKeys(app, intent);
        this.ownerSlot = keys.parentSlot();
        var todo = app.server.fetchTodo(keys.listId(), keys.todoId());
        this.scope.todoId.set(todo.id());
        this.scope.title.set(todo.title());
        this.ownerSlot.setScope(this.scope);
        app.faults.checkApply("todo");
        return true;
    }

    @Override
    public void publishParameters(CubeIntent intent) {
        new TodoKeys(app, intent).withTodoId(this.scope.todoId.get());
    }

    private void close() {
        new ListKeys(app).flip();
    }

    @Override
    public void release() {
        app.faults.checkRelease("todo");
    }
}
