package br.com.wdc.framework.cube.todomvc;

import br.com.wdc.framework.cube.CubeIntent;
import br.com.wdc.framework.cube.CubePlace;

/** {@code /login?next=…}. */
class LoginKeys extends RootKeys {

    static final CubePlace PLACE = RootKeys.PLACE.child("login", LoginPresenter::new);

    private static final String NEXT = "lg-next";

    LoginKeys(TodoApp app) {
        this(app, null);
    }

    LoginKeys(TodoApp app, CubeIntent intent) {
        super(app, intent, PLACE);
    }

    String next() {
        return intent().getParameterAsString(NEXT, null);
    }

    LoginKeys withNext(String address) {
        intent().setParameter(NEXT, address);
        return this;
    }
}
