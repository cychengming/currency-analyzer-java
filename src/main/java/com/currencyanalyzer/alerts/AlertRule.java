package com.currencyanalyzer.alerts;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * User-configured alert rule evaluated against live and historical market rates.
 */
public record AlertRule(
    UUID id,
    long userId,
    String pair,
    String nickname,
    AlertConditionType conditionType,
    Double targetValue,
    int windowDays,
    int maShortPeriod,
    int maLongPeriod,
    String signalType,
    AlertFrequency frequency,
    int cooldownSeconds,
    boolean notifyEmail,
    AlertRuleStatus status,
    Double lastEvaluatedRate,
    Instant lastTriggeredAt,
    Instant createdAt,
    Instant updatedAt
) {
    public AlertRule {
        Objects.requireNonNull(conditionType, "conditionType must not be null");
        Objects.requireNonNull(frequency, "frequency must not be null");
        Objects.requireNonNull(status, "status must not be null");
    }
}
