package com.quant.backend.auth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;

@Component
public class ImportQuota {
    private static final Duration MINUTE = Duration.ofMinutes(1);
    private static final Duration DAY = Duration.ofDays(1);

    private final int accountMinute;
    private final int accountDay;
    private final int globalDay;
    private final int concurrency;
    private final Clock clock;
    private final ArrayDeque<Instant> recent = new ArrayDeque<>();
    private final Map<String, ArrayDeque<Instant>> accounts = new HashMap<>();
    private final Set<String> activeAccounts = new HashSet<>();

    @org.springframework.beans.factory.annotation.Autowired
    public ImportQuota(
            @Value("${quant.imports.account-per-minute:4}") int accountMinute,
            @Value("${quant.imports.account-per-day:25}") int accountDay,
            @Value("${quant.imports.global-per-day:120}") int globalDay,
            @Value("${quant.imports.max-concurrent:3}") int concurrency) {
        this(accountMinute, accountDay, globalDay, concurrency, Clock.systemUTC());
    }

    ImportQuota(int accountMinute, int accountDay, int globalDay, int concurrency, Clock clock) {
        if (accountMinute <= 0 || accountDay <= 0 || globalDay <= 0 || concurrency <= 0) {
            throw new IllegalArgumentException("Import limits must be positive");
        }
        this.accountMinute = accountMinute;
        this.accountDay = accountDay;
        this.globalDay = globalDay;
        this.concurrency = concurrency;
        this.clock = clock;
    }

    synchronized Decision acquire(String account) {
        Instant now = clock.instant();
        expire(recent, now.minus(DAY));
        accounts.values().removeIf(queue -> {
            expire(queue, now.minus(DAY));
            return queue.isEmpty();
        });

        if (activeAccounts.contains(account) || activeAccounts.size() >= concurrency) {
            return new Decision("import_busy", 3);
        }

        var history = accounts.get(account);
        if (history != null && history.size() >= accountDay) {
            return waitFor("import_daily_limit", now, history.getFirst().plus(DAY));
        }
        if (history != null) {
            var iterator = history.descendingIterator();
            int inWindow = 0;
            while (iterator.hasNext()) {
                var attempt = iterator.next();
                if (!attempt.isAfter(now.minus(MINUTE))) break;
                if (++inWindow == accountMinute) {
                    return waitFor("import_rate_limit", now, attempt.plus(MINUTE));
                }
            }
        }
        if (recent.size() >= globalDay) {
            return waitFor("import_service_limit", now, recent.getFirst().plus(DAY));
        }
        recent.addLast(now);
        accounts.computeIfAbsent(account, key -> new ArrayDeque<>()).addLast(now);
        activeAccounts.add(account);
        return new Decision(null, 0);
    }

    synchronized void release(String account) {
        activeAccounts.remove(account);
    }

    private static void expire(ArrayDeque<Instant> queue, Instant cutoff) {
        while (!queue.isEmpty() && !queue.getFirst().isAfter(cutoff)) {
            queue.removeFirst();
        }
    }

    private static Decision waitFor(String code, Instant now, Instant retry) {
        return new Decision(code, Math.max(1, (Duration.between(now, retry).toMillis() + 999) / 1000));
    }

    record Decision(String error, long retryAfter) {
        boolean allowed() { return error == null; }
    }
}
