package br.com.wdc.store.presentation.presenter.open.login;

import org.apache.commons.lang3.StringUtils;

import br.com.wdc.framework.commons.lang.CoerceUtils;
import br.com.wdc.framework.commons.log.Log;
import br.com.wdc.framework.cube.AbstractCubePresenter;
import br.com.wdc.framework.cube.CubeIntent;
import br.com.wdc.framework.cube.FormParam;
import br.com.wdc.framework.cube.ScopeSlot;
import br.com.wdc.framework.domain.exception.AccessDeniedException;
import br.com.wdc.framework.domain.exception.OfflineException;
import br.com.wdc.framework.domain.exception.TooManyRequestsException;
import br.com.wdc.framework.domain.security.AuthenticationService;
import br.com.wdc.store.i18n.Messages;
import br.com.wdc.store.presentation.StorageKeys;
import br.com.wdc.store.presentation.StoreApplication;
import br.com.wdc.store.presentation.presenter.open.login.calls.CredentialsCheck;
import br.com.wdc.store.presentation.presenter.restricted.home.HomeKeys;

public class LoginPresenter extends AbstractCubePresenter<StoreApplication> {

    // :: Private Static

    private static final Log LOG = Log.getLogger(LoginPresenter.class);
    private static volatile boolean simulateSlowLogin;

    // :: Public Static

    public static void simulateSlowLogin(boolean value) {
        simulateSlowLogin = value;
    }

    // :: Public Instance Fields

    public final LoginScope scope = bind(new LoginScope());

    // :: Internal Instance Fields

    private ScopeSlot ownerSlot;

    // :: Constructor

    public LoginPresenter(StoreApplication app) {
        super(app);
        this.scope.onEnter = actionOf2(1, FormParam.asString("p.userName"),
                FormParam.of("p.password", v -> app.b64Decipher(CoerceUtils.asString(v))), this::enter);
        this.scope.onSync(formData -> {
            // The client already shows what it sends: no redraw to echo it back
            if (formData.containsKey("userName")) {
                scope.userName.setSilently(CoerceUtils.asString(formData.get("userName")));
            }
        });
    }

    // :: Cube API

    @Override
    public boolean applyParameters(CubeIntent intent, boolean initialization, boolean deepest) {
        // read on every navigation: a presenter reused by place may be offered another slot
        ownerSlot = new LoginKeys(app, intent).parentSlot();
        ownerSlot.setScope(this.scope);

        return true;
    }

    // :: Messages

    private void alertUserOrPasswordNotRecognize() {
        scope.errorCode.set(1);
        scope.errorMessage.set(Messages.errorSigninUnrecognized());
    }

    private void alertDatabaseIsOffline() {
        scope.errorCode.set(4);
        scope.errorMessage.set(Messages.errorDatabaseOffline());
    }

    private void alertAccessDenied(AccessDeniedException caught) {
        scope.errorCode.set(6);
        scope.errorMessage.set(Messages.errorAccessDenied(caught.getMessage()));

        LOG.warn("Access denied: {}", caught.getMessage());
    }

    private void alertTooManySignIns(TooManyRequestsException caught) {
        scope.errorCode.set(7);
        var seconds = caught.retryAfterSeconds();
        scope.errorMessage.set(seconds != null
                ? Messages.errorSigninTooManySeconds(seconds)
                : Messages.errorSigninTooMany());
    }

    /** The credentials were right, but what follows the sign-in failed: an unexpected error, not a connection one. */
    private void alertSignInFailed(Throwable caught) {
        scope.errorCode.set(8);
        scope.errorMessage.set(StringUtils.isBlank(caught.getMessage())
                ? Messages.errorUnexpected()
                : Messages.errorUnexpectedWithCause(caught.getMessage()));
        LOG.error("enter: the Home could not open after the sign-in", caught);
    }

    private void alertConnectionError(Throwable caught) {
        scope.errorCode.set(5);
        scope.errorMessage.set(Messages.errorConnection());

        LOG.error("Could not reach the server", caught);
    }

    // :: User Actions

    private void enter(String userName, String password) {
        scope.userName.set(userName);
        scope.loading.set(true);
        scope.errorCode.set(0);
        scope.errorMessage.set(null);

        if (simulateSlowLogin) {
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        CredentialsCheck.Result result;
        try {
            result = new CredentialsCheck()
                    .withUserName(userName)
                    .withPassword(password)
                    .run();
        } catch (Exception caught) {
            if (caught instanceof OfflineException) {
                this.alertDatabaseIsOffline();
                return;
            }
            if (caught instanceof TooManyRequestsException tmr) {
                app.setSubject(null);
                this.alertTooManySignIns(tmr);
                return;
            }
            if (caught instanceof AccessDeniedException ade) {
                app.setSubject(null);
                this.alertAccessDenied(ade);
                return;
            }

            LOG.error("enter", caught);
            this.alertConnectionError(caught);
            return;
        } finally {
            scope.loading.set(false);
        }

        if (result == null || result.subject() == null || result.subject().getId() == null) {
            app.setSubject(null);
            this.alertUserOrPasswordNotRecognize();
            return;
        }

        if (result.persistentToken() != null) {
            app.clientPersistentStore().secure().set(StorageKeys.AUTH_TOKEN, result.persistentToken());
        }
        app.setSubject(result.subject());
        try {
            new HomeKeys(app).flip();
        } catch (RuntimeException homeFailed) {
            // The credentials were right, but the Home could not open: the login stays as it was (the failed
            // navigation was undone), so the sign-in is undone too, and the login says so where it says the rest
            this.undoSignIn();
            this.alertSignInFailed(homeFailed);
        } catch (Error broken) {
            this.undoSignIn();
            throw broken;
        }
    }

    private void undoSignIn() {
        app.setSubject(null);
        var secure = app.clientPersistentStore().secure();
        secure.remove(StorageKeys.AUTH_TOKEN);
        var authService = AuthenticationService.BEAN.get();
        if (authService != null) {
            try {
                authService.logout(secure.get(StorageKeys.AUTH_REFRESH_TOKEN));
            } catch (RuntimeException logoutFailed) {
                LOG.warn("Ending the session of a sign-in whose Home failed: {}", logoutFailed.toString());
            }
        }
    }
}
