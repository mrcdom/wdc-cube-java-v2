package br.com.wdc.store.view.vaadin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import org.h2.jdbcx.JdbcDataSource;
import org.jooq.SQLDialect;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import br.com.wdc.framework.commons.concurrent.ScheduledExecutor;
import br.com.wdc.framework.commons.util.Defer;
import br.com.wdc.framework.domain.security.AuthenticationService;
import br.com.wdc.framework.domain.security.CryptoProvider;
import br.com.wdc.framework.domain.security.JceCryptoProvider;
import br.com.wdc.store.domain.StoreConfig;
import br.com.wdc.store.persistence.impl.StoreRepositoryBootstrap;
import br.com.wdc.store.presentation.presenter.open.login.calls.CredentialsCheck;
import br.com.wdc.store.scripts.sgbd.DBCreate;

/**
 * The sign-in as the Vaadin host wires it ({@link StoreVaadinMain}): through the authentication service, with its
 * remember-me token and its sign-out.
 */
public class SignInThroughServiceTest {

    private static Defer cleanUp;
    private static ScheduledExecutorService executor;

    @BeforeClass
    public static void setUp() throws Exception {
        cleanUp = new Defer();
        CryptoProvider.BEAN.set(new JceCryptoProvider());
        cleanUp.push(() -> CryptoProvider.BEAN.set(null));

        var dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:vaadin-sign-in;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("sa");
        StoreRepositoryBootstrap.initialize(dataSource, false, SQLDialect.H2, cleanUp);
        try (var connection = dataSource.getConnection()) {
            new DBCreate()
                    .withConnection(connection)
                    .run();
        }

        executor = Executors.newSingleThreadScheduledExecutor();
        ScheduledExecutor.BEAN.set(new ScheduledExecutorVaadinAdapter(executor));
        cleanUp.push(() -> {
            executor.shutdownNow();
            ScheduledExecutor.BEAN.set(null);
        });
        var secret = StoreConfig.requireJwtSecret("vaadin-test-jwt-secret-of-the-sign-in-test");
        StoreRepositoryBootstrap.initializeSecurity(secret, cleanUp);
    }

    @AfterClass
    public static void tearDown() {
        cleanUp.close();
    }

    @Test
    public void signInRememberMeAndSignOut() {
        var authService = AuthenticationService.BEAN.get();
        assertNotNull(authService);

        var result = new CredentialsCheck()
                .withUserName("admin")
                .withPassword("admin")
                .run();
        assertNotNull(result);
        assertNotNull(result.subject());
        // only the service path hands a remember-me token
        assertNotNull(result.persistentToken());

        var again = authService.loginWithPersistentToken(result.persistentToken());
        assertNotNull(again);
        assertEquals(result.subject().getId(), again.userId());

        authService.logout(again.refreshToken());
    }

    @Test
    public void aWrongPasswordIsRefused() {
        var result = new CredentialsCheck()
                .withUserName("admin")
                .withPassword("wrong")
                .run();
        assertNull(result);
    }
}
