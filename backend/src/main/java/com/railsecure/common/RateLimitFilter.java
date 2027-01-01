package com.railsecure.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Simple sliding-window per-IP/bucket rate limiter for local single/dual-replica protection.
 * Emits Retry-After on HTTP 429 so clients back off cleanly.
 * Note: for multi-node production, move buckets to an edge WAF or Redis rate limiter.
 */
@Component
@Order(10)
public class RateLimitFilter extends OncePerRequestFilter {
    private record Window(long minuteEpoch, AtomicInteger count) {}

    private final RailSecureProperties props;
    private final Map<String, Window> buckets = new ConcurrentHashMap<>();

    public RateLimitFilter(RailSecureProperties props) {
        this.props = props;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (props.rateLimit() == null || !props.rateLimit().enabled()) {
            chain.doFilter(req, res);
            return;
        }
        String path = req.getRequestURI();
        int limit = resolveLimit(path);
        if (limit <= 0) {
            chain.doFilter(req, res);
            return;
        }
        String client = req.getRemoteAddr() == null ? "unknown" : req.getRemoteAddr();
        String bucketName = resolveBucket(path);
        long nowMinute = System.currentTimeMillis() / 60_000L;
        String key = bucketName + ":" + client;

        Window w = buckets.compute(key, (k, existing) -> {
            if (existing == null || existing.minuteEpoch() != nowMinute) {
                return new Window(nowMinute, new AtomicInteger(1));
            }
            existing.count().incrementAndGet();
            return existing;
        });

        // Opportunistic cleanup to keep memory bounded
        if (buckets.size() > 5000) {
            buckets.entrySet().removeIf(e -> e.getValue().minuteEpoch() < nowMinute - 1);
        }

        if (w.count().get() > limit) {
            int retryAfter = (int) Math.max(1, 60 - ((System.currentTimeMillis() / 1000) % 60));
            res.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            res.setHeader("Retry-After", String.valueOf(retryAfter));
            res.setContentType("application/json");
            res.getWriter().write("{\"code\":\"RATE_LIMITED\",\"message\":\"Too many requests. Retry after "
                    + retryAfter + "s.\",\"status\":429}");
            return;
        }
        chain.doFilter(req, res);
    }

    private String resolveBucket(String path) {
        if (path.startsWith("/api/v1/auth/login")) return "auth";
        if (path.startsWith("/api/v1/verify")) return "verify";
        if (path.startsWith("/api/v1/sync")) return "sync";
        if (path.startsWith("/api/v1/tickets") || path.startsWith("/api/v1/adapter")) return "issue";
        return "other";
    }

    private int resolveLimit(String path) {
        return switch (resolveBucket(path)) {
            case "auth" -> props.rateLimit().authPerMinute();
            case "verify" -> props.rateLimit().verifyPerMinute();
            case "sync" -> props.rateLimit().syncPerMinute();
            case "issue" -> props.rateLimit().issuePerMinute();
            default -> 0;
        };
    }
}
