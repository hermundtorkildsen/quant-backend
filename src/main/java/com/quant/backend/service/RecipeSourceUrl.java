package com.quant.backend.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

final class RecipeSourceUrl {
    private RecipeSourceUrl() {}

    // Source URLs are provenance only. Never resolve or fetch them on the server.
    static String validate(String input) {
        if (input == null || input.isBlank()) return null;
        String value = input.trim();
        try {
            if (value.length() > 2048) throw invalid();
            var uri = new URI(value);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || !("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))
                    || host == null || uri.getRawUserInfo() != null || uri.getPort() != -1) {
                throw invalid();
            }
            String hostname = host.toLowerCase(Locale.ROOT);
            if (!hostname.matches("(?=.*[a-z])[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.[a-z]{2,63}")
                    || hostname.endsWith(".local") || hostname.endsWith(".localhost")
                    || hostname.endsWith(".internal") || hostname.endsWith(".home.arpa")) {
                throw invalid();
            }
            return uri.toASCIIString();
        } catch (URISyntaxException ex) {
            throw invalid();
        }
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid recipe source URL");
    }
}
