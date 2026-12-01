package br.com.wdc.framework.commons.serialization;

/**
 * What was read is not what the reader can take: text that is not JSON ({@link JsonSyntaxException}), or a value of
 * another type or out of range for the field. A server answers it as a bad request, never as its own failure.
 */
public class InvalidInputException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    public InvalidInputException(String message) {
        super(message);
    }

    public InvalidInputException(String message, Throwable cause) {
        super(message, cause);
    }
}
