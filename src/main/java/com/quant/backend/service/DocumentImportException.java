package com.quant.backend.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public final class DocumentImportException extends ResponseStatusException {
    private final String code;

    DocumentImportException(HttpStatus status, String code, String message) {
        super(status, message);
        this.code = code;
    }

    public String code() { return code; }
}
