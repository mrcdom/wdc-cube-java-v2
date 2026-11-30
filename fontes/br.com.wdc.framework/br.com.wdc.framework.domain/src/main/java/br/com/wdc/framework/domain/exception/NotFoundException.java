package br.com.wdc.framework.domain.exception;

/** What was asked for does not exist (404 over REST). */
public class NotFoundException extends BusinessException {

    private static final long serialVersionUID = 3189436046118937521L;

    public NotFoundException(String message) {
        super(message);
    }
}
