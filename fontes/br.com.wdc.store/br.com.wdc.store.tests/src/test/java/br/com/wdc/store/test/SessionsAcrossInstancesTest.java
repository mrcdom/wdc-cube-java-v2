package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.ExternalResource;

import br.com.wdc.framework.domain.security.AuthenticationService.AuthResult;
import br.com.wdc.framework.domain.security.JceCryptoProvider;
import br.com.wdc.framework.domain.security.Scram;
import br.com.wdc.store.domain.user.User;
import br.com.wdc.store.domain.user.UserCriteria;
import br.com.wdc.store.domain.user.UserRepository;
import br.com.wdc.store.persistence.impl.StoreDSLContext;
import br.com.wdc.store.persistence.impl.scheme.Tables;
import br.com.wdc.store.persistence.impl.security.AuthenticationServiceImpl;
import br.com.wdc.store.persistence.impl.security.LoginThrottle;
import br.com.wdc.store.persistence.impl.security.SessionEvents;
import br.com.wdc.store.scripts.sgbd.DBReset;
import br.com.wdc.store.test.util.ResetDatabaseRule;
import br.com.wdc.store.test.util.TestEnvironment;

/**
 * Two backend instances on one database: a session made on one is known to the other (read once from the database),
 * a challenge from one is answered on the other, and a session changed on one — renewed, signed out — stops being
 * answered from the other's memory once it is told, or once it may have missed being told.
 */
public class SessionsAcrossInstancesTest {

