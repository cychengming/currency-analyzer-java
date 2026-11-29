package com.currencyanalyzer.ai.mcp.client;

import com.currencyanalyzer.ai.mcp.client.McpServerCircuitBreaker.Permit;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpServerCircuitBreakerTests {

    @Test
    void tripsAtThresholdRejectsDuringOpenAllowsSingleHalfOpenProbeAndRecoversOrReopens() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-28T10:00:00Z"));
        McpServerCircuitBreaker breaker = new McpServerCircuitBreaker(3, Duration.ofSeconds(30), clock);

        assertEquals(McpServerCircuitBreaker.State.CLOSED, breaker.state());
        Permit p1 = breaker.tryAcquirePermit().orElseThrow();
        Permit p2 = breaker.tryAcquirePermit().orElseThrow();
        Permit p3 = breaker.tryAcquirePermit().orElseThrow();

        breaker.recordFailure(p1);
        breaker.recordFailure(p2);
        assertEquals(McpServerCircuitBreaker.State.CLOSED, breaker.state());
        assertEquals(2, breaker.consecutiveFailures());

        // Third consecutive failure trips the circuit OPEN
        breaker.recordFailure(p3);
        assertEquals(McpServerCircuitBreaker.State.OPEN, breaker.state());
        assertEquals(3, breaker.consecutiveFailures());
        assertTrue(breaker.tryAcquirePermit().isEmpty());

        // Still before openDuration -> remains rejected
        clock.advance(Duration.ofSeconds(29));
        assertTrue(breaker.tryAcquirePermit().isEmpty());
        assertEquals(McpServerCircuitBreaker.State.OPEN, breaker.state());

        // Past openDuration -> single HALF_OPEN probe allowed
        clock.advance(Duration.ofSeconds(1));
        Optional<Permit> halfOpenProbe = breaker.tryAcquirePermit();
        assertTrue(halfOpenProbe.isPresent());
        assertEquals(McpServerCircuitBreaker.State.HALF_OPEN, breaker.state());
        assertTrue(breaker.tryAcquirePermit().isEmpty());

        // Probe failure immediately re-opens circuit
        breaker.recordFailure(halfOpenProbe.get());
        assertEquals(McpServerCircuitBreaker.State.OPEN, breaker.state());
        assertTrue(breaker.tryAcquirePermit().isEmpty());

        // After another cooldown, probe succeeds -> CLOSED and counters reset
        clock.advance(Duration.ofSeconds(30));
        Permit recoveringProbe = breaker.tryAcquirePermit().orElseThrow();
        breaker.recordSuccess(recoveringProbe);
        assertEquals(McpServerCircuitBreaker.State.CLOSED, breaker.state());
        assertEquals(0, breaker.consecutiveFailures());
        assertTrue(breaker.tryAcquirePermit().isPresent());
    }

    @Test
    void ignoresLateSuccessAndStaleFailureFromPriorGeneration() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-28T10:00:00Z"));
        McpServerCircuitBreaker breaker = new McpServerCircuitBreaker(2, Duration.ofSeconds(30), clock);

        Permit slowInFlight = breaker.tryAcquirePermit().orElseThrow();
        Permit f1 = breaker.tryAcquirePermit().orElseThrow();
        Permit f2 = breaker.tryAcquirePermit().orElseThrow();

        breaker.recordFailure(f1);
        breaker.recordFailure(f2);
        assertEquals(McpServerCircuitBreaker.State.OPEN, breaker.state());

        // A slow call started BEFORE the circuit tripped cannot close an OPEN breaker
        breaker.recordSuccess(slowInFlight);
        assertEquals(McpServerCircuitBreaker.State.OPEN, breaker.state());
        assertTrue(breaker.tryAcquirePermit().isEmpty());

        // Even after entering HALF_OPEN and recovering to CLOSED, stale failure cannot corrupt state
        clock.advance(Duration.ofSeconds(30));
        Permit probe = breaker.tryAcquirePermit().orElseThrow();
        breaker.recordSuccess(slowInFlight);
        assertEquals(McpServerCircuitBreaker.State.HALF_OPEN, breaker.state());

        breaker.recordSuccess(probe);
        assertEquals(McpServerCircuitBreaker.State.CLOSED, breaker.state());

        breaker.recordFailure(f2);
        assertEquals(McpServerCircuitBreaker.State.CLOSED, breaker.state());
        assertEquals(0, breaker.consecutiveFailures());
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current;

        private MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        private void advance(Duration delta) {
            current.updateAndGet(now -> now.plus(delta));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}
