package br.com.wdc.framework.cube.remote.bridge.teavm;

/**
 * A form value that goes out ciphered with the connection key (a password): kept as typed until its request is sent,
 * and ciphered then, with the key of the connection it goes on ({@link FlushRequestContext}). Ciphered when typed, a
 * value queued while the connection changed would carry the old connection's key, which the next handshake replaces.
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
