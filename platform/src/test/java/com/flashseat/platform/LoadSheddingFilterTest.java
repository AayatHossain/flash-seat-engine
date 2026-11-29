package com.flashseat.platform;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LoadSheddingFilterTest {

    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final LoadSheddingFilter filter =
            new LoadSheddingFilter(new LoadSheddingProperties(true, 2, Duration.ofSeconds(1)), metrics);

    @Test
    void fullReplicaTurnsNewRequestsAwayAtOnce() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch bothStarted = new CountDownLatch(2);
        FilterChain slowRequest = (request, response) -> {
            bothStarted.countDown();
            awaitQuietly(release);
        };

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<MockHttpServletResponse>> busy = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                busy.add(executor.submit(() -> call("/events/1/holds", slowRequest)));
            }
            assertThat(bothStarted.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(metrics.get("flashseat.requests.in_flight").gauge().value()).isEqualTo(2);

            MockHttpServletResponse rejected = call("/events/1/holds", (request, response) -> { });

            assertThat(rejected.getStatus()).isEqualTo(503);
            assertThat(rejected.getHeader("Retry-After")).isEqualTo("1");
            assertThat(rejected.getContentAsString()).contains("\"code\":\"overloaded\"");
            assertThat(metrics.get("flashseat.requests.shed").counter().count()).isEqualTo(1);

            release.countDown();
            for (Future<MockHttpServletResponse> request : busy) {
                assertThat(request.get().getStatus()).isEqualTo(200);
            }
        }
        assertThat(call("/events/1/holds", (request, response) -> { }).getStatus()).isEqualTo(200);
    }

    @Test
    void healthChecksAreNeverTurnedAway() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 2; i++) {
                executor.submit(() -> call("/orders", (request, response) -> awaitQuietly(release)));
            }
            awaitFull();

            assertThat(call("/actuator/health/readiness", (request, response) -> { }).getStatus()).isEqualTo(200);
            release.countDown();
        }
    }

    @Test
    void aFailingRequestStillGivesItsPlaceBack() throws Exception {
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> call("/orders", (request, response) -> {
                throw new IllegalStateException("boom");
            })).isInstanceOf(IllegalStateException.class);
        }
        assertThat(metrics.get("flashseat.requests.in_flight").gauge().value()).isZero();
    }

    private MockHttpServletResponse call(String path, FilterChain chain) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    private void awaitFull() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (metrics.get("flashseat.requests.in_flight").gauge().value() < 2 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
