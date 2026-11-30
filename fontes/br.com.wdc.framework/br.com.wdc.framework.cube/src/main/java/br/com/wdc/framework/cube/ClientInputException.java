package br.com.wdc.framework.cube;

/**
 * What a remote client sent cannot be taken: an event code the scope does not handle, or a form value that does not
 * convert to what the action reads. The client's mistake — the event is discarded — and not a failure of the
 * application, nor anything its user did.
 */
public class ClientInputException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    public ClientInputException(String message) {
        super(message);
    }

    public ClientInputException(String message, Throwable cause) {
        super(message, cause);
    }
}
