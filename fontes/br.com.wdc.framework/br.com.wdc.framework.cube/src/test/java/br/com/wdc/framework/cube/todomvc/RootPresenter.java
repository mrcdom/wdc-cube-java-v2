package br.com.wdc.framework.cube.todomvc;

import br.com.wdc.framework.cube.AbstractCubePresenter;
import br.com.wdc.framework.cube.CubeIntent;

/** {@code /}: the page frame. Going to it goes on to the lists, or to the login with no session. */
final class RootPresenter extends AbstractCubePresenter<TodoApp, AppScope> {

    RootPresenter(TodoApp app) {
        super(app, new AppScope());
        app.appScope = this.scope;
    }

    @Override
    public boolean applyParameters(CubeIntent intent, boolean initialization, boolean deepest) {
        if (deepest) {
            if (app.session.isValid(app.clock.now())) {
                new ListsKeys(app, intent).flip();
            } else {
                new LoginKeys(app, intent).flip();
            }
            return false;
        }
        new RootKeys(app, intent).withParentSlot(this.scope.content::set);
        app.faults.checkApply("app");
        return true;
    }

    @Override
    public void release() {
        app.faults.checkRelease("app");
    }
}
