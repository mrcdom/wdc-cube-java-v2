package br.com.wdc.framework.cube.remote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** A session id goes to the logs as its first characters only: the whole id opens the session. */
public class RemoteAppSecurityLogNameTest {

    @Test
    public void keepsOnlyTheStartOfASessionId() {
        var id = RemoteAppSecurity.withKey(new byte[32])
                .newSessionId();

        var name = RemoteAppSecurity.logName(id);

        assertTrue(name, name.length() <= RemoteAppSecurity.LOG_NAME_LENGTH + 1);
        assertTrue(id.startsWith(name.substring(0, RemoteAppSecurity.LOG_NAME_LENGTH)));
        assertFalse("the whole id is not there", name.contains(id));
    }

    @Test
    public void aShortOrMissingId_asItIs() {
        assertEquals("abc", RemoteAppSecurity.logName("abc"));
        assertEquals("-", RemoteAppSecurity.logName(null));
    }
}
