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
        assertThat(book.applyPolled(Map.of("EUR/USD", new LiveRate(1.5, 0.01, 0.67)), true))
            .containsExactly("EUR/USD");
        assertThat(book.snapshot().get("EUR/USD").rate()).isEqualTo(1.5);
    }

    @Test
    void ignoresBlankMidsAndNonFinitePolledQuotes() {
        LiveQuoteBook book = new LiveQuoteBook();

        assertThat(book.applyMid(null, 1)).isEmpty();
        assertThat(book.applyMid(" ", 1)).isEmpty();
        assertThat(book.applyMid("EUR/USD", Double.NaN)).isEmpty();
        assertThat(book.applyMid("EUR/USD", 0)).isEmpty();
        assertThat(book.applyPolled(null, true)).isEmpty();
        assertThat(book.applyPolled(Map.of(), false)).isEmpty();
        assertThat(book.applyPolled(Map.of("EUR/USD", new LiveRate(Double.NaN, 0, 0)), true)).isEmpty();
        assertThat(book.snapshot()).isEmpty();
        assertThat(LiveQuoteMath.fromClose(1.1, null)).isEqualTo(new LiveRate(1.1, 0, 0));
        assertThat(LiveQuoteMath.fromClose(1.1, Double.NaN)).isEqualTo(new LiveRate(1.1, 0, 0));
        assertThat(LiveQuoteMath.fromClose(1.1, 0.0)).isEqualTo(new LiveRate(1.1, 0, 0));
        assertThat(LiveQuoteMath.previousCloseOf(null)).isNaN();
        assertThat(LiveQuoteMath.previousCloseOf(new LiveRate(Double.NaN, 0, 0))).isNaN();
    }
}
