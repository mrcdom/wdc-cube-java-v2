package br.com.wdc.framework.domain.exception;

/**
 * Thrown when opening a remote transaction once a <b>cap</b> on open transactions is reached — global (protects the
 * connection pool), per owner (keeps one client from monopolizing the pool), or per user (whose begins wait their
 * turn a while, and past it are refused). Mapped to <b>HTTP 429 (Too Many
 * Requests)</b>, as every {@link TooManyRequestsException}: the requester should finish pending transactions and try again.
 */
public class TransactionLimitExceededException extends TooManyRequestsException {

	private static final long serialVersionUID = 1L;

	public TransactionLimitExceededException(String message) {
		super(message);
	}

	public TransactionLimitExceededException(String message, Long retryAfterSeconds) {
		super(message, retryAfterSeconds);
	}

}
