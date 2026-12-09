
package com.epam.gymcrm.exception;

public class InvalidRequestFieldException extends IllegalArgumentException {

    private final String field;
    private final String code;

    public InvalidRequestFieldException(String field, String code, String message) {
        super(message);
        this.field = field;
        this.code = code;
    }

    public String field() {
        return field;
    }

    public String code() {
        return code;
    }
}
