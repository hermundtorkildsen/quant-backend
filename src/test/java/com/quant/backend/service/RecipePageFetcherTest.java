package com.quant.backend.service;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RecipePageFetcherTest {
    @Test void validRedirectsResolveAndPinEachHop() throws Exception {
        InetAddress publicAddress = InetAddress.getByAddress(new byte[]{93, (byte)184, (byte)216, 34});
        var queried = new ArrayList<String>();
        var transported = new ArrayList<URI>();
        var fetcher = new RecipePageFetcher(host -> {
            queried.add(host);
            return new InetAddress[]{ publicAddress };
        }, (uri, allowed, cancellation) -> {
            assertArrayEquals(new InetAddress[]{ publicAddress }, allowed);
            transported.add(uri);
            return uri.getHost().equals("recipe.example")
                    ? new RecipePageFetcher.Hop("https://www.recipe.example/final#source", null, null)
                    : new RecipePageFetcher.Hop(null, new byte[]{1}, "UTF-8");
        });
        try {
            var result = fetcher.fetch(RecipeUrlPolicy.validate("https://recipe.example/start"));
            assertEquals("https://www.recipe.example/final", result.url().toString());
            assertEquals(List.of("recipe.example", "www.recipe.example"), queried);
            assertEquals(2, transported.size());
        } finally {
            fetcher.close();
        }
    }

    @Test void rejectedAddressesNeverReachTransportEvenOnRedirect() throws Exception {
        var publicAddress = InetAddress.getByAddress(new byte[]{93, (byte)184, (byte)216, 34});
        for (String privateAddress : List.of("127.0.0.1", "10.1.2.3", "172.16.2.3", "192.168.1.1",
                "169.254.169.254", "100.64.1.2", "168.63.129.16", "::1", "fc00::1",
                "fe80::1", "::ffff:127.0.0.1", "2001:db8::1")) {
            var badAddress = InetAddress.getByName(privateAddress);
            assertFalse(RecipeUrlPolicy.isPublic(badAddress), privateAddress);
            var calls = new AtomicInteger();
            var fetcher = new RecipePageFetcher(host -> host.equals("recipe.example")
                    ? new InetAddress[]{publicAddress}
                    : new InetAddress[]{publicAddress, badAddress},
                    (uri, allowed, cancellation) -> {
                        calls.incrementAndGet();
                        return new RecipePageFetcher.Hop("https://second.example/path", null, null);
                    });
            try {
                assertEquals("recipe_url_invalid", assertThrows(UrlImportException.class,
                        () -> fetcher.fetch(RecipeUrlPolicy.validate("https://recipe.example"))).code());
                assertEquals(1, calls.get());
            } finally {
                fetcher.close();
            }
        }
    }

    @Test void rejectsNonHttpsAndInvalidAuthority() {
        for (String value : List.of("http://recipe.example/", "https://localhost/",
                "https://127.0.0.1/", "https://[::1]/", "https://user@recipe.example/",
                "https://recipe.example:8443/", "file:///recipe")) {
            assertThrows(UrlImportException.class, () -> RecipeUrlPolicy.validate(value), value);
        }
    }

    @Test void limitsRedirectsAndMapsUnreachableOrTimedOutHosts() throws Exception {
        var source = RecipeUrlPolicy.validate("https://recipe.example");
        var publicAddress = InetAddress.getByAddress(new byte[]{93, (byte)184, (byte)216, 34});
        var count = new AtomicInteger();
        var redirecting = new RecipePageFetcher(host -> new InetAddress[]{publicAddress},
                (uri, addresses, cancellation) -> new RecipePageFetcher.Hop("/" + count.incrementAndGet(), null, null));
        var noDns = new RecipePageFetcher(host -> { throw new UnknownHostException(); },
                (uri, addresses, cancellation) -> fail("must not connect after resolution fails"));
        var slow = new RecipePageFetcher(host -> new InetAddress[]{publicAddress},
                (uri, addresses, cancellation) -> { throw new SocketTimeoutException(); });
        try {
            assertEquals("recipe_site_unavailable", assertThrows(UrlImportException.class,
                    () -> redirecting.fetch(source)).code());
            assertEquals(5, count.get());
            assertEquals("recipe_site_unavailable", assertThrows(UrlImportException.class,
                    () -> noDns.fetch(source)).code());
            assertEquals("recipe_site_timeout", assertThrows(UrlImportException.class,
                    () -> slow.fetch(source)).code());
        } finally {
            redirecting.close();
            noDns.close();
            slow.close();
        }
    }

    @Test void checksStatusMediaTypeEncodingAndLengthBeforeReading() throws Exception {
        var html = new org.apache.hc.core5.http.message.BasicClassicHttpResponse(200);
        html.setEntity(new org.apache.hc.core5.http.io.entity.StringEntity("<h1>Recipe</h1>",
                org.apache.hc.core5.http.ContentType.TEXT_HTML));
        assertNotNull(RecipePageFetcher.interpret(html).body());

        var wrongType = new org.apache.hc.core5.http.message.BasicClassicHttpResponse(200);
        wrongType.setEntity(new org.apache.hc.core5.http.io.entity.StringEntity("PDF",
                org.apache.hc.core5.http.ContentType.APPLICATION_PDF));
        assertEquals("recipe_not_found_on_page",
                assertThrows(UrlImportException.class, () -> RecipePageFetcher.interpret(wrongType)).code());

        for (int status : new int[]{401, 403, 429}) {
            var blocked = new org.apache.hc.core5.http.message.BasicClassicHttpResponse(status);
            assertEquals("recipe_site_blocked",
                    assertThrows(UrlImportException.class, () -> RecipePageFetcher.interpret(blocked)).code());
        }
        var tooLarge = new org.apache.hc.core5.http.message.BasicClassicHttpResponse(200);
        tooLarge.setEntity(new org.apache.hc.core5.http.io.entity.InputStreamEntity(
                new ByteArrayInputStream(new byte[0]), RecipePageFetcher.MAX_BYTES + 1L,
                org.apache.hc.core5.http.ContentType.TEXT_HTML));
        assertEquals("recipe_page_too_large",
                assertThrows(UrlImportException.class, () -> RecipePageFetcher.interpret(tooLarge)).code());

        var compressed = new org.apache.hc.core5.http.message.BasicClassicHttpResponse(200);
        compressed.setEntity(new org.apache.hc.core5.http.io.entity.ByteArrayEntity(
                new byte[0], org.apache.hc.core5.http.ContentType.TEXT_HTML, "gzip"));
        assertEquals("recipe_not_found_on_page",
                assertThrows(UrlImportException.class, () -> RecipePageFetcher.interpret(compressed)).code());
    }

    @Test void streamsAtMostTheConfiguredLimit() throws Exception {
        assertEquals(RecipePageFetcher.MAX_BYTES, RecipePageFetcher.readBounded(
                new ByteArrayInputStream(new byte[RecipePageFetcher.MAX_BYTES])).length);
        assertEquals("recipe_page_too_large", assertThrows(UrlImportException.class, () ->
                RecipePageFetcher.readBounded(new ByteArrayInputStream(
                        new byte[RecipePageFetcher.MAX_BYTES + 1]))).code());
    }
}
