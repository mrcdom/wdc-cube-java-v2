package br.com.wdc.framework.commons.serialization;

/**
 * The text read is not well-formed JSON: what a server answers as a bad request, never as its own failure.
 */
public class JsonSyntaxException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    public JsonSyntaxException(String message) {
        super(message);
    }
}
