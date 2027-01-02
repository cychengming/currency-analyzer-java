package com.currencyanalyzer.alerts;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Triggered alert history entry returned by the monitoring API.
 */
public record AlertEntry(
    long id,
    String pair,
    @JsonProperty("percent_change") Double percentChange,
    @JsonProperty("old_rate") Double oldRate,
    @JsonProperty("new_rate") Double newRate,
    String timestamp,
    @JsonProperty("email_sent") boolean emailSent,
    @JsonProperty("alert_type") String alertType,
    @JsonProperty("trigger_value") Double triggerValue,
    @JsonProperty("threshold_value") Double thresholdValue
) {
}
