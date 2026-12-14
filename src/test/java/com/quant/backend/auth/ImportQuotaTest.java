package com.quant.backend.auth;

import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import static org.junit.jupiter.api.Assertions.*;

class ImportQuotaTest {
    @Test void rejectsBurstAndDailyLimitsWithoutChargingRejectedCalls() {
        var time = new TestClock();
        var quota = new ImportQuota(2, 3, 4, 2, time);
        complete(quota, "a");
        complete(quota, "a");
        assertEquals(new ImportQuota.Decision("import_rate_limit", 60), quota.acquire("a"));
        complete(quota, "b");
        time.now = time.now.plusSeconds(60);
        complete(quota, "a");
        assertEquals("import_daily_limit", quota.acquire("a").error());
        assertEquals("import_service_limit", quota.acquire("b").error());
        time.now = time.now.plusSeconds(86400);
        complete(quota, "a");
    }

    @Test void concurrentRequestsCannotReserveForTheSameAccountTwice() throws Exception {
        var quota = new ImportQuota(4, 10, 20, 2, new TestClock());
        var ready = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> { ready.await(); return quota.acquire("a"); });
            var second = executor.submit(() -> { ready.await(); return quota.acquire("a"); });
            ready.countDown();
            var result = List.of(first.get(), second.get());
            assertEquals(1, result.stream().filter(ImportQuota.Decision::allowed).count());
            assertEquals(1, result.stream().filter(d -> "import_busy".equals(d.error())).count());
            assertTrue(quota.acquire("b").allowed());
            assertEquals("import_busy", quota.acquire("c").error());
            quota.release("a");
            assertTrue(quota.acquire("c").allowed());
        } finally {
            executor.shutdownNow();
        }
    }

    private static void complete(ImportQuota quota, String account) {
        assertTrue(quota.acquire(account).allowed());
        quota.release(account);
    }

    private static final class TestClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
