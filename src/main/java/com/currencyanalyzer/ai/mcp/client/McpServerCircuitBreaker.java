package com.currencyanalyzer.ai.mcp.client;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Thread-safe, generation-guarded circuit breaker isolating external MCP server failures from AskAI turns.
 * Late completions carrying stale permit generations cannot reopen or close a newer state epoch.
 */
public final class McpServerCircuitBreaker {

    public enum State {
        CLOSED,
        OPEN,
        HALF_OPEN
    }

    public record Permit(long generation, boolean halfOpenProbe) {
    }

    private final int failureThreshold;
    private final Duration openDuration;
    private final Clock clock;
    private final Object lock = new Object();
    private State state = State.CLOSED;
    private int consecutiveFailures;
    private Instant openedAt = Instant.EPOCH;
    private long generation;

    public McpServerCircuitBreaker(int failureThreshold, Duration openDuration, Clock clock) {
        this.failureThreshold = Math.max(1, failureThreshold);
        this.openDuration = openDuration == null || openDuration.isNegative() ? Duration.ofSeconds(30) : openDuration;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public Optional<Permit> tryAcquirePermit() {
        synchronized (lock) {
            if (state == State.CLOSED) {
                return Optional.of(new Permit(generation, false));
            }
            if (state == State.OPEN && !clock.instant().isBefore(openedAt.plus(openDuration))) {
                generation++;
                state = State.HALF_OPEN;
                return Optional.of(new Permit(generation, true));
            }
            return Optional.empty();
        }
    }

    public void recordSuccess(Permit permit) {
        if (permit == null) {
            return;
        }
        synchronized (lock) {
            if (permit.generation() != this.generation || state == State.OPEN) {
                return;
            }
            if (state == State.HALF_OPEN && permit.halfOpenProbe()) {
                consecutiveFailures = 0;
                state = State.CLOSED;
                generation++;
            } else if (state == State.CLOSED) {
                consecutiveFailures = 0;
            }
        }
    }

    public void recordFailure(Permit permit) {
        if (permit == null) {
            return;
        }
        synchronized (lock) {
            if (permit.generation() != this.generation) {
                return;
            }
            if (state == State.HALF_OPEN && permit.halfOpenProbe()) {
                openedAt = clock.instant();
                state = State.OPEN;
                generation++;
            } else if (state == State.CLOSED) {
                consecutiveFailures++;
                if (consecutiveFailures >= failureThreshold) {
                    openedAt = clock.instant();
                    state = State.OPEN;
                    generation++;
                }
            }
        }
    }

    public State state() {
        synchronized (lock) {
            return state;
        }
    }

    public int consecutiveFailures() {
        synchronized (lock) {
            return consecutiveFailures;
        }
    }
}
