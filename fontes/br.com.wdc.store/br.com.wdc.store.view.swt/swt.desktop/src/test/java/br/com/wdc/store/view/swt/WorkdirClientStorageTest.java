package br.com.wdc.store.view.swt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.nio.file.Path;
import java.util.Map;

import org.junit.Test;

import br.com.wdc.framework.commons.storage.InMemoryClientStorage;

public class WorkdirClientStorageTest {

    @Test
    public void eachWorkDirectoryKeepsItsOwnEntries() {
        var shared = new InMemoryClientStorage();
        var first = new WorkdirClientStorage(shared, Path.of("/srv/store-a"));
        var second = new WorkdirClientStorage(shared, Path.of("/srv/store-b"));

        first.set("session.intent", "home");
        first.secure().set("auth.token", "secret");

        assertEquals("home", first.get("session.intent"));
        assertEquals("secret", first.secure().get("auth.token"));
        assertNull(second.get("session.intent"));
        assertNull(second.secure().get("auth.token"));
        assertNull(shared.get("session.intent"));

        first.remove("session.intent");
        assertNull(first.get("session.intent"));
    }

    @Test
    public void theSecureViewIsItsOwnSecureView() {
        var storage = new WorkdirClientStorage(new InMemoryClientStorage(), Path.of("/srv/store-a"));
        assertSame(storage.secure(), storage.secure().secure());
    }

    @Test
    public void thePrefixDependsOnTheNormalizedPath() {
        assertEquals(WorkdirClientStorage.prefixOf(Path.of("/srv/store-a")),
                WorkdirClientStorage.prefixOf(Path.of("/srv/./store-a")));
        assertNotEquals(WorkdirClientStorage.prefixOf(Path.of("/srv/store-a")),
                WorkdirClientStorage.prefixOf(Path.of("/srv/store-b")));
        assertEquals(14, WorkdirClientStorage.prefixOf(Path.of("/srv/store-a")).length());
    }

    @Test
    public void allListsOnlyTheEntriesOfItsWorkDirectory() {
        var shared = new InMemoryClientStorage() {
            @Override
            public Map<String, String> all() {
                return Map.of(WorkdirClientStorage.prefixOf(Path.of("/a")) + "~cart", "1", "~other", "2");
            }
        };
        assertEquals(Map.of("~cart", "1"), new WorkdirClientStorage(shared, Path.of("/a")).all());
    }
}
