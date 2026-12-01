package br.com.wdc.store.view.swt;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import br.com.wdc.framework.cube.AbstractPresenter;
import br.com.wdc.framework.cube.CubeApplication;
import br.com.wdc.framework.cube.PresenterBase;
import br.com.wdc.framework.cube.Prop;
import br.com.wdc.framework.cube.Scope;

public class LiveScopesTest {

    static class PageScope extends Scope {
        final Prop<RowScope> panel = prop();
        final Prop<List<RowScope>> rows = prop();
    }

    static class RowScope extends Scope {
    }

    static class PagePresenter extends AbstractPresenter<CubeApplication> {
        final PageScope scope = bind(new PageScope());

        PagePresenter() {
            super(null);
        }
    }

    @Test
    public void aPresenterScopeAndWhatItHoldsAreLiveWhileThePresenterIs() {
        var presenter = new PagePresenter();
        var panel = new RowScope();
        var row = new RowScope();
        presenter.scope.panel.set(panel);
        presenter.scope.rows.set(List.of(row));
        var presenters = new ArrayList<PresenterBase>(List.of(presenter));

        assertTrue(LiveScopes.isLive(presenter.scope, presenters));
        assertTrue(LiveScopes.isLive(panel, presenters));
        assertTrue(LiveScopes.isLive(row, presenters));

        // The presenter is released: an action queued on its screen finds nothing live
        presenters.clear();
        assertFalse(LiveScopes.isLive(presenter.scope, presenters));
        assertFalse(LiveScopes.isLive(panel, presenters));
        assertFalse(LiveScopes.isLive(row, presenters));
    }

    @Test
    public void aScopeNoPresenterHoldsIsNotLive() {
        var presenters = List.<PresenterBase>of(new PagePresenter());
        assertFalse(LiveScopes.isLive(new RowScope(), presenters));
        assertFalse(LiveScopes.isLive(null, presenters));
    }
}
