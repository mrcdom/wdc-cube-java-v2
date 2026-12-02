package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.After;
import org.junit.Before;
import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExternalResource;

import br.com.wdc.framework.domain.security.AuthenticationService;
import br.com.wdc.framework.domain.security.JceCryptoProvider;
import br.com.wdc.framework.domain.security.PasswordVerifiers;
import br.com.wdc.framework.domain.security.Scram;
import br.com.wdc.store.domain.StoreTransactions;
import br.com.wdc.store.domain.user.User;
import br.com.wdc.store.domain.user.UserRepository;
import br.com.wdc.store.i18n.Messages;
import br.com.wdc.store.persistence.impl.StoreDSLContext;
import br.com.wdc.store.persistence.impl.scheme.Tables;
import br.com.wdc.store.persistence.impl.security.AuthenticationServiceImpl;
import br.com.wdc.store.presentation.presenter.open.login.LoginKeys;
import br.com.wdc.store.scripts.sgbd.DBReset;
import br.com.wdc.store.test.mock.StoreApplicationMock;
import br.com.wdc.store.test.mock.viewimpl.LoginViewMock;
import br.com.wdc.store.test.util.ResetDatabaseRule;
import br.com.wdc.store.test.util.TestEnvironment;

/**
 * A view whose presenters run in the server follows its user: signed out when the user is no longer what they signed
 * in as — told when the user's sessions end, after the change commits —, kept when they still are. Its sign-in keeps
 * no session of the API, and a persistent token made before the change no longer signs in.
 */
public class RemoteViewFollowsTheUserTest {

    @ClassRule
    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.LOCAL).withSecurity();

    @Rule
    public ExternalResource resetDb = new ResetDatabaseRule(env);

    private StoreApplicationMock app;

    @Before
    public void newApplication() {
        app = new StoreApplicationMock();
    }

    @After
    public void releaseIt() {
        app.release();
    }

    private void signIn(String user) {
        new LoginKeys(app).flip();
        var loginView = LoginViewMock.cast(app.viewOf(app.getRootView().scope.content.get()));
        loginView.scope.userName.set(user);
        loginView.scope.onEnter.run(user, user);
        assertNotNull("signed in", app.getSubject());
    }

    private static AuthenticationServiceImpl auth() {
        return (AuthenticationServiceImpl) AuthenticationService.BEAN.get();
    }

    private static void changePassword(long userId, String password) {
        UserRepository.BEAN.get()
                .update(new User()
                        .withId(userId)
                        .withPassword(PasswordVerifiers.fromPassword(password)), null, new User()
                                .withPassword("p"));
    }

    private static int apiSessionsOf(long userId) {
        return StoreDSLContext.BEAN.get()
                .fetchCount(Tables.EN_USER_SESSION, Tables.EN_USER_SESSION.USERID.eq(userId));
    }

    @Test
    public void aSignInInTheServer_keepsNoSessionOfTheApi() {
        signIn("jdoe");

        assertEquals(0, apiSessionsOf(DBReset.JOHN_DOE_ID));
    }

    @Test
    public void aViewWhoseUserChanged_isSignedOut_andTold() {
        signIn("jdoe");
        changePassword(DBReset.JOHN_DOE_ID, "a-new-one");

        app.getRootPresenter()
                .signOutIfChanged();

        assertNull(app.getSubject());
        assertEquals(Messages.errorSigninSessionEnded(), app.getRootPresenter().scope.errorMessage.get());
        assertTrue("at the login", app.viewOf(app.getRootView().scope.content.get()) instanceof LoginViewMock);
    }

    @Test
    public void aViewWhoseUserIsUnchanged_staysSignedIn() {
        signIn("jdoe");
        auth().endSessionsOf(DBReset.JOHN_DOE_ID); // ended, but the user did not change: a late notice

        app.getRootPresenter()
                .signOutIfChanged();

        assertNotNull(app.getSubject());
    }

    @Test
    public void theNotice_comesAfterTheCommit_andNotForAChangeRolledBack() throws Exception {
        var told = new CopyOnWriteArrayList<Long>();
        try (var listening = auth().onUserSessionsEnded(told::add)) {
            StoreTransactions.BEAN.get()
                    .required(tx -> {
                        auth().endSessionsOf(DBReset.JOHN_DOE_ID);
                        assertEquals("not before the commit", List.of(), told);
                    });
            assertEquals(List.of(DBReset.JOHN_DOE_ID), told);

            told.clear();
            StoreTransactions.BEAN.get()
                    .required(tx -> {
                        auth().endSessionsOf(DBReset.JANE_ROE_ID);
                        tx.setRollbackOnly();
                    });
            assertEquals("a change rolled back signs no one out", List.of(), told);
        }
    }

    @Test
    public void aPersistentTokenMadeBeforeTheUserChanged_noLongerSignsIn() {
        var scram = new Scram(new JceCryptoProvider());
        var challenge = auth().challenge("jdoe");
        var result = auth().login("jdoe", scram.respond("jdoe", "jdoe", challenge)
                .proof(), challenge.nonce());
        var token = auth().createPersistentToken(result.userId(), "jdoe");
        assertNotNull("valid while the user is the same", auth().loginWithPersistentToken(token));

        changePassword(DBReset.JOHN_DOE_ID, "a-new-one");

        assertNull(auth().loginWithPersistentToken(token));
    }
}
