package com.ishita.tripcoordinatorplatform.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public class CodedStatusException extends ResponseStatusException {
    private final String code;

    public CodedStatusException(HttpStatus status, String code, String reason) {
        super(status, reason);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