    @ClassRule
    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.LOCAL);

    @Rule
    public ExternalResource resetDb = new ResetDatabaseRule(env);

    private static final String SECRET = "sessions-across-instances-secret";

    /** The instances' notices, delivered at once to every other instance. */
    private static final class Bus {

        private final List<Member> members = new CopyOnWriteArrayList<>();

        SessionEvents join() {
            var member = new Member();
            members.add(member);
            return member;
        }

        void missedNotices() {
            members.forEach(m -> m.onMissed.run());
        }

        private final class Member implements SessionEvents {

            Consumer<String> onChanged = id -> {
            };
            Runnable onMissed = () -> {
            };

            @Override
            public void sessionChanged(String sessionId) {
                for (var other : members) {
                    if (other != this) {
                        other.onChanged.accept(sessionId);
                    }
                }
            }

            @Override
            public void listen(Consumer<String> onChanged, Runnable onMissed) {
                this.onChanged = onChanged;
                this.onMissed = onMissed;
            }
        }
    }

    private final Bus bus = new Bus();
    private final AuthenticationServiceImpl a = instance(bus.join());
    private final AuthenticationServiceImpl b = instance(bus.join());
    private final Scram scram = new Scram(new JceCryptoProvider());

    private static AuthenticationServiceImpl instance(SessionEvents events) {
        return new AuthenticationServiceImpl(UserRepository.BEAN.get(), SECRET, events, new LoginThrottle());
    }

    /** The challenge from {@code asked}, the answer to {@code answered}. */
    private AuthResult signIn(AuthenticationServiceImpl asked, AuthenticationServiceImpl answered) {
        var challenge = asked.challenge("jdoe");
        var response = scram.respond("jdoe", "jdoe", challenge);
        return answered.login("jdoe", response.proof(), challenge.nonce());
    }

    @Test
    public void aChallengeFromOne_isAnsweredOnTheOther_once() {
        var challenge = a.challenge("jdoe");
        var response = scram.respond("jdoe", "jdoe", challenge);

        assertNotNull(b.login("jdoe", response.proof(), challenge.nonce()));
        assertNull("the nonce is used up, on every instance", a.login("jdoe", response.proof(), challenge.nonce()));
    }

    @Test
    public void aSessionMadeOnOne_isKnownToTheOther() {
        var signedIn = signIn(a, a);

        var onA = a.resolveToken(signedIn.accessToken());
        var onB = b.resolveToken(signedIn.accessToken());
        assertNotNull(onB);
        assertEquals(onA.userId(), onB.userId());
        assertEquals(onA.roles(), onB.roles());
        assertEquals("the same key, read back from the database", onA.publicKeyBase64(), onB.publicKeyBase64());
        assertEquals(onA.privateKey(), onB.privateKey());
        assertSame("held once read", onB, b.resolveToken(signedIn.accessToken()));
    }

    @Test
    public void aSessionSignedOutOnOne_isRefusedByTheOther() {
        var signedIn = signIn(a, a);
        assertNotNull(b.resolveToken(signedIn.accessToken()));

        a.logout(signedIn.refreshToken());

        assertNull(a.resolveToken(signedIn.accessToken()));
        assertNull("told, b drops its copy", b.resolveToken(signedIn.accessToken()));
    }

    @Test
    public void aSessionRenewedOnOne_isTheRenewedOneOnTheOther_andTheOldRefreshTokenIsSpent() {
        var signedIn = signIn(a, a);
        var before = b.resolveToken(signedIn.accessToken());

        var renewed = a.refresh(signedIn.refreshToken());
        assertNotNull(renewed);
        assertNotEquals(signedIn.publicKey(), renewed.publicKey());

        var after = b.resolveToken(renewed.accessToken());
        assertNotEquals(before.publicKeyBase64(), after.publicKeyBase64());
        assertEquals(renewed.publicKey(), after.publicKeyBase64());
        assertNull("spent: renewed once, on whichever instance", b.refresh(signedIn.refreshToken()));
        assertNotNull("the new one renews on the other instance", b.refresh(renewed.refreshToken()));
    }

    @Test
    public void afterMissedNotices_noCopyIsTrusted() {
        var untold = new Bus();
        var c = instance(untold.join());
        var d = instance(untold.join());
        var signedIn = signIn(c, c);
        assertNotNull(d.resolveToken(signedIn.accessToken()));

        // signed out on an instance that tells no one: d still answers from its copy
        instance(SessionEvents.NONE).logout(signedIn.refreshToken());
        assertNotNull(d.resolveToken(signedIn.accessToken()));

        untold.missedNotices();
        assertNull("read again from the database, where it ended", d.resolveToken(signedIn.accessToken()));
    }

    /**
     * A refresh token replayed on another instance that holds the session and was told nothing: the database's
     * conditional renewal is what spends the token, not the instances' copies.
     */
    @Test
    public void aRefreshTokenReplayed_onAnInstanceThatWasNotTold_isSpentAlready() {
        var c = instance(SessionEvents.NONE);
        var d = instance(SessionEvents.NONE);
        var signedIn = signIn(c, c);
        assertNotNull(d.resolveToken(signedIn.accessToken()));

        assertNotNull(c.refresh(signedIn.refreshToken()));
        assertNull("renewed once, whatever d holds", d.refresh(signedIn.refreshToken()));
    }

    /** An instance that never saw the session (restarted, or routed elsewhere) renews it from the database. */
    @Test
    public void aSession_isRenewedByAnInstanceThatNeverHeldIt() {
        var signedIn = signIn(a, a);
        var fresh = instance(SessionEvents.NONE);
        assertNotNull(fresh.refresh(signedIn.refreshToken()));
    }

    /** Each session's private key is sealed under an IV of its own: AES-GCM with an IV twice gives the key away. */
    @Test
    public void everySealedPrivateKey_hasAnIVOfItsOwn() {
        signIn(a, a);
        var renewed = a.refresh(signIn(a, a).refreshToken());
        assertNotNull(renewed);
        var ivs = new HashSet<String>();
        for (var sealed : StoreDSLContext.BEAN.get()
                .select(Tables.EN_USER_SESSION.PRIVATE_KEY)
                .from(Tables.EN_USER_SESSION)
                .fetch(Tables.EN_USER_SESSION.PRIVATE_KEY)) {
            assertTrue(sealed, sealed.startsWith("v1:"));
            var iv = Arrays.copyOf(Base64.getDecoder()
                    .decode(sealed.substring(3)), 12);
            assertFalse("not an all-zero IV", Arrays.equals(iv, new byte[12]));
            assertTrue("an IV used once", ivs.add(Base64.getEncoder()
                    .encodeToString(iv)));
        }
        assertTrue("several sessions sealed: " + ivs.size(), ivs.size() >= 2);
    }

    /** A logout with a refresh token already spent — renewed elsewhere — does not end the session that goes on. */
    @Test
    public void aLogoutWithASpentRefreshToken_leavesTheSessionLive() {
        var c = instance(SessionEvents.NONE);
        var d = instance(SessionEvents.NONE);
        var signedIn = signIn(c, c);
        assertNotNull(d.resolveToken(signedIn.accessToken())); // d holds the copy with the first refresh token

        var renewed = c.refresh(signedIn.refreshToken());
        d.logout(signedIn.refreshToken());

        assertNotNull("the renewed session goes on", c.resolveToken(renewed.accessToken()));
        assertNotNull(instance(SessionEvents.NONE).refresh(renewed.refreshToken()));
    }

    /** A renewal carries the roles the user has now, not the ones signed in with. */
    @Test
    public void aRenewal_carriesTheUsersRolesAsTheyAreNow() {
        var signedIn = signIn(a, a);
        UserRepository.BEAN.get()
                .update(new User()
                        .withId(DBReset.JOHN_DOE_ID)
                        .withRoles("MANAGER"));

        var renewed = a.refresh(signedIn.refreshToken());
        assertEquals(Set.of("MANAGER"), a.resolveToken(renewed.accessToken())
                .roles());
    }

    /** A user who no longer exists renews nothing, and the session ends. */
    @Test
    public void aDeletedUser_renewsNothing() {
        var signedIn = signIn(a, a);
        UserRepository.BEAN.get()
                .delete(new UserCriteria()
                        .withUserId(DBReset.JOHN_DOE_ID));

        assertNull(a.refresh(signedIn.refreshToken()));
        assertNull(b.resolveToken(signedIn.accessToken()));
    }

    /** Ending a user's sessions ends them on every instance. */
    @Test
    public void endingAUsersSessions_endsThemEverywhere() {
        var one = signIn(a, a);
        var two = signIn(b, b);
        assertNotNull(a.resolveToken(two.accessToken()));

        a.endSessionsOf(DBReset.JOHN_DOE_ID);

        assertNull(a.resolveToken(one.accessToken()));
        assertNull("told, b drops its copies", b.resolveToken(two.accessToken()));
        assertNull(b.resolveToken(one.accessToken()));
    }

    /**
     * Inside the transaction that ends a user's sessions, their rows are deleted only at the commit: a request on
     * another instance that reads one meanwhile holds it again. Once committed, it is let go of everywhere.
     */
    @Test
    public void sessionsEndedInsideATransaction_areNotKeptByAReadBeforeTheCommit() throws Exception {
        var one = signIn(a, a);

        br.com.wdc.store.domain.StoreTransactions.BEAN.get()
                .required(tx -> {
                    a.endSessionsOf(DBReset.JOHN_DOE_ID);
                    // another request, on its own connection, before the commit: the row is still there for it
                    assertNotNull(onAnotherThread(() -> b.resolveToken(one.accessToken())));
                });

        assertNull("let go of at the commit", b.resolveToken(one.accessToken()));
        assertNull(a.resolveToken(one.accessToken()));
    }

    /**
     * A sign-in while the change that ends the user's sessions is not committed reads the user as it was: its session
     * ends at the commit too.
     */
    @Test
    public void aSignInBeforeTheCommit_endsWithTheOthers() throws Exception {
        var during = new java.util.concurrent.atomic.AtomicReference<AuthResult>();

        br.com.wdc.store.domain.StoreTransactions.BEAN.get()
                .required(tx -> {
                    a.endSessionsOf(DBReset.JOHN_DOE_ID);
                    during.set(onAnotherThread(() -> signIn(b, b)));
                });

        assertNotNull(during.get());
        assertNull(b.resolveToken(during.get()
                .accessToken()));
        assertNull(a.resolveToken(during.get()
                .accessToken()));
    }

    /** Runs on another thread — another request, on its own connection — and returns what it returned. */
    private static <T> T onAnotherThread(java.util.concurrent.Callable<T> task) {
        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            return executor.submit(task)
                    .get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
