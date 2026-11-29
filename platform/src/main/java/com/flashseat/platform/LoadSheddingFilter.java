package com.flashseat.platform;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.concurrent.Semaphore;

/**
 * Caps how many requests a replica works on at once. When it is full, a new request is answered
 * at once with 503 and Retry-After instead of waiting.
 * <p>
 * Without this, virtual threads accept every request; under overload the waiting ones filled the heap
 * until the replica ran out of memory and stopped answering, even after the load was gone. Turning
 * a few requests away keeps the replica healthy and fast for the ones it does take.
 * Health and metrics endpoints are never turned away, so an overloaded replica is not mistaken for a dead one.
 */
public class LoadSheddingFilter extends OncePerRequestFilter {

    private final Semaphore permits;
    private final long retryAfterSeconds;
    private final Counter shed;

    public LoadSheddingFilter(LoadSheddingProperties properties, MeterRegistry metrics) {
        int limit = properties.maxConcurrentRequests();
        this.permits = new Semaphore(limit);
        this.retryAfterSeconds = Math.max(1, properties.retryAfter().toSeconds());
        this.shed = Counter.builder("flashseat.requests.shed")
                .description("Requests turned away because the replica was at capacity")
                .register(metrics);
        Gauge.builder("flashseat.requests.in_flight", permits, p -> limit - p.availablePermits())
                .description("Requests this replica is working on right now")
                .register(metrics);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!permits.tryAcquire()) {
            shed.increment();
            reject(request, response);
            return;
        }
        try {
            chain.doFilter(request, response);
        } finally {
            permits.release();
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/actuator");
    }

    private void reject(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds));
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        // Same shape as the services' other problem responses. Written by hand to stay cheap under overload.
        response.getWriter().write("""
                {"type":"about:blank","title":"Service overloaded","status":503,\
                "detail":"This replica is at capacity. Retry after %d second(s).",\
                "instance":"%s","code":"overloaded"}""".formatted(retryAfterSeconds, request.getRequestURI()));
    }
}
