package com.currencyanalyzer.marketdata;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class FrankfurterFxClientTests {

    private static final Clock FIXED_CLOCK =
        Clock.fixed(Instant.parse("2027-01-02T12:00:00Z"), ZoneOffset.UTC);

    @Test
    void computesDirectInverseAndCrossRatesUsingPriorDayFallbackAcrossHolidays() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        FrankfurterFxClient client = new FrankfurterFxClient(new MarketHttpClient(builder.build()), FIXED_CLOCK);

        // Latest rates for USD -> EUR, JPY, GBP
        server.expect(requestTo("https://api.frankfurter.app/latest?from=USD&to=EUR%2CJPY%2CGBP"))
            .andRespond(withSuccess("""
                {
                  "base": "USD",
                  "date": "2027-01-02",
                  "rates": {"EUR": 0.92, "GBP": 0.79, "JPY": 156.0}
                }
                """, MediaType.APPLICATION_JSON));

        // Day 1 prior fails, day 2 prior has non-object rates, day 3 prior succeeds
        server.expect(requestTo("https://api.frankfurter.app/2027-01-01?from=USD&to=EUR%2CJPY%2CGBP"))
            .andRespond(withServerError());
        server.expect(requestTo("https://api.frankfurter.app/2026-12-31?from=USD&to=EUR%2CJPY%2CGBP"))
            .andRespond(withSuccess("{\"rates\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.frankfurter.app/2026-12-30?from=USD&to=EUR%2CJPY%2CGBP"))
            .andRespond(withSuccess("""
                {
                  "rates": {"EUR": 0.90, "GBP": 0.80, "JPY": 154.0}
                }
                """, MediaType.APPLICATION_JSON));

        Map<String, LiveRate> rates = client.fetchLiveRates(List.of("EUR/USD", "USD/JPY", "EUR/GBP", "INVALID"));
        server.verify();

        assertThat(rates).containsOnlyKeys("EUR/USD", "USD/JPY", "EUR/GBP");
        assertThat(rates.get("EUR/USD").rate()).isEqualTo(1.087);
        assertThat(rates.get("USD/JPY").rate()).isEqualTo(156.0);
        assertThat(rates.get("USD/JPY").change()).isEqualTo(2.0);
        assertThat(rates.get("EUR/GBP").rate()).isEqualTo(0.8587);
    }

    @Test
    void handlesUsdOnlyFallbackZeroPriorRatesAndUpstreamFailures() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        FrankfurterFxClient client = new FrankfurterFxClient(new MarketHttpClient(builder.build()), FIXED_CLOCK);

        // No non-USD currency in input defaults to EUR
        server.expect(requestTo("https://api.frankfurter.app/latest?from=USD&to=EUR"))
            .andRespond(withSuccess("""
                {
                  "base": "USD",
                  "date": "2027-01-02",
                  "rates": {"EUR": 0.92}
                }
                """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.frankfurter.app/2027-01-01?from=USD&to=EUR"))
            .andRespond(withSuccess("{\"rates\":{\"EUR\":0.92}}", MediaType.APPLICATION_JSON));
        assertThat(client.fetchLiveRates(List.of("USD/USD"))).isEmpty();
        server.verify();

        // Missing/zero rates + all 10 prior days failing -> zero-prior branch returns 0 change
        RestClient.Builder fallbackBuilder = RestClient.builder();
        MockRestServiceServer fallbackServer = MockRestServiceServer.bindTo(fallbackBuilder).build();
        FrankfurterFxClient fallbackClient = new FrankfurterFxClient(new MarketHttpClient(fallbackBuilder.build()), FIXED_CLOCK);

        fallbackServer.expect(requestTo("https://api.frankfurter.app/latest?from=USD&to=GBP%2CCHF%2CAUD"))
            .andRespond(withSuccess("""
                {
                  "base": "USD",
                  "date": "2027-01-02",
                  "rates": {"GBP": 0.80, "CHF": 0.0, "AUD": 1.50}
                }
                """, MediaType.APPLICATION_JSON));
        for (int daysBack = 1; daysBack <= 10; daysBack++) {
            LocalDate prior = LocalDate.of(2027, 1, 2).minusDays(daysBack);
            fallbackServer.expect(requestTo("https://api.frankfurter.app/" + prior + "?from=USD&to=GBP%2CCHF%2CAUD"))
                .andRespond(withServerError());
        }
        fallbackServer.expect(requestTo("https://api.frankfurter.app/latest?from=USD&to=JPY"))
            .andRespond(withServerError());
        fallbackServer.expect(requestTo("https://api.frankfurter.app/2026-12-26..2027-01-02?from=EUR&to=USD"))
            .andRespond(withServerError());

        Map<String, LiveRate> fallbackRates = fallbackClient.fetchLiveRates(List.of("USD/GBP", "CHF/USD", "CHF/AUD"));
        assertThat(fallbackRates.get("USD/GBP")).isEqualTo(new LiveRate(0.8, 0.0, 0.0));
        assertThat(fallbackRates).doesNotContainKeys("CHF/USD", "CHF/AUD");
        assertThat(fallbackClient.fetchLiveRates(List.of("USD/JPY"))).isEmpty();
        assertThat(fallbackClient.fetchHistory("EUR", "USD", 7)).isEmpty();
        fallbackServer.verify();
    }
}
