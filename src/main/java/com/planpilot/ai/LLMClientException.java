package com.planpilot.ai;

public class LLMClientException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final Integer httpStatus;

    public LLMClientException(String message) {
        super(message);
        this.httpStatus = null;
    }

    public LLMClientException(String message, Throwable cause) {
        super(message, cause);
        this.httpStatus = null;
    }

    /** Retain only the numeric provider status, never request or response contents. */
    public LLMClientException(String message, int httpStatus) {
        super(message);
        if (httpStatus < 100 || httpStatus > 599) throw new IllegalArgumentException("Invalid HTTP status.");
        this.httpStatus = httpStatus;
    }

    public Integer getHttpStatus() { return httpStatus; }
}
