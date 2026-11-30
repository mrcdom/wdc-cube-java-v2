package br.com.wdc.framework.domain.exception;

/**
 * A write the data refuses: a reference to a row that does not exist, a required field without a value, a value
 * already taken. It is the request that is wrong (400), not the server.
 */
public class ConstraintViolationException extends InvalidRequestException {

    private static final long serialVersionUID = 1L;

    public ConstraintViolationException(String message) {
        super(message);
    }
}
