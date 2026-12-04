package br.com.wdc.framework.cube.todomvc;

import br.com.wdc.framework.cube.AbstractCubePresenter;
import br.com.wdc.framework.cube.CubeIntent;
import br.com.wdc.framework.cube.ScopeSlot;

/** {@code /lists}: the user's lists, and the guard of the area: every entry checks the session (R8). */
final class ListsPresenter extends AbstractCubePresenter<TodoApp, ListsScope> {

    private ScopeSlot ownerSlot;

    ListsPresenter(TodoApp app) {
        super(app, new ListsScope());
        this.scope.onOpenList = actionOf(this::openList);
    }

    @Override
    public boolean applyParameters(CubeIntent intent, boolean initialization, boolean deepest) {
        if (!app.session.isValid(app.clock.now())) {
            new LoginKeys(app, intent).withNext(app.targetAddress(intent))
                    .flip();
            return false;
        }

        var keys = new ListsKeys(app, intent);
        this.ownerSlot = keys.parentSlot();
        if (initialization) {
            this.scope.lists.set(app.server.lists()
                    .stream()
                    .map(l -> l.id() + ":" + l.name())
                    .toList());
        }
        this.ownerSlot.setScope(this.scope);
        if (deepest) {
            this.scope.content.set(null);
        } else {
            keys.withParentSlot(this.scope.content::set);
        }
        app.faults.checkApply("lists");
        return true;
    }

    private void openList(String listId) {
        new ListKeys(app).withListId(listId)
                .withFilter(ListKeys.ALL)
                .flip();
    }

    @Override
    public void release() {
        app.faults.checkRelease("lists");
    }
}
