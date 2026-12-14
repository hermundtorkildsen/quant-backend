package com.quant.backend.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Map;

final class ImportRequestFilter extends OncePerRequestFilter {
    private static final int JSON_LIMIT = 320 * 1024;
    private static final long MULTIPART_LIMIT = 6L * 1024 * 1024;
    private static final String PREFIX = "/api/recipes/";
    private static final Map<String, String> MESSAGES = Map.of(
            "import_busy", "En import pågår. Vent litt og prøv igjen.",
            "import_rate_limit", "Du har startet flere importer på kort tid. Vent litt og prøv igjen.",
            "import_daily_limit", "Du har nådd importgrensen for de siste 24 timene. Prøv igjen senere.",
            "import_service_limit", "Mise har nådd den felles importgrensen. Prøv igjen senere.");

    private final ImportQuota quota;

    ImportRequestFilter(ImportQuota quota) {
        this.quota = quota;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod()) || switch (request.getServletPath()) {
            case PREFIX + "import-text", PREFIX + "import-url", PREFIX + "import-image", PREFIX + "import-file" -> false;
            default -> switch (request.getRequestURI().substring(request.getContextPath().length())) {
                // Mock MVC and some forwarding configurations leave servletPath empty.
                case PREFIX + "import-text", PREFIX + "import-url", PREFIX + "import-image", PREFIX + "import-file" -> false;
                default -> true;
            };
        };
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof QuantPrincipal principal)) {
            JsonErrorWriter.write(response, 401, "unauthorized", "Logg inn for å importere.");
            return;
        }

        boolean url = request.getRequestURI().endsWith("/import-url") || request.getServletPath().endsWith("/import-url");
        boolean text = request.getRequestURI().endsWith("/import-text") || request.getServletPath().endsWith("/import-text");
        int jsonLimit = url ? 16 * 1024 : JSON_LIMIT;
        if (request.getContentLengthLong() > (url || text ? jsonLimit : MULTIPART_LIMIT)) {
            JsonErrorWriter.write(response, 413, "import_too_large", "Innholdet er for stort til å importere.");
            return;
        }
        var decision = quota.acquire(principal.userId());
        if (!decision.allowed()) {
            response.setHeader("Retry-After", Long.toString(decision.retryAfter()));
            JsonErrorWriter.write(response, 429, decision.error(), MESSAGES.get(decision.error()));
            return;
        }
        try {
            if (url || text) {
                byte[] bytes = request.getInputStream().readNBytes(jsonLimit + 1);
                if (bytes.length > jsonLimit) {
                    JsonErrorWriter.write(response, 413, "import_too_large", "Oppskriftsteksten er for stor.");
                    return;
                }
                chain.doFilter(withBody(request, bytes), response);
            } else {
                // Spring limits the decoded multipart body even when Content-Length is absent.
                chain.doFilter(request, response);
            }
        } finally {
            quota.release(principal.userId());
        }
    }

    private static HttpServletRequest withBody(HttpServletRequest request, byte[] bytes) {
        return new HttpServletRequestWrapper(request) {
            @Override
            public ServletInputStream getInputStream() {
                var input = new ByteArrayInputStream(bytes);
                return new ServletInputStream() {
                    @Override public int read() { return input.read(); }
                    @Override public int read(byte[] buffer, int offset, int length) {
                        return input.read(buffer, offset, length);
                    }
                    @Override public boolean isFinished() { return input.available() == 0; }
                    @Override public boolean isReady() { return true; }
                    @Override public void setReadListener(ReadListener listener) {
                        throw new UnsupportedOperationException("Recipe imports use synchronous request bodies");
                    }
                };
            }
        };
    }
}
