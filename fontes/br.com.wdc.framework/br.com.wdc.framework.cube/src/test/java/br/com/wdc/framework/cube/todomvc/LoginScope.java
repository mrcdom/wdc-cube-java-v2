package br.com.wdc.framework.cube.todomvc;

import br.com.wdc.framework.cube.ActionOf;
import br.com.wdc.framework.cube.Prop;
import br.com.wdc.framework.cube.Scope;

public final class LoginScope extends Scope {

    public final Prop<String> next = prop();

    public ActionOf<String> onSignIn;
}
