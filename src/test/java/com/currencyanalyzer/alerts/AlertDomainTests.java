package com.currencyanalyzer.alerts;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AlertDomainTests {

    private static final Instant NOW = Instant.parse("2027-01-02T12:00:00Z");

    @Test
    void parsesAlertConditionTypesAndCrossingClassification() {
        assertThat(AlertConditionType.fromValue(" cross_above ")).isEqualTo(AlertConditionType.CROSS_ABOVE);
        assertThat(AlertConditionType.fromValue("CROSS_BELOW")).isEqualTo(AlertConditionType.CROSS_BELOW);
        assertThat(AlertConditionType.fromValue("pct_move")).isEqualTo(AlertConditionType.PCT_MOVE);
        assertThat(AlertConditionType.fromValue("ma_crossover")).isEqualTo(AlertConditionType.MA_CROSSOVER);

        assertThat(AlertConditionType.CROSS_ABOVE.wireValue()).isEqualTo("cross_above");
        assertThat(AlertConditionType.CROSS_ABOVE.isPriceCrossing()).isTrue();
        assertThat(AlertConditionType.CROSS_BELOW.isPriceCrossing()).isTrue();
        assertThat(AlertConditionType.PCT_MOVE.isPriceCrossing()).isFalse();
        assertThat(AlertConditionType.MA_CROSSOVER.isPriceCrossing()).isFalse();

        assertThatThrownBy(() -> AlertConditionType.fromValue(null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AlertConditionType.fromValue("   "))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AlertConditionType.fromValue("unknown_rule"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void parsesAlertFrequencyAndDefaultsToOnce() {
        assertThat(AlertFrequency.fromValueOrDefault(null)).isEqualTo(AlertFrequency.ONCE);
        assertThat(AlertFrequency.fromValueOrDefault(" ")).isEqualTo(AlertFrequency.ONCE);
        assertThat(AlertFrequency.fromValueOrDefault("recurring")).isEqualTo(AlertFrequency.RECURRING);
        assertThat(AlertFrequency.fromValue("once")).isEqualTo(AlertFrequency.ONCE);
        assertThat(AlertFrequency.RECURRING.wireValue()).isEqualTo("RECURRING");

        assertThatThrownBy(() -> AlertFrequency.fromValue(null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AlertFrequency.fromValue("DAILY"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void parsesAlertRuleStatusesAndEditableConstraints() {
        assertThat(AlertRuleStatus.fromValue("armed")).isEqualTo(AlertRuleStatus.ARMED);
        assertThat(AlertRuleStatus.fromValue("triggered")).isEqualTo(AlertRuleStatus.TRIGGERED);
        assertThat(AlertRuleStatus.fromValue("paused")).isEqualTo(AlertRuleStatus.PAUSED);

        assertThat(AlertRuleStatus.ARMED.isEditable()).isTrue();
        assertThat(AlertRuleStatus.PAUSED.isEditable()).isTrue();
        assertThat(AlertRuleStatus.TRIGGERED.isEditable()).isFalse();
        assertThat(AlertRuleStatus.TRIGGERED.wireValue()).isEqualTo("TRIGGERED");

        assertThat(AlertRuleStatus.fromEditableValue("armed")).isEqualTo(AlertRuleStatus.ARMED);
        assertThat(AlertRuleStatus.fromEditableValue("paused")).isEqualTo(AlertRuleStatus.PAUSED);

        assertThatThrownBy(() -> AlertRuleStatus.fromValue(null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AlertRuleStatus.fromValue("ARCHIVED"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AlertRuleStatus.fromEditableValue(null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AlertRuleStatus.fromEditableValue("TRIGGERED"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsNullEnumComponentsInAlertRule() {
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> new AlertRule(
            id, 1L, "EUR/USD", "Break", null, 1.1, 30, 20, 50, "both",
            AlertFrequency.ONCE, 3600, true, AlertRuleStatus.ARMED, 1.09, null, NOW, NOW
        )).isInstanceOf(NullPointerException.class);

        assertThatThrownBy(() -> new AlertRule(
            id, 1L, "EUR/USD", "Break", AlertConditionType.CROSS_ABOVE, 1.1, 30, 20, 50, "both",
            null, 3600, true, AlertRuleStatus.ARMED, 1.09, null, NOW, NOW
        )).isInstanceOf(NullPointerException.class);

        assertThatThrownBy(() -> new AlertRule(
            id, 1L, "EUR/USD", "Break", AlertConditionType.CROSS_ABOVE, 1.1, 30, 20, 50, "both",
            AlertFrequency.ONCE, 3600, true, null, 1.09, null, NOW, NOW
        )).isInstanceOf(NullPointerException.class);
    }
}
