package com.quant.backend.service;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Pattern;

final class RecipeUrlPolicy {
    private static final Pattern DNS_NAME =
            Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*\\.(?:[a-z]{2,63}|xn--[a-z0-9-]{1,59})");

    private RecipeUrlPolicy() {}

    static URI validate(String value) {
        if (value == null || value.length() > 2048) throw UrlImportException.invalid();
        try {
            return normalized(new URI(value.strip()), true);
        } catch (URISyntaxException e) {
            throw UrlImportException.invalid();
        }
    }

    // Existing text imports may carry an HTTP provenance URL. They never fetch it.
    static String sourceKey(String value) {
        if (value == null || value.length() > 2048) return null;
        try {
            return normalized(new URI(value.strip()), false).toASCIIString();
        } catch (URISyntaxException | UrlImportException e) {
            return null;
        }
    }

    private static URI normalized(URI uri, boolean httpsOnly) throws URISyntaxException {
        String host = uri.getHost();
        String scheme = uri.getScheme();
        if (host == null || uri.getRawUserInfo() != null || scheme == null
                || !(scheme.equalsIgnoreCase("https") || !httpsOnly && scheme.equalsIgnoreCase("http"))) {
            throw UrlImportException.invalid();
        }
        host = host.toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        if (host.length() > 253 || !DNS_NAME.matcher(host).matches()
                || host.endsWith(".localhost") || host.endsWith(".local")
                || host.endsWith(".internal") || host.endsWith(".home.arpa")) {
            throw UrlImportException.invalid();
        }
        int defaultPort = scheme.equalsIgnoreCase("https") ? 443 : 80;
        if (uri.getPort() != -1 && uri.getPort() != defaultPort) throw UrlImportException.invalid();
        String path = uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
        String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
        return new URI(scheme.toLowerCase(Locale.ROOT) + "://" + host + path + query).normalize();
    }

    static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress();
        int a = bytes[0] & 255;
        int b = bytes[1] & 255;
        int c = bytes[2] & 255;
        if (bytes.length == 4) {
            int d = bytes[3] & 255;
            return !(a == 0 || a == 10 || a == 127 || a >= 224
                    || a == 100 && b >= 64 && b <= 127
                    || a == 169 && b == 254
                    || a == 172 && b >= 16 && b <= 31
                    || a == 192 && (b == 168 || b == 0 && (c == 0 || c == 2) || b == 88 && c == 99)
                    || a == 198 && (b == 18 || b == 19 || b == 51 && c == 100)
                    || a == 203 && b == 0 && c == 113
                    || a == 168 && b == 63 && c == 129 && d == 16);
        }
        // Allow global unicast only. Exclude protocol/transition and documentation ranges.
        return bytes.length == 16 && (a & 0xe0) == 0x20
                && !(a == 0x20 && (b == 2 || b == 1 && (c < 2 || c == 0x0d && (bytes[3] & 255) == 0xb8)))
                && !(a == 0x3f && b == 0xff && (c & 0xf0) == 0);
    }
}
