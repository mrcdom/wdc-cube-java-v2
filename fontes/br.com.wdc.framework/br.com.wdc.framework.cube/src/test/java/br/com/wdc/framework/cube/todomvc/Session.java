package br.com.wdc.framework.cube.todomvc;

/** The user's session: it lasts {@link #TTL} from the sign-in (R8). */
final class Session {

    static final long TTL = 30 * 60_000L;

    private volatile String user;
    private volatile long expiresAt;

    void signIn(String user, long now) {
        this.user = user;
        this.expiresAt = now + TTL;
    }

    /** Ends it from now on: what a server's expiry looks like to the client. */
    void expire(long now) {
        this.expiresAt = now;
    }

    boolean isValid(long now) {
        return user != null && now < expiresAt;
    }
}
