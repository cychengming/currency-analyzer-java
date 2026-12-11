package com.currencyanalyzer.marketdata;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LiveQuoteBookTests {

    @Test
    void midWithoutACloseDoesNotTurnTheNextTickIntoTheDayMove() {
        LiveQuoteBook book = new LiveQuoteBook();

        assertThat(book.applyMid("EUR/USD", 1.10)).containsExactly("EUR/USD");
        assertThat(book.applyMid("EUR/USD", 1.10000001)).isEmpty();
        assertThat(book.applyMid("EUR/USD", 1.11)).containsExactly("EUR/USD");

        assertThat(book.snapshot().get("EUR/USD")).isEqualTo(new LiveRate(1.11, 0, 0));
    }

    @Test
    void polledCloseUpdatesTheDayMoveWithoutReplacingAStreamedMid() {
        LiveQuoteBook book = new LiveQuoteBook();
        book.applyMid("EUR/USD", 1.11);
        book.applyPolled(Map.of("GOLD/USD", new LiveRate(2000, 10, 0.5)), true);

        assertThat(book.applyPolled(Map.of(
            "EUR/USD", new LiveRate(1.095, 0.005, 0.46),
            "GOLD/USD", new LiveRate(2000, 10, 0.5)
        ), false)).containsExactly("EUR/USD");

        assertThat(book.snapshot().get("EUR/USD")).isEqualTo(new LiveRate(1.11, 0.02, 1.83));
        assertThat(book.snapshot().get("GOLD/USD")).isEqualTo(new LiveRate(2000, 10, 0.5));
        assertThat(book.applyPolled(Map.of("GOLD/USD", new LiveRate(2000, 10, 0.5)), true)).isEmpty();
    }
}
