package com.epam.gymcrm.exception;

import org.springframework.http.HttpStatus;

public class WorkloadUnavailableException extends RuntimeException {

    private final HttpStatus status;
    private final boolean retryable;

    public WorkloadUnavailableException(HttpStatus status, boolean retryable, String message) {
        super(message);
        this.status = status;
        this.retryable = retryable;
    }

    public HttpStatus status() {
        return status;
    }

    public boolean retryable() {
        return retryable;
    }
}
