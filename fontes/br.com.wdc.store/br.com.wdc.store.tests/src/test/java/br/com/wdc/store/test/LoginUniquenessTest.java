package br.com.wdc.store.test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Base64;

import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExternalResource;

import br.com.wdc.framework.domain.exception.ConstraintViolationException;
import br.com.wdc.framework.domain.security.AuthenticationService;
import br.com.wdc.framework.domain.security.PasswordVerifiers;
import br.com.wdc.store.domain.user.User;
import br.com.wdc.store.domain.user.UserRepository;
import br.com.wdc.store.scripts.sgbd.DBCreate;
import br.com.wdc.store.test.util.ResetDatabaseRule;
import br.com.wdc.store.test.util.RestSession;
import br.com.wdc.store.test.util.TestEnvironment;

/**
 * A login is unique whatever its case and surrounding spaces: a second "Admin" is refused, a sign-in finds the user
 * however the login is written, and the made-up salt of a user that does not exist is the same for each spelling, as
 * the real one is. A database from before gets the logins made unique — or, when two are the same login, nothing
 * changes and the start stops.
 */
public class LoginUniquenessTest {

    @ClassRule
    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.REST).withSecurity();

    @Rule
    public ExternalResource resetDb = new ResetDatabaseRule(env);

    @Test
    public void aSecondUserWithTheSameLogin_whateverTheCase_isRefused() {
        assertThrows(ConstraintViolationException.class, () -> UserRepository.BEAN.get()
                .insert(new User()
                        .withUserName(" JDoe ")
                        .withPassword(PasswordVerifiers.fromPassword("other"))
                        .withName("Another John")));
    }

    @Test
    public void aSignIn_findsTheUser_howeverTheLoginIsWritten() {
        assertNotNull(RestSession.signIn(env, "JDoe", "jdoe")
                .auth()
                .accessToken());
        assertNotNull(RestSession.signIn(env, " jdoe ", "jdoe")
                .auth()
                .accessToken());
    }

    @Test
    public void theSpellingsOfALogin_getTheSameSalt_whetherTheUserExistsOrNot() {
        var auth = AuthenticationService.BEAN.get();
        assertArrayEquals(salt(auth, "jdoe"), salt(auth, "JDOE"));
        assertArrayEquals(salt(auth, "nobody"), salt(auth, "NoBody "));
    }

    private static byte[] salt(AuthenticationService auth, String userName) {
        return Base64.getDecoder()
                .decode(auth.challenge(userName)
                        .salt());
    }

    // :: a database from before

    @Test
    public void aDatabaseFromBefore_getsItsLoginsMadeUnique_andItsSessionLoginWidened() throws SQLException {
        try (var connection = oldDatabase("login-upgrade", "jdoe", "Jroe")) {
            new DBCreate()
                    .withConnection(connection)
                    .withSkipReset()
                    .run();

            try (var st = connection.createStatement();
                    var rs = st.executeQuery("SELECT USERNAME_KEY FROM EN_USER ORDER BY ID")) {
                assertTrue(rs.next());
                assertEquals("jdoe", rs.getString(1));
                assertTrue(rs.next());
                assertEquals("jroe", rs.getString(1));
            }
            assertEquals(255, columnSize(connection, "EN_USER_SESSION", "USERNAME"));
        }
    }

    @Test
    public void aDatabaseWithTheSameLoginTwice_isLeftAsItIs_andTheStartStops() throws SQLException {
        try (var connection = oldDatabase("login-clash", "jdoe", "JDoe")) {
            var refused = assertThrows(IllegalStateException.class, () -> new DBCreate()
                    .withConnection(connection)
                    .withSkipReset()
                    .run());
            assertTrue(refused.getMessage(), refused.getMessage()
                    .contains("JDoe"));
            assertEquals("no column added", -1, columnSize(connection, "EN_USER", "USERNAME_KEY"));
        }
    }

    /** A database as it was before: no login key, and a session login of 100 characters. */
    private static Connection oldDatabase(String name, String firstLogin, String secondLogin) throws SQLException {
        var connection = DriverManager.getConnection("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1", "sa", "sa");
        try (var stmt = connection.createStatement()) {
            stmt.execute("""
                    CREATE TABLE EN_USER (
                        ID BIGINT NOT NULL,
                        USERNAME VARCHAR(255) NOT NULL,
                        PASSWORD VARCHAR(255) NOT NULL,
                        NAME VARCHAR(255) NOT NULL,
                        ROLES VARCHAR(255),
                        CONSTRAINT PK_USER PRIMARY KEY (ID)
                    )""");
            stmt.execute("CREATE SEQUENCE SQ_USER START WITH 3 INCREMENT BY 1");
            stmt.execute("""
                    CREATE TABLE EN_USER_SESSION (
                        SESSION_ID VARCHAR(36) NOT NULL,
                        USERID BIGINT NOT NULL,
                        USERNAME VARCHAR(100) NOT NULL,
                        ROLES VARCHAR(255),
                        REFRESH_TOKEN VARCHAR(36) NOT NULL,
                        EXPIRES_AT TIMESTAMP NOT NULL,
                        PUBLIC_KEY VARCHAR(1000) NOT NULL,
                        PRIVATE_KEY VARCHAR(4000) NOT NULL,
                        CONSTRAINT PK_USER_SESSION PRIMARY KEY (SESSION_ID)
                    )""");
            var verifier = PasswordVerifiers.fromPassword("secret");
            stmt.execute("INSERT INTO EN_USER VALUES (1, '" + firstLogin + "', '" + verifier + "', 'One', 'CUSTOMER')");
            stmt.execute("INSERT INTO EN_USER VALUES (2, '" + secondLogin + "', '" + verifier + "', 'Two', 'CUSTOMER')");
        }
        return connection;
    }

    /** The column's size; {@code -1} when the table has no such column. */
    private static int columnSize(Connection connection, String table, String column) throws SQLException {
        try (var rs = connection.getMetaData()
                .getColumns(null, null, table, column)) {
            return rs.next() ? rs.getInt("COLUMN_SIZE") : -1;
        }
    }
}
