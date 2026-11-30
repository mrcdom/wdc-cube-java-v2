package br.com.wdc.store.persistence.client;

import br.com.wdc.framework.domain.exception.BusinessException;

/**
 * A request that got no response from the server: the connection failed, or the response was lost on the way. Unlike
 * an error the server answered ({@link HttpFailure}), the request may or may not have been carried out — a commit
 * whose response was lost may have committed, which only the server can tell ({@code GET /api/tx/status}).
 */
public class NoResponseException extends BusinessException {

    private static final long serialVersionUID = 5260357125196946812L;

    public NoResponseException(String message) {
        super(message);
    }

    public NoResponseException(String message, Exception cause) {
        super(message);
        addSuppressed(cause);
    }
}
