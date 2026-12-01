package br.com.wdc.store.view.vaadin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import br.com.wdc.store.view.vaadin.util.IntentSigner;

public class AppCacheTest {

    private static final Duration GRACE = Duration.ofSeconds(30);

    /** An application that signs with its own key, as {@link StoreVaadinApplication} does. */
    private static final class FakeApp implements AppCache.Cached {
        final IntentSigner signer = new IntentSigner();
        int releases;

        @Override
        public boolean verify(String signedLocation) {
            return this.signer.verify(signedLocation);
        }

        @Override
        public void release() {
            this.releases++;
        }
    }

    private static final class FakeClock implements InstantSource {
        Instant now = Instant.parse("2026-12-01T10:00:00Z");

        @Override
        public Instant instant() {
            return this.now;
        }

        void advance(Duration d) {
            this.now = this.now.plus(d);
        }
    }

    private final FakeClock clock = new FakeClock();
    private final List<Runnable> sweeps = new ArrayList<>();
    private final AppCache<FakeApp> cache = new AppCache<>(GRACE, this.clock, this.sweeps::add);

    private String keep(FakeApp app, String location) {
        var signed = app.signer.sign(location);
        this.cache.put(IntentSigner.extractSignature(signed), app);
        return signed;
    }

    @Test
    public void aPageHoldingTheApplicationKeepsItFromAnotherPage() {
        var app = new FakeApp();
        var signed = this.keep(app, "root/home");

        // a duplicated tab, or the link opened elsewhere, while the original page is open
        assertNull(this.cache.restore(signed));
    }

    @Test
    public void aReloadTakesBackTheApplicationOnceItsPageWentAway() {
        var app = new FakeApp();
        var signed = this.keep(app, "root/home");

        assertTrue(this.cache.detached(app));
        assertSame(app, this.cache.restore(signed));
        // and the reloaded page holds it now
        assertNull(this.cache.restore(signed));
    }

    @Test
    public void reloadsWorkAgainAndAgain() {
        var app = new FakeApp();
        var signed = this.keep(app, "root/cart");

        for (var i = 0; i < 3; i++) {
            this.cache.detached(app);
            assertSame("reload " + i, app, this.cache.restore(signed));
        }
    }

    @Test
    public void aLocationThatDoesNotVerifyRestoresNothing() {
        var app = new FakeApp();
        var signed = this.keep(app, "root/home");
        this.cache.detached(app);

        var signature = IntentSigner.extractSignature(signed);
        assertNull("another location under the same signature",
                this.cache.restore("root/receipt?pu=1&sign=" + signature));
        assertNull("no signature", this.cache.restore("root/home"));
        assertSame(app, this.cache.restore(signed));
    }

    @Test
    public void theApplicationIsKeptUnderTheLocationItsAddressShowsNow() {
        var app = new FakeApp();
        var first = this.keep(app, "root/home");
        var second = this.keep(app, "root/cart");
        this.cache.detached(app);

        assertNull("the address it left", this.cache.restore(first));
        assertSame(app, this.cache.restore(second));
    }

    @Test
    public void anApplicationNoPageTookBackIsReleasedAfterTheGrace() {
        var app = new FakeApp();
        var signed = this.keep(app, "root/home");
        this.cache.detached(app);
        assertEquals(1, this.sweeps.size());

        this.clock.advance(GRACE.minusSeconds(1));
        this.sweeps.get(0).run();
        assertEquals("still within the grace", 0, app.releases);

        this.clock.advance(Duration.ofSeconds(1));
        this.sweeps.get(0).run();
        assertEquals(1, app.releases);
        assertFalse(this.cache.contains(app));
        assertNull(this.cache.restore(signed));
    }

    @Test
    public void anApplicationTakenBackIsNotReleasedByTheSweep() {
        var app = new FakeApp();
        var signed = this.keep(app, "root/home");
        this.cache.detached(app);
        this.cache.restore(signed);

        this.clock.advance(GRACE.multipliedBy(2));
        this.sweeps.get(0).run();
        assertEquals(0, app.releases);
        assertTrue(this.cache.contains(app));
    }

    @Test
    public void aNavigationAfterThePageWentAwayDoesNotHoldTheApplication() {
        var app = new FakeApp();
        this.keep(app, "root/home");
        this.cache.detached(app);
        var signed = this.keep(app, "root/login");

        assertSame(app, this.cache.restore(signed));
    }

    @Test
    public void aPageThatDoesNotHoldACachedApplicationReleasesItItself() {
        var app = new FakeApp();
        assertFalse(this.cache.detached(app));
    }

    @Test
    public void theEndOfTheSessionReleasesEveryApplication() {
        var a = new FakeApp();
        var b = new FakeApp();
        var signedA = this.keep(a, "root/home");
        this.keep(b, "root/cart");
        this.cache.detached(a);

        this.cache.releaseAll();
        assertEquals(1, a.releases);
        assertEquals(1, b.releases);
        assertNull(this.cache.restore(signedA));
    }

    @Test
    public void eachSessionHasItsOwnApplications() {
        var other = new AppCache<FakeApp>(GRACE, this.clock, r -> {
        });
        var app = new FakeApp();
        var signed = this.keep(app, "root/home");
        this.cache.detached(app);

        assertNull("another browser session with the same link", other.restore(signed));
        assertSame(app, this.cache.restore(signed));
    }
}
