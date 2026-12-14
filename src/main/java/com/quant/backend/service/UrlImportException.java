package com.quant.backend.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public final class UrlImportException extends ResponseStatusException {
    private final String code;

    private UrlImportException(HttpStatus status, String code) {
        super(status);
        this.code = code;
    }

    public String code() { return code; }

    static UrlImportException invalid() {
        return new UrlImportException(HttpStatus.BAD_REQUEST, "recipe_url_invalid");
    }

    static UrlImportException unavailable() {
        return new UrlImportException(HttpStatus.BAD_GATEWAY, "recipe_site_unavailable");
    }

    static UrlImportException blocked() {
        return new UrlImportException(HttpStatus.BAD_GATEWAY, "recipe_site_blocked");
    }

    static UrlImportException timeout() {
        return new UrlImportException(HttpStatus.GATEWAY_TIMEOUT, "recipe_site_timeout");
    }

    static UrlImportException tooLarge() {
        return new UrlImportException(HttpStatus.PAYLOAD_TOO_LARGE, "recipe_page_too_large");
    }

    static UrlImportException notRecipe() {
        return new UrlImportException(HttpStatus.UNPROCESSABLE_ENTITY, "recipe_not_found_on_page");
    }

    static UrlImportException duplicate() {
        return new UrlImportException(HttpStatus.CONFLICT, "recipe_url_duplicate");
    }

    static UrlImportException multiple() {
        return new UrlImportException(HttpStatus.UNPROCESSABLE_ENTITY, "recipe_url_multiple");
    }

    static UrlImportException busy() {
        return new UrlImportException(HttpStatus.SERVICE_UNAVAILABLE, "recipe_url_busy");
    }
}
