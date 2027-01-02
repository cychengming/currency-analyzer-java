package com.currencyanalyzer.trade;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TradeDomainTests {

    private static final Instant NOW = Instant.parse("2027-01-02T12:00:00Z");

    @Test
    void parsesAndFormatsTradeSides() {
        assertThat(TradeSide.fromValue(" long ")).isEqualTo(TradeSide.LONG);
        assertThat(TradeSide.fromValue("SHORT")).isEqualTo(TradeSide.SHORT);
        assertThat(TradeSide.LONG.wireValue()).isEqualTo("long");
        assertThat(TradeSide.SHORT.wireValue()).isEqualTo("short");

        assertThatThrownBy(() -> TradeSide.fromValue(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TradeSide.fromValue(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TradeSide.fromValue("flat")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void parsesAndFormatsTradeStatuses() {
        assertThat(TradeStatus.fromValue(" open ")).isEqualTo(TradeStatus.OPEN);
        assertThat(TradeStatus.fromValue("CLOSED")).isEqualTo(TradeStatus.CLOSED);
        assertThat(TradeStatus.OPEN.wireValue()).isEqualTo("open");
        assertThat(TradeStatus.CLOSED.wireValue()).isEqualTo("closed");

        assertThatThrownBy(() -> TradeStatus.fromValue(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TradeStatus.fromValue("")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TradeStatus.fromValue("pending")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void enforcesTradeRecordInvariantsAndHelpers() {
        TradeRecord shortClosed = new TradeRecord(
            1L, "alice", "EUR/USD", TradeSide.SHORT, TradeStatus.CLOSED,
            1.10, 1.11, 1.09, 10_000.0, 100.0, 1.0, 0.005, 0.006,
            "Breakout", "Target hit", "", NOW, NOW, NOW, NOW
        );
        assertThat(shortClosed.isOpen()).isFalse();
        assertThat(shortClosed.isClosed()).isTrue();
        assertThat(shortClosed.isShort()).isTrue();

        TradeRecord longOpen = new TradeRecord(
            2L, "alice", "GOLD/USD", TradeSide.LONG, TradeStatus.OPEN,
            2650.0, 2600.0, null, 2.0, 100.0, 1.0, 25.0, 18.0,
            "Trend", null, "", NOW, null, NOW, NOW
        );
        assertThat(longOpen.isOpen()).isTrue();
        assertThat(longOpen.isClosed()).isFalse();
        assertThat(longOpen.isShort()).isFalse();

        assertThatThrownBy(() -> new TradeRecord(
            3L, "alice", "EUR/USD", null, TradeStatus.OPEN,
            1.10, 1.09, null, 1000.0, 10.0, 0.1, null, null,
            "Entry", null, "", NOW, null, NOW, NOW
        )).isInstanceOf(NullPointerException.class);

        assertThatThrownBy(() -> new TradeRecord(
            4L, "alice", "EUR/USD", TradeSide.LONG, null,
            1.10, 1.09, null, 1000.0, 10.0, 0.1, null, null,
            "Entry", null, "", NOW, null, NOW, NOW
        )).isInstanceOf(NullPointerException.class);
    }
}
