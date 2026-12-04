package br.com.wdc.framework.cube.todomvc;

import br.com.wdc.framework.cube.Action;
import br.com.wdc.framework.cube.Prop;
import br.com.wdc.framework.cube.Scope;

public final class TodoScope extends Scope {

    public final Prop<Long> todoId = prop();
    public final Prop<String> title = prop();

    public Action onClose;
}
