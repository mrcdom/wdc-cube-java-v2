package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import br.com.wdc.framework.commons.storage.ClientStorage;
import br.com.wdc.framework.commons.storage.InMemoryClientStorage;
import br.com.wdc.store.i18n.Messages;
import br.com.wdc.store.presentation.StorageKeys;
import br.com.wdc.store.presentation.presenter.open.login.LoginKeys;
import br.com.wdc.store.test.mock.StoreApplicationMock;
import br.com.wdc.store.test.mock.viewimpl.LoginViewMock;
import br.com.wdc.store.test.util.BasePresentationTest;

/**
 * An unexpected error is counted, so a view shows each one once as a toast; and a sign-in whose Home cannot open is
 * undone and said by the login, where it says a wrong password, as an unexpected error, not a connection problem.
 */
public class UnexpectedErrorTest extends BasePresentationTest {

    @Test
    public void theSameErrorTwice_isCountedTwice() {
        new LoginKeys(this.app).flip();
        var root = this.app.getRootView().scope;
        assertEquals(Integer.valueOf(0), root.errorSeq.get());

        this.app.alertUnexpectedError("test", new IllegalStateException("same"));
        this.app.alertUnexpectedError("test", new IllegalStateException("same"));

        assertEquals(Integer.valueOf(2), root.errorSeq.get());
        assertEquals(Messages.errorUnexpectedWithCause("same"), root.errorMessage.get());
    }

    /** An application whose session storage fails when the Home reads the kept cart: the Home cannot open. */
    static final class HomeFailsApp extends StoreApplicationMock {

        private final InMemoryClientStorage failing = new InMemoryClientStorage() {
            @Override
            public String get(String key) {
                if (StorageKeys.CART.equals(key)) {
                    throw new IllegalStateException("the session storage failed");
                }
                return super.get(key);
            }
        };

        @Override
        public ClientStorage clientSessionStore() {
            return this.failing;
        }
    }

    @Test
    public void aSignInWhoseHomeFails_isUndone_andTheLoginSaysSo() {
        var failing = new HomeFailsApp();
        try {
            new LoginKeys(failing).flip();
            var root = failing.getRootView().scope;
            var loginView = LoginViewMock.cast(failing.viewOf(root.content.get()));
            loginView.scope.userName.set("jdoe");

            loginView.scope.onEnter.run("jdoe", "jdoe");

            assertNull("the sign-in is undone", failing.getSubject());
            assertNull(failing.clientPersistentStore()
                    .secure()
                    .get(StorageKeys.AUTH_TOKEN));
            assertEquals("the login stays", loginView.scope, root.content.get());
            assertEquals("an unexpected error, not a connection one", Integer.valueOf(8),
                    loginView.scope.errorCode.get());
            assertEquals(Messages.errorUnexpectedWithCause("the session storage failed"),
                    loginView.scope.errorMessage.get());
            assertEquals("said by the login, not by a toast", Integer.valueOf(0), root.errorSeq.get());
        } finally {
            failing.release();
        }
    }
}
