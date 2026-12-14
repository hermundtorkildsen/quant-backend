package com.quant.backend.service;

import jakarta.annotation.PreDestroy;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.util.Timeout;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Component
public class RecipePageFetcher {
    static final int MAX_BYTES = 1_500_000;
    private static final int MAX_REDIRECTS = 4;
    private static final Set<Integer> REDIRECTS = Set.of(301, 302, 303, 307, 308);
    private final Dns dns;
    private final Transport transport;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
            0, 3, 30, TimeUnit.SECONDS, new SynchronousQueue<>(), work -> {
                var thread = new Thread(work, "quant-recipe-url");
                thread.setDaemon(true);
                return thread;
            });

    public RecipePageFetcher() {
        this(InetAddress::getAllByName, RecipePageFetcher::getPinned);
    }

    RecipePageFetcher(Dns dns, Transport transport) {
        this.dns = dns;
        this.transport = transport;
    }

    @PreDestroy
    void close() {
        workers.shutdownNow();
    }

    Page fetch(URI start) {
        var cancellation = new Cancellation();
        final java.util.concurrent.Future<Page> task;
        try {
            task = workers.submit(() -> follow(start, cancellation));
        } catch (RejectedExecutionException e) {
            throw UrlImportException.busy();
        }
        try {
            return task.get(12, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            cancellation.cancel();
            task.cancel(true);
            throw UrlImportException.timeout();
        } catch (InterruptedException e) {
            cancellation.cancel();
            task.cancel(true);
            Thread.currentThread().interrupt();
            throw UrlImportException.timeout();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof UrlImportException failure) throw failure;
            if (e.getCause() instanceof SocketTimeoutException) throw UrlImportException.timeout();
            throw UrlImportException.unavailable();
        }
    }

    private Page follow(URI start, Cancellation cancellation) throws IOException {
        URI uri = start;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            if (Thread.currentThread().isInterrupted()) throw UrlImportException.timeout();
            InetAddress[] addresses = dns.lookup(uri.getHost());
            if (addresses.length == 0 || addresses.length > 16 || Arrays.stream(addresses).anyMatch(a -> !RecipeUrlPolicy.isPublic(a))) {
                throw UrlImportException.invalid();
            }
            // The transport receives the checked addresses. It cannot resolve the host a second time.
            Hop result = transport.get(uri, addresses, cancellation);
            if (result.body() != null) return new Page(uri, result.body(), result.charset());
            if (hop == MAX_REDIRECTS || result.location() == null) throw UrlImportException.unavailable();
            try {
                uri = RecipeUrlPolicy.validate(uri.resolve(result.location()).toString());
            } catch (IllegalArgumentException e) {
                throw UrlImportException.invalid();
            }
        }
        throw UrlImportException.unavailable();
    }

    private static Hop getPinned(URI uri, InetAddress[] allowed, Cancellation cancellation) throws IOException {
        Timeout stepTimeout = Timeout.ofSeconds(3);
        var manager = PoolingHttpClientConnectionManagerBuilder.create()
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(stepTimeout).setSocketTimeout(stepTimeout).build())
                .setDnsResolver(new DnsResolver() {
                    @Override public InetAddress[] resolve(String host) throws UnknownHostException {
                        checkHostname(host);
                        return allowed.clone();
                    }

                    @Override public String resolveCanonicalHostname(String host) throws UnknownHostException {
                        checkHostname(host);
                        return host;
                    }

                    private void checkHostname(String host) throws UnknownHostException {
                        if (!uri.getHost().equalsIgnoreCase(host)) throw new UnknownHostException();
                    }
                }).build();
        // Keep the original hostname for SNI and certificate checks. No proxy, cookies,
        // auth, connection reuse, automatic redirects or automatic decompression.
        try (var client = HttpClients.custom().setConnectionManager(manager)
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setConnectionRequestTimeout(stepTimeout).setResponseTimeout(stepTimeout).build())
                .disableRedirectHandling().disableAutomaticRetries()
                .disableCookieManagement().disableContentCompression().disableAuthCaching().build()) {
            var get = new HttpGet(uri);
            get.setHeader(HttpHeaders.ACCEPT, "text/html, application/xhtml+xml");
            get.setHeader(HttpHeaders.ACCEPT_ENCODING, "identity");
            get.setHeader(HttpHeaders.USER_AGENT, "Mise-Recipe-Import/1.0");
            cancellation.register(get);
            try (var response = client.executeOpen(null, get, HttpClientContext.create())) {
                try {
                    return interpret(response);
                } finally {
                    // Abort before close so a rejected response is not drained to EOF.
                    get.cancel();
                }
            } finally {
                cancellation.clear(get);
            }
        }
    }

    static Hop interpret(org.apache.hc.core5.http.ClassicHttpResponse response) throws IOException {
        int status = response.getCode();
        if (REDIRECTS.contains(status)) {
            var locations = response.getHeaders(HttpHeaders.LOCATION);
            if (locations.length != 1 || locations[0].getValue().length() > 2048) {
                throw UrlImportException.unavailable();
            }
            return new Hop(locations[0].getValue(), null, null);
        }
        if (status == 401 || status == 403 || status == 429 || status == 451) {
            throw UrlImportException.blocked();
        }
        if (status != 200 || response.getEntity() == null) throw UrlImportException.unavailable();
        var entity = response.getEntity();
        String encoding = entity.getContentEncoding();
        if (encoding != null && !encoding.equalsIgnoreCase("identity")) throw UrlImportException.notRecipe();
        ContentType contentType;
        try {
            contentType = ContentType.parse(entity.getContentType());
        } catch (RuntimeException e) {
            throw UrlImportException.notRecipe();
        }
        if (contentType == null || !Set.of("text/html", "application/xhtml+xml")
                .contains(contentType.getMimeType().toLowerCase(java.util.Locale.ROOT))) {
            throw UrlImportException.notRecipe();
        }
        if (entity.getContentLength() > MAX_BYTES) throw UrlImportException.tooLarge();
        var body = readBounded(entity.getContent());
        return new Hop(null, body, contentType.getCharset() == null
                ? null : contentType.getCharset().name());
    }

    static byte[] readBounded(java.io.InputStream stream) throws IOException {
        var output = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = stream.read(buffer, 0, Math.min(buffer.length, MAX_BYTES + 1 - output.size()))) != -1) {
            if (Thread.currentThread().isInterrupted()) throw UrlImportException.timeout();
            if (output.size() + count > MAX_BYTES) throw UrlImportException.tooLarge();
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    record Page(URI url, byte[] body, String charset) {}
    record Hop(String location, byte[] body, String charset) {}
    interface Dns { InetAddress[] lookup(String host) throws UnknownHostException; }
    interface Transport {
        Hop get(URI uri, InetAddress[] allowed, Cancellation cancellation) throws IOException;
    }

    static final class Cancellation {
        private boolean cancelled;
        private HttpGet current;

        synchronized void register(HttpGet request) {
            if (cancelled) throw UrlImportException.timeout();
            current = request;
        }

        synchronized void clear(HttpGet request) {
            if (current == request) current = null;
        }

        synchronized void cancel() {
            cancelled = true;
            if (current != null) current.cancel();
        }
    }
}
