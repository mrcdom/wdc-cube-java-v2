package br.com.wdc.framework.persistence.transaction;

import br.com.wdc.framework.domain.config.AppConfig;

/**
 * Operational parameters of the {@link RemoteTransactionCoordinatorImpl} — externalizable via configuration. Immutable.
 * Missing values fall back to the defaults defined in {@link RemoteTransactionCoordinatorImpl} ({@code DEFAULT_*}).
 */
public record RemoteTransactionOptions(
        long idleTimeoutMs,
        long maxLifetimeMs,
        long outcomeRetentionMs,
        int maxOpen,
        int maxOpenPerOwner,
        long reapIntervalMs,
        int maxOpenPerPrincipal,
        int maxQueuedPerPrincipal,
        long queueWaitMs,
        int maxNestedPerTransaction,
        int maxRetainedOutcomes) {

    /** All parameters at the coordinator's defaults. */
    public static RemoteTransactionOptions defaults() {
        return new RemoteTransactionOptions(
                RemoteTransactionCoordinatorImpl.DEFAULT_IDLE_TIMEOUT_MS,
                RemoteTransactionCoordinatorImpl.DEFAULT_MAX_LIFETIME_MS,
                RemoteTransactionCoordinatorImpl.DEFAULT_OUTCOME_RETENTION_MS,
                RemoteTransactionCoordinatorImpl.DEFAULT_MAX_OPEN,
                RemoteTransactionCoordinatorImpl.DEFAULT_MAX_OPEN_PER_OWNER,
                RemoteTransactionCoordinatorImpl.DEFAULT_REAP_INTERVAL_MS,
                RemoteTransactionCoordinatorImpl.DEFAULT_MAX_OPEN_PER_PRINCIPAL,
                RemoteTransactionCoordinatorImpl.DEFAULT_MAX_QUEUED_PER_PRINCIPAL,
                RemoteTransactionCoordinatorImpl.DEFAULT_QUEUE_WAIT_MS,
                RemoteTransactionCoordinatorImpl.DEFAULT_MAX_NESTED_PER_TRANSACTION,
                RemoteTransactionCoordinatorImpl.DEFAULT_MAX_RETAINED_OUTCOMES);
    }

    /** Connections of the pool the remote transactions leave to everything else, when {@code maxOpen} is not set. */
    public static final int DEFAULT_RESERVED_CONNECTIONS = 10;

    /**
     * Reads from {@code application.toml} under {@code <prefix>database.remoteTransaction.*}; durations in <b>seconds</b>
     * (project convention, like {@code database.pool.connectionTimeoutSeconds}). Missing key → the impl's default,
     * except {@code maxOpen}: without it, the pool's size ({@code database.pool.maxSize}) less
     * {@code reservedConnections} — the remote transactions never take the connections the rest of the system needs.
     */
    public static RemoteTransactionOptions fromConfig(AppConfig config, String prefix) {
        var d = defaults();
        var base = prefix + "database.remoteTransaction.";
        var poolSize = config.getInt(prefix + "database.pool.maxSize", 20);
        var reserved = config.getInt(base + "reservedConnections", DEFAULT_RESERVED_CONNECTIONS);
        return new RemoteTransactionOptions(
                config.getInt(base + "idleTimeoutSeconds", (int) (d.idleTimeoutMs / 1000)) * 1000L,
                config.getInt(base + "maxLifetimeSeconds", (int) (d.maxLifetimeMs / 1000)) * 1000L,
                config.getInt(base + "outcomeRetentionSeconds", (int) (d.outcomeRetentionMs / 1000)) * 1000L,
                config.getInt(base + "maxOpen", Math.max(1, poolSize - reserved)),
                config.getInt(base + "maxOpenPerOwner", d.maxOpenPerOwner),
                config.getInt(base + "reapIntervalSeconds", (int) (d.reapIntervalMs / 1000)) * 1000L,
                config.getInt(base + "maxOpenPerUser", d.maxOpenPerPrincipal),
                config.getInt(base + "maxQueuedPerUser", d.maxQueuedPerPrincipal),
                config.getInt(base + "queueWaitSeconds", (int) (d.queueWaitMs / 1000)) * 1000L,
                config.getInt(base + "maxNestedPerTransaction", d.maxNestedPerTransaction),
                config.getInt(base + "maxRetainedOutcomes", d.maxRetainedOutcomes));
    }

    private RemoteTransactionOptions with(long idle, long lifetime, int open, int perOwner, long reap, int perPrincipal,
            int queued, long wait, int nested) {
        return new RemoteTransactionOptions(idle, lifetime, outcomeRetentionMs, open, perOwner, reap, perPrincipal,
                queued, wait, nested, maxRetainedOutcomes);
    }

    public RemoteTransactionOptions withIdleTimeoutMs(long v) {
        return with(v, maxLifetimeMs, maxOpen, maxOpenPerOwner, reapIntervalMs, maxOpenPerPrincipal,
                maxQueuedPerPrincipal, queueWaitMs, maxNestedPerTransaction);
    }

    public RemoteTransactionOptions withMaxLifetimeMs(long v) {
        return with(idleTimeoutMs, v, maxOpen, maxOpenPerOwner, reapIntervalMs, maxOpenPerPrincipal,
                maxQueuedPerPrincipal, queueWaitMs, maxNestedPerTransaction);
    }

    public RemoteTransactionOptions withMaxOpen(int v) {
        return with(idleTimeoutMs, maxLifetimeMs, v, maxOpenPerOwner, reapIntervalMs, maxOpenPerPrincipal,
                maxQueuedPerPrincipal, queueWaitMs, maxNestedPerTransaction);
    }

    public RemoteTransactionOptions withMaxOpenPerOwner(int v) {
        return with(idleTimeoutMs, maxLifetimeMs, maxOpen, v, reapIntervalMs, maxOpenPerPrincipal,
                maxQueuedPerPrincipal, queueWaitMs, maxNestedPerTransaction);
    }

    public RemoteTransactionOptions withReapIntervalMs(long v) {
        return with(idleTimeoutMs, maxLifetimeMs, maxOpen, maxOpenPerOwner, v, maxOpenPerPrincipal,
                maxQueuedPerPrincipal, queueWaitMs, maxNestedPerTransaction);
    }

    public RemoteTransactionOptions withMaxOpenPerPrincipal(int v) {
        return with(idleTimeoutMs, maxLifetimeMs, maxOpen, maxOpenPerOwner, reapIntervalMs, v, maxQueuedPerPrincipal,
                queueWaitMs, maxNestedPerTransaction);
    }

    public RemoteTransactionOptions withMaxQueuedPerPrincipal(int v) {
        return with(idleTimeoutMs, maxLifetimeMs, maxOpen, maxOpenPerOwner, reapIntervalMs, maxOpenPerPrincipal, v,
                queueWaitMs, maxNestedPerTransaction);
    }

    public RemoteTransactionOptions withQueueWaitMs(long v) {
        return with(idleTimeoutMs, maxLifetimeMs, maxOpen, maxOpenPerOwner, reapIntervalMs, maxOpenPerPrincipal,
                maxQueuedPerPrincipal, v, maxNestedPerTransaction);
    }
}
