package com.safekeep.backend.config;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Per-IP rate limiting filter using Bucket4j token-bucket algorithm.
 *
 * Limits applied:
 *   POST /api/auth/login           — 10 attempts / 15 minutes  (brute-force guard)
 *   POST /api/auth/register        — 5  attempts / hour        (account creation spam guard)
 *   POST /api/auth/forgot-password — 3  attempts / 15 minutes  (email enumeration guard)
 *   /api/vault/**                  — 60 requests / minute      (vault operation throttle)
 *
 * Implementation: bounded in-memory ConcurrentHashMap with idle-entry eviction so memory
 * cannot grow unboundedly under sustained traffic. Relies on Tomcat's RemoteIpValve
 * (server.forward-headers-strategy=native) to safely resolve getRemoteAddr() behind trusted proxies.
 */
@Component
@Order(1) // runs before JWT filter
@Slf4j
public class RateLimitFilter extends OncePerRequestFilter {

    private static final int MAX_BUCKETS_PER_MAP = 10_000;
    private static final long BUCKET_IDLE_TTL_MS = Duration.ofHours(2).toMillis();
    private static final int CLEANUP_INTERVAL    = 256;

    private static final class BucketEntry {
        final Bucket bucket;
        volatile long lastAccessedMs;

        BucketEntry(Bucket bucket, long now) {
            this.bucket = bucket;
            this.lastAccessedMs = now;
        }
    }

    private final Map<String, BucketEntry> loginBuckets          = new ConcurrentHashMap<>();
    private final Map<String, BucketEntry> registerBuckets       = new ConcurrentHashMap<>();
    private final Map<String, BucketEntry> forgotPasswordBuckets = new ConcurrentHashMap<>();
    private final Map<String, BucketEntry> vaultBuckets          = new ConcurrentHashMap<>();
    private final AtomicInteger requestCounter = new AtomicInteger(0);

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {

        String ip     = extractClientIp(request);
        String uri    = request.getRequestURI();
        String method = request.getMethod();

        if (requestCounter.incrementAndGet() % CLEANUP_INTERVAL == 0) {
            evictExpiredEntries();
        }

        Bucket bucket = resolveBucket(ip, uri, method);

        if (bucket == null) {
            filterChain.doFilter(request, response);
            return;
        }

        if (bucket.tryConsume(1)) {
            filterChain.doFilter(request, response);
        } else {
            log.warn("Rate limit exceeded — ip={} uri={}", ip, uri);
            sendTooManyRequestsResponse(response, uri);
        }
    }

    // ==================== Bucket Resolution ====================

    private Bucket resolveBucket(String ip, String uri, String method) {
        if ("POST".equalsIgnoreCase(method) && uri.equals("/api/auth/login")) {
            return getOrCreateBucket(loginBuckets, ip, 10, Duration.ofMinutes(15));
        }

        if ("POST".equalsIgnoreCase(method) && uri.equals("/api/auth/register")) {
            return getOrCreateBucket(registerBuckets, ip, 5, Duration.ofHours(1));
        }

        if ("POST".equalsIgnoreCase(method) && uri.equals("/api/auth/forgot-password")) {
            return getOrCreateBucket(forgotPasswordBuckets, ip, 3, Duration.ofMinutes(15));
        }

        if (uri.startsWith("/api/vault/")) {
            return getOrCreateBucket(vaultBuckets, ip, 60, Duration.ofMinutes(1));
        }

        return null;
    }

    private Bucket getOrCreateBucket(Map<String, BucketEntry> map, String ip, long capacity, Duration period) {
        long now = System.currentTimeMillis();
        BucketEntry existing = map.get(ip);
        if (existing != null) {
            existing.lastAccessedMs = now;
            return existing.bucket;
        }

        if (map.size() >= MAX_BUCKETS_PER_MAP) {
            evictMap(map, now);
            if (map.size() >= MAX_BUCKETS_PER_MAP) {
                // Hard cap fallback: clear oldest half if still full under DDoS
                map.clear();
            }
        }

        BucketEntry created = map.computeIfAbsent(ip, k -> new BucketEntry(buildBucket(capacity, period), now));
        created.lastAccessedMs = now;
        return created.bucket;
    }

    private Bucket buildBucket(long capacity, Duration period) {
        Bandwidth limit = Bandwidth.builder()
                .capacity(capacity)
                .refillGreedy(capacity, period)
                .build();
        return Bucket.builder().addLimit(limit).build();
    }

    private void evictExpiredEntries() {
        long now = System.currentTimeMillis();
        evictMap(loginBuckets, now);
        evictMap(registerBuckets, now);
        evictMap(forgotPasswordBuckets, now);
        evictMap(vaultBuckets, now);
    }

    private void evictMap(Map<String, BucketEntry> map, long now) {
        map.entrySet().removeIf(entry -> (now - entry.getValue().lastAccessedMs) > BUCKET_IDLE_TTL_MS);
    }

    // ==================== Helpers ====================

    /**
     * Uses request.getRemoteAddr(), which Tomcat RemoteIpValve populates safely from
     * X-Forwarded-For only when the request comes through a trusted internal proxy.
     */
    private String extractClientIp(HttpServletRequest request) {
        String remoteAddr = request.getRemoteAddr();
        return (remoteAddr != null && !remoteAddr.isBlank()) ? remoteAddr : "unknown";
    }

    private void sendTooManyRequestsResponse(HttpServletResponse response, String uri)
            throws IOException {
        response.setStatus(429);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        String safeUri = uri == null ? "" : uri.replace("\\", "\\\\").replace("\"", "\\\"");
        response.getWriter().write(
                "{\"status\":429,\"error\":\"Too Many Requests\"," +
                "\"message\":\"You have exceeded the rate limit for this endpoint. Please wait before retrying.\"," +
                "\"path\":\"" + safeUri + "\"}"
        );
    }
}
