package br.com.wdc.store.view.remote.shell.cn1.bridge;

/**
 * A form value that goes out ciphered with the connection key (a password): kept as typed until its message is sent,
 * and ciphered then, with the key of the connection it goes on ({@link BridgeSession}). Ciphered when typed, a value
 * that waited while the connection changed would carry the old connection's key — or there would be no key at all.
 */
public final class SecretValue {

    final String text;

    public SecretValue(String text) {
        this.text = text;
    }

    @Override
    public String toString() {
        return "SecretValue(***)";
    }
}
