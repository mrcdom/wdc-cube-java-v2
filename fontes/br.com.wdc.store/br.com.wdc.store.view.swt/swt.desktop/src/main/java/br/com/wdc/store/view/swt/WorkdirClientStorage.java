package br.com.wdc.store.view.swt;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

import br.com.wdc.framework.commons.storage.ClientStorage;

/**
 * A storage whose keys belong to one work directory: the desktop's preferences are one node per OS user, shared by
 * every work directory (and so every database) the application runs with, and each one keeps its own entries there.
 * The {@link #secure()} view has the same prefix over the secure view of the storage it wraps.
 */
final class WorkdirClientStorage implements ClientStorage {

    private final ClientStorage storage;
    private final String prefix;
    private final ClientStorage secureView;

    WorkdirClientStorage(ClientStorage storage, Path workDir) {
        this(storage, prefixOf(workDir), false);
    }

    private WorkdirClientStorage(ClientStorage storage, String prefix, boolean secure) {
        this.storage = storage;
        this.prefix = prefix;
        this.secureView = secure ? this : new WorkdirClientStorage(storage.secure(), prefix, true);
    }

    /** {@code w} and the first 12 hex digits of the SHA-256 of the work directory's absolute path, then a dot. */
    static String prefixOf(Path workDir) {
        try {
            var path = workDir.toAbsolutePath().normalize().toString();
            var digest = MessageDigest.getInstance("SHA-256").digest(path.getBytes(StandardCharsets.UTF_8));
            return "w" + HexFormat.of().formatHex(digest, 0, 6) + ".";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is missing from the runtime", e);
        }
    }

    @Override
    public ClientStorage secure() {
        return this.secureView;
    }

    @Override
    public String get(String key) {
        return this.storage.get(this.prefix + key);
    }

    @Override
    public void set(String key, String value) {
        this.storage.set(this.prefix + key, value);
    }

    @Override
    public void remove(String key) {
        this.storage.remove(this.prefix + key);
    }

    @Override
    public Map<String, String> all() {
        var result = new LinkedHashMap<String, String>();
        for (var entry : this.storage.all().entrySet()) {
            if (entry.getKey().startsWith(this.prefix)) {
                result.put(entry.getKey().substring(this.prefix.length()), entry.getValue());
            }
        }
        return result;
    }
}
