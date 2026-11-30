package br.com.wdc.store.test;

import static br.com.wdc.store.persistence.impl.scheme.Tables.EN_USER;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExternalResource;

import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.framework.domain.security.PasswordVerifiers;
import br.com.wdc.framework.domain.security.ScramVerifier;
import br.com.wdc.store.domain.user.User;
import br.com.wdc.store.domain.user.UserRepository;
import br.com.wdc.store.persistence.impl.StoreDSLContext;
import br.com.wdc.store.scripts.sgbd.DBReset;
import br.com.wdc.store.test.util.ResetDatabaseRule;
import br.com.wdc.store.test.util.TestEnvironment;

/**
 * {@code EN_USER.PASSWORD} holds verifiers only. The REST API takes the password and stores its verifier; the
 * repository takes the verifier, and refuses anything else.
 */
public class PasswordStorageTest {

    @ClassRule
    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.REST);

    @Rule
    public ExternalResource resetDb = new ResetDatabaseRule(env);

    private static User user(String password) {
        return new User()
                .withUserName("ann")
                .withName("Ann")
                .withPassword(password);
    }

    private static String stored(Long id) {
        return StoreDSLContext.BEAN.get()
                .select(EN_USER.PASSWORD)
                .from(EN_USER)
                .where(EN_USER.ID.eq(id))
                .fetchOne(EN_USER.PASSWORD);
    }

    @Test
    public void theRepository_refusesAPasswordThatIsNoVerifier() {
        var repo = UserRepository.BEAN.get();
        assertThrows(InvalidRequestException.class, () -> repo.insert(user("secret")));
        assertThrows(InvalidRequestException.class, () -> repo.update(new User()
                .withId(DBReset.JOHN_DOE_ID)
                .withPassword("secret")));
    }

    @Test
    public void theRepository_storesAVerifier() {
        var user = user(PasswordVerifiers.fromPassword("secret"));
        assertTrue(UserRepository.BEAN.get().insert(user));
        assertTrue(ScramVerifier.parse(stored(user.id())) != null);
    }

    /**
     * A user read here carries the verifier, one read through the API never does: an update against the old state,
     * without a password, keeps it in both — the column is required, and no value never clears it.
     */
    @Test
    public void anUpdateWithoutAPassword_keepsIt() {
        var repo = UserRepository.BEAN.get();
        var before = stored(DBReset.JOHN_DOE_ID);
        var old = repo.fetchById(DBReset.JOHN_DOE_ID, null);

        // the new state as a client that never sees the password builds it: everything read, the name changed
        assertTrue(repo.update(new User()
                .withId(old.id())
                .withUserName(old.userName())
                .withName("Johnny")
                .withRoles(old.roles()), old));

        assertEquals(before, stored(DBReset.JOHN_DOE_ID));
    }

    @Test
    public void theApi_storesTheVerifierOfThePassword() {
        var user = user("secret");
        assertTrue(env.userRepo().insert(user));
        assertTrue(ScramVerifier.parse(stored(user.id())) != null);
    }

    @Test
    public void theApi_refusesABlankPassword() {
        assertThrows(InvalidRequestException.class, () -> env.userRepo().insert(user("")));
        assertThrows(InvalidRequestException.class, () -> env.userRepo().insert(user("   ")));
    }

    /**
     * The upgrade at start takes what is no verifier for an MD5 digest of the old sign-in. A value that is neither
     * (here one that trims to nothing) is left as it is, with a warning: the start goes on.
     */
    @Test
    public void theStart_survivesAStoredPasswordThatIsNeitherVerifierNorDigest() {
        StoreDSLContext.BEAN.get()
                .update(EN_USER)
                .set(EN_USER.PASSWORD, "\u0000")
                .where(EN_USER.ID.eq(DBReset.JOHN_DOE_ID))
                .execute();

        env.resetDatabase();
    }
}
