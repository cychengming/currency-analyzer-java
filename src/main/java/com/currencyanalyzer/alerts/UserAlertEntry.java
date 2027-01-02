package com.currencyanalyzer.alerts;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

/**
 * Triggered alert entry delivered to an individual user's inbox.
 */
public record UserAlertEntry(
    long id,
    @JsonProperty("user_id") Long userId,
    @JsonProperty("rule_id") UUID ruleId,
    @JsonProperty("rule_name") String ruleName,
    String pair,
    @JsonProperty("percent_change") Double percentChange,
    @JsonProperty("old_rate") Double oldRate,
    @JsonProperty("new_rate") Double newRate,
    String timestamp,
    @JsonProperty("email_sent") boolean emailSent,
    @JsonProperty("alert_type") String alertType,
    @JsonProperty("trigger_value") Double triggerValue,
    @JsonProperty("threshold_value") Double thresholdValue,
    @JsonProperty("read_at") String readAt
) {
}
