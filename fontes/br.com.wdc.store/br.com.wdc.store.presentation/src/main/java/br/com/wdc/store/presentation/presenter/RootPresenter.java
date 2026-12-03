package br.com.wdc.store.presentation.presenter;

import org.apache.commons.lang3.StringUtils;

import br.com.wdc.framework.commons.log.Log;
import br.com.wdc.framework.cube.AbstractCubePresenter;
import br.com.wdc.framework.cube.CubeIntent;
import br.com.wdc.framework.cube.Scope;
import br.com.wdc.framework.cube.ScopeSlot;
import br.com.wdc.framework.domain.security.AuthenticationService;
import br.com.wdc.store.domain.user.UserCriteria;
import br.com.wdc.store.domain.user.UserRepository;
import br.com.wdc.store.i18n.Messages;
import br.com.wdc.store.presentation.StorageKeys;
import br.com.wdc.store.presentation.StoreApplication;
import br.com.wdc.store.presentation.presenter.open.login.LoginKeys;
import br.com.wdc.store.presentation.presenter.open.login.structs.Subject;
import br.com.wdc.store.presentation.presenter.restricted.home.HomeKeys;

public class RootPresenter extends AbstractCubePresenter<StoreApplication> {

    // :: Public Class Fields

    private static final Log LOG = Log.getLogger(RootPresenter.class);

    // :: Public Instance Fields

    public final RootScope scope = bind(new RootScope());

    // :: Internal Instance Fields

    private final ScopeSlot contentSlot;

    // :: Constructor

    public RootPresenter(StoreApplication app) {
        super(app);
        this.contentSlot = this::setContent;
    }

    // :: Cube API

    @Override
    public boolean applyParameters(CubeIntent intent, boolean initialization, boolean deepest) {
        if (initialization) {
            tryAutoLogin();
        }

        if (deepest) {
            // The root has no screen of its own: it goes on to the home (which sends to the login when there is no user)
            new HomeKeys(this.app, intent).flip();
            return false;
        } else {
            // Does not accept changing user id at URL
            var keys = new RootKeys(this.app, intent);
            if (this.app.getSubject() != null) {
                keys.withUserId(this.app.getSubject().getId());
            }
            keys.withParentSlot(this.contentSlot);
        }

        return true;
    }

    /**
     * Attempts auto-login using a persistent token stored as app attribute.
     * Called once during initialization. If the token is valid, sets the Subject
     * so the user skips the login screen.
     */
    private void tryAutoLogin() {
        var token = this.app.clientPersistentStore().secure().get(StorageKeys.AUTH_TOKEN);
        if (StringUtils.isBlank(token)) {
            return;
        }

        var authService = AuthenticationService.BEAN.get();
        if (authService == null) {
            return;
        }

        var authResult = authService.loginWithPersistentToken(token);
        if (authResult == null) {
            LOG.info("Auto-login failed: invalid or expired token");
            this.app.clientPersistentStore().secure().remove(StorageKeys.AUTH_TOKEN);
            return;
        }

        // Fetch user and set Subject
        var users = UserRepository.BEAN.get().fetch(
                new UserCriteria()
                        .withUserId(authResult.userId())
                        .withProjection(Subject.projection()),
                0, 1);
        if (!authService.holdsSession()) {
            authService.logout(authResult.refreshToken()); // presenters in the server keep no session of the API
        }
        if (!users.isEmpty()) {
            var subject = Subject.create(users.get(0));
            subject.setStamp(authResult.userStamp());
            this.app.setSubject(subject);
            LOG.info("Auto-login successful for user: {}", authResult.userId());
        }
    }

    // :: The user changed

    /**
     * Signs the user out unless they are still what they signed in as ({@code Subject.stamp} against
     * {@link AuthenticationService#userStamp}): for when the user's sessions were ended — the password, the roles or
     * the login changed, or the user was deleted — or such a notice may have been missed. A user that cannot be checked
     * is signed out. Without an authentication service there are no sessions, and nothing to check.
     */
    public void signOutIfChanged() {
        var subject = this.app.getSubject();
        var authService = AuthenticationService.BEAN.get();
        if (subject == null || authService == null) {
            return;
        }
        String now;
        try {
            now = authService.userStamp(subject.getId());
        } catch (RuntimeException e) {
            LOG.warn("The signed-in user could not be checked: {}", e.getMessage());
            now = null;
        }
        if (now == null || !now.equals(subject.getStamp())) {
            expireSession();
        }
    }

    /**
     * The user is no longer what they signed in as: forgotten — with the cart and the persistent token — and the login
     * shown, saying their account changed. What a client app does when the server refuses its session.
     */
    public void expireSession() {
        this.app.clientSessionStore()
                .remove(StorageKeys.CART);
        this.app.clientPersistentStore()
                .secure()
                .remove(StorageKeys.AUTH_TOKEN);
        this.app.setSubject(null);
        new LoginKeys(this.app).flip();
        this.scope.errorMessage.set(Messages.errorSigninSessionEnded());
        // the same message again is still a new alert: the prop alone would not redraw
        this.update();
        LOG.info("Signed out: the user changed since signing in");
    }

    @Override
    public void publishParameters(CubeIntent intent) {
        if (this.app.getSubject() != null) {
            new RootKeys(this.app, intent)
                    .withUserId(this.app.getSubject().getId());
        }
    }

    // :: Messages

    public void alertUnexpectedError(String message, Exception caught) {
        this.alertUnexpectedError(LOG, message, caught);
    }

    /**
     * Shows an unexpected error: the user sees its cause, translated by the view ({@code error.unexpectedWithCause});
     * {@code message}, the code's own description of what failed, goes to the log only.
     */
    public void alertUnexpectedError(Log logger, String message, Throwable caught) {
        if (StringUtils.isBlank(caught.getMessage())) {
            this.scope.errorMessage.set(Messages.errorUnexpected());
        } else {
            this.scope.errorMessage.set(Messages.errorUnexpectedWithCause(caught.getMessage()));
        }
        // The same message again is still a new error: the count tells the view to show it again
        this.scope.errorSeq.set(this.scope.errorSeq.get() + 1);
        (logger != null ? logger : LOG).error(message, caught);
    }

    // :: Slots

    private void setContent(Scope content) {
        this.scope.content.set(content);
    }

}
