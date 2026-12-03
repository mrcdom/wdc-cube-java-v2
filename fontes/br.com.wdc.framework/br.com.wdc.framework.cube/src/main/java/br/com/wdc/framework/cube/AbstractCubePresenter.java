package br.com.wdc.framework.cube;

/** A presenter of a place: navigation creates it, steps it with {@code applyParameters} and releases it. */
public class AbstractCubePresenter<A extends CubeApplication, S extends Scope> extends AbstractPresenter<A, S>
        implements CubePresenter {

    public AbstractCubePresenter(A app, S scope) {
        super(app, scope);
    }

    @Override
    public boolean applyParameters(CubeIntent intent, boolean initialization, boolean deepest) {
        return true;
    }

    @Override
    public void publishParameters(CubeIntent intent) {
        // NOOP
    }

}
