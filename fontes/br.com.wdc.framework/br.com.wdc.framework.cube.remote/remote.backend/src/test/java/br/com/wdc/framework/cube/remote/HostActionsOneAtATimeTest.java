package br.com.wdc.framework.cube.remote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import br.com.wdc.framework.cube.CubeApplication;
import br.com.wdc.framework.cube.CubeIntent;
import br.com.wdc.framework.cube.remote.UnexpectedErrorAlertTest.FakeApp;

/**
 * What the host runs on its own (a notice from another instance) is an action of the application: it waits for the one
 * in progress, as a request's events do, instead of running beside it.
 */
public class HostActionsOneAtATimeTest {

    private static RemoteApplicationSupport supportOf(FakeApp app) {
        return new RemoteApplicationSupport("s", new RemoteApplicationSupport.Host() {
            @Override
            public CubeApplication getCubeApp() {
                return app;
            }

            @Override
            public RemoteApplicationRegistry<?> getRegistry() {
                return null;
            }

            @Override
            public RemoteAppSecurity getAppSecurity() {
                return null;
            }

            @Override
            public void performGo(CubeIntent intent) {
                // NOOP
            }

            @Override
            public boolean isAuthenticated() {
                return false;
            }
        }, null);
    }

    @Test
    public void aHostAction_waitsForTheActionInProgress() throws Exception {
        var app = new FakeApp();
        var support = supportOf(app);
        var log = new CopyOnWriteArrayList<String>();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);

        var action = Thread.ofVirtual()
                .start(() -> app.runExclusively(() -> {
                    log.add("action starts");
                    started.countDown();
                    try {
                        release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread()
                                .interrupt();
                    }
                    log.add("action ends");
                }));
        assertTrue(started.await(5, TimeUnit.SECONDS));

        var notice = Thread.ofVirtual()
                .start(() -> support.runAsAction(() -> log.add("notice")));
        Thread.sleep(200);
        release.countDown();
        action.join(5_000);
        notice.join(5_000);

        assertEquals(List.of("action starts", "action ends", "notice"), log);
    }
}
