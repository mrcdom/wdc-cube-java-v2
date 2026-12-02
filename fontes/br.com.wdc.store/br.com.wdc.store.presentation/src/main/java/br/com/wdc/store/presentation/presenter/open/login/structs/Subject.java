package br.com.wdc.store.presentation.presenter.open.login.structs;

import java.io.Serializable;

import br.com.wdc.framework.domain.projection.ProjectionValues;
import br.com.wdc.store.domain.user.User;

public class Subject implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long id;

    private String nickName;

    /**
     * What the user was when signed in ({@code AuthResult.userStamp}): compared later with what the user is, it tells
     * whether they changed. Kept where the presenters run — in a server, it never reaches the client.
     */
    private String stamp;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getNickName() {
        return nickName;
    }

    public void setNickName(String ninkName) {
        this.nickName = ninkName;
    }
    
    public String getStamp() {
        return stamp;
    }

    public void setStamp(String stamp) {
        this.stamp = stamp;
    }

    public static User projection() {
        var pv = ProjectionValues.INSTANCE;

        var prj = new User()
                .withId(pv.i64)
                .withName(pv.str);
        return prj;
    }

    public static Subject create(User src) {
        if (src == null) {
            return null;
        }

        Subject tgt = new Subject();
        tgt.id = src.id();
        tgt.nickName = src.name();
        return tgt;
    }

}
