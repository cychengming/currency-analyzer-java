package com.currencyanalyzer.quant.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.ta4j.core.BarSeries;

import java.io.IOException;
import java.io.InputStream;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 3 Quant regression suite:
 * 1. Golden-Master snapshot regression across all 4 master strategy profiles.
 * 2. Property-based causal prefix invariance proving zero look-ahead bias across SignalEngines and full runner.
 * 3. Property-based numerical stability and Spot + Carry - Friction attribution identity across randomized
 *    and adversarial market regimes (flat zero-vol, flash crash, sudden spike).
 */
class QuantGoldenMasterAndPropertyTests {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String GOLDEN_RESOURCE = "/quant/golden/fx-pipeline-golden.json";
    private static final double EPSILON = 1e-6;

    @Test
    void matchesFrozenGoldenMasterSnapshotsAcrossAllMasterStrategyProfiles() throws IOException {
        MasterPipelineConfiguration factory = new MasterPipelineConfiguration();
        FxMasterPipelineRunner runner = factory.fxMasterPipelineRunner(
            factory.volatilityTargetRiskSizer(),
            factory.executionAndCarrySimulator()
        );
        Map<String, MasterStrategyProfile> profiles = factory.masterStrategyProfiles();
        Map<String, List<FxDailyBar>> fixtureBars = canonicalMultiPairFixture();
        PipelineConfig config = PipelineConfig.defaults();

        JsonNode root;
        try (InputStream stream = getClass().getResourceAsStream(GOLDEN_RESOURCE)) {
            assertNotNull(stream, "Missing golden fixture resource: " + GOLDEN_RESOURCE);
            root = OBJECT_MAPPER.readTree(stream);
        }

        JsonNode expectedProfiles = root.get("profiles");
        assertNotNull(expectedProfiles, "Golden fixture must contain 'profiles' object");

        for (Map.Entry<String, MasterStrategyProfile> entry : profiles.entrySet()) {
            String profileId = entry.getKey();
            MasterStrategyProfile profile = entry.getValue();
            PipelineBacktestResult result = runner.run(
                profileId,
                fixtureBars,
                profile.signalEngine(),
                profile.riskOverlay(),
                config
            );
            PipelineSummary actual = result.summary();
            JsonNode expected = expectedProfiles.get(profileId);
            assertNotNull(expected, "Missing golden profile entry for " + profileId);

            assertThat(actual.finalEquityUsd())
                .as(profileId + " finalEquityUsd")
                .isCloseTo(expected.get("finalEquityUsd").asDouble(), within(EPSILON));
            assertThat(actual.totalReturnPct())
                .as(profileId + " totalReturnPct")
                .isCloseTo(expected.get("totalReturnPct").asDouble(), within(EPSILON));
            assertThat(actual.netSharpeRatio())
                .as(profileId + " netSharpeRatio")
                .isCloseTo(expected.get("netSharpeRatio").asDouble(), within(EPSILON));
            assertThat(actual.maxDrawdownPct())
                .as(profileId + " maxDrawdownPct")
                .isCloseTo(expected.get("maxDrawdownPct").asDouble(), within(EPSILON));
            assertThat(actual.totalSpotPnlUsd())
                .as(profileId + " totalSpotPnlUsd")
                .isCloseTo(expected.get("totalSpotPnlUsd").asDouble(), within(EPSILON));
            assertThat(actual.totalCarryPnlUsd())
                .as(profileId + " totalCarryPnlUsd")
                .isCloseTo(expected.get("totalCarryPnlUsd").asDouble(), within(EPSILON));
            assertThat(actual.totalFrictionCostUsd())
                .as(profileId + " totalFrictionCostUsd")
                .isCloseTo(expected.get("totalFrictionCostUsd").asDouble(), within(EPSILON));
            assertEquals(expected.get("executedTradesCount").asInt(), actual.executedTradesCount(), profileId + " executedTradesCount");
            assertEquals(expected.get("inertiaSkippedCount").asInt(), actual.inertiaSkippedCount(), profileId + " inertiaSkippedCount");
            assertThat(actual.annualizedTurnover())
                .as(profileId + " annualizedTurnover")
                .isCloseTo(expected.get("annualizedTurnover").asDouble(), within(EPSILON));

            // Attribution identity: unrounded curve is exact to 1e-6; 2-decimal rounded summary within $0.02
            LedgerSnapshot lastSnap = result.equityCurve().getLast();
            if (lastSnap.equityUsd() > 0.0) {
                double curveDelta = lastSnap.equityUsd() - actual.initialEquityUsd();
                double curveAttributed = lastSnap.cumulativeSpotPnlUsd()
                    + lastSnap.cumulativeCarryPnlUsd()
                    - lastSnap.cumulativeFrictionCostUsd();
                assertThat(curveDelta)
                    .as(profileId + " unrounded curve attribution identity")
                    .isCloseTo(curveAttributed, within(1e-6));
            }
            double netEquityDelta = actual.finalEquityUsd() - actual.initialEquityUsd();
            double attributedPnl = actual.totalSpotPnlUsd() + actual.totalCarryPnlUsd() - actual.totalFrictionCostUsd();
            assertThat(netEquityDelta)
                .as(profileId + " summary attribution identity")
                .isCloseTo(attributedPnl, within(0.02));

            // Deterministic replay identity
            PipelineBacktestResult replay = runner.run(
                profileId,
                fixtureBars,
                profile.signalEngine(),
                profile.riskOverlay(),
                config
            );
            assertEquals(actual, replay.summary(), profileId + " must replay deterministically");
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {101L, 202L, 303L, 404L, 505L, 606L, 707L, 808L, 909L, 1010L, 2025L, 2026L})
    void causalPrefixInvarianceProvesZeroLookAheadBiasAcrossAllSignalEnginesAndRunner(long seed) {
        SplittableRandom rng = new SplittableRandom(seed);
        List<FxDailyBar> fullBars = randomWalkBars("USD/JPY", LocalDate.of(2022, 1, 3), 340, 130.0, rng);
        int cutoff = 275 + rng.nextInt(35); // strictly past 252-bar warmup

        List<FxDailyBar> prefixBars = new ArrayList<>(fullBars.subList(0, cutoff + 1));
        List<FxDailyBar> perturbedFutureBars = new ArrayList<>(fullBars);
        for (int i = cutoff + 1; i < perturbedFutureBars.size(); i++) {
            FxDailyBar orig = perturbedFutureBars.get(i);
            double multiplier = (i % 2 == 0) ? 3.5 : 0.25;
            perturbedFutureBars.set(i, new FxDailyBar(
                orig.pair(),
                orig.date(),
                orig.open() * multiplier,
                orig.high() * multiplier * 1.05,
                orig.low() * multiplier * 0.95,
                orig.close() * multiplier,
                orig.volume(),
                orig.basePolicyRatePct() + 6.0,
                orig.quotePolicyRatePct() - 4.0
            ));
        }

        BarSeries prefixSeries = FxMasterPipelineRunner.toBarSeries("USD/JPY", prefixBars);
        BarSeries perturbedSeries = FxMasterPipelineRunner.toBarSeries("USD/JPY", perturbedFutureBars);

        List<SignalEngine> engines = List.of(
            new CarverAqrSignalEngine(),
            new DonchianBreakoutSignalEngine(),
            new DruckenmillerRateImpulseSignalEngine()
        );
        for (SignalEngine engine : engines) {
            double signalOnPrefix = engine.computeSignal(prefixSeries, prefixBars, cutoff);
            double signalOnPerturbed = engine.computeSignal(perturbedSeries, perturbedFutureBars, cutoff);
            assertEquals(
                signalOnPrefix,
                signalOnPerturbed,
                0.0,
                () -> "Look-ahead bias detected for " + engine.id() + " seed=" + seed + " cutoff=" + cutoff
            );
            assertTrue(Double.isFinite(signalOnPrefix), () -> "Non-finite signal for " + engine.id());
        }

        // Full 5-stage runner prefix invariance: curve[0..cutoff-1] must be identical regardless of future bars
        MasterPipelineConfiguration factory = new MasterPipelineConfiguration();
        FxMasterPipelineRunner runner = factory.fxMasterPipelineRunner(
            factory.volatilityTargetRiskSizer(),
            factory.executionAndCarrySimulator()
        );
        PipelineConfig config = PipelineConfig.defaults();
        CarverAqrSignalEngine carver = new CarverAqrSignalEngine();

        PipelineBacktestResult prefixRun = runner.run(
            "prefix", Map.of("USD/JPY", prefixBars), carver, new DrawdownAndVolSpikeOverlay(), config
        );
        PipelineBacktestResult perturbedRun = runner.run(
            "perturbed", Map.of("USD/JPY", perturbedFutureBars), carver, new DrawdownAndVolSpikeOverlay(), config
        );

        assertEquals(cutoff, prefixRun.equityCurve().size());
        for (int i = 0; i < prefixRun.equityCurve().size(); i++) {
            LedgerSnapshot expectedSnap = prefixRun.equityCurve().get(i);
            LedgerSnapshot actualSnap = perturbedRun.equityCurve().get(i);
            assertEquals(expectedSnap.date(), actualSnap.date());
            assertEquals(expectedSnap.equityUsd(), actualSnap.equityUsd(), 0.0, "Equity leaked future data at step " + i);
            assertEquals(expectedSnap.dailySpotPnlUsd(), actualSnap.dailySpotPnlUsd(), 0.0);
            assertEquals(expectedSnap.dailyCarryPnlUsd(), actualSnap.dailyCarryPnlUsd(), 0.0);
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {11L, 22L, 33L, 44L, 55L, 66L, 77L, 88L})
    void numericalStabilityAndAttributionIdentityHoldAcrossRandomizedRegimes(long seed) {
        SplittableRandom rng = new SplittableRandom(seed);
        Map<String, List<FxDailyBar>> bars = Map.of(
            "EUR/USD", randomWalkBars("EUR/USD", LocalDate.of(2021, 1, 4), 340, 1.15, rng),
            "USD/JPY", randomWalkBars("USD/JPY", LocalDate.of(2021, 1, 4), 340, 110.0, rng)
        );
        assertPipelineInvariants(bars, "random-seed-" + seed);
    }

    @Test
    void numericalStabilityHoldsUnderAdversarialFlatZeroVolAndFlashCrashRegimes() {
        LocalDate start = LocalDate.of(2022, 1, 3);

        // Regime A: completely flat price series (zero realized volatility)
        List<FxDailyBar> flatBars = new ArrayList<>();
        LocalDate date = start;
        for (int i = 0; i < 320; i++) {
            date = nextWeekday(date);
            flatBars.add(new FxDailyBar("EUR/USD", date, 1.10, 1.10, 1.10, 1.10, 0.0, 3.0, 5.0));
            date = date.plusDays(1);
        }
        assertPipelineInvariants(Map.of("EUR/USD", flatBars), "adversarial-flat-zero-vol");

        // Regime B: sudden 40% flash crash followed by 2.2x spike
        List<FxDailyBar> shockBars = new ArrayList<>();
        date = start;
        double price = 140.0;
        for (int i = 0; i < 320; i++) {
            date = nextWeekday(date);
            if (i == 280) {
                price *= 0.60;
            } else if (i == 295) {
                price *= 2.20;
            } else {
                price *= (i % 2 == 0) ? 1.003 : 0.998;
            }
            shockBars.add(new FxDailyBar(
                "USD/JPY", date, price * 0.999, price * 1.01, price * 0.99, price, 0.0, 5.25, 0.10
            ));
            date = date.plusDays(1);
        }
        assertPipelineInvariants(Map.of("USD/JPY", shockBars), "adversarial-flash-crash-spike");
    }

    private void assertPipelineInvariants(Map<String, List<FxDailyBar>> bars, String label) {
        MasterPipelineConfiguration factory = new MasterPipelineConfiguration();
        FxMasterPipelineRunner runner = factory.fxMasterPipelineRunner(
            factory.volatilityTargetRiskSizer(),
            factory.executionAndCarrySimulator()
        );
        PipelineConfig config = PipelineConfig.defaults();

        for (MasterStrategyProfile profile : factory.masterStrategyProfiles().values()) {
            PipelineBacktestResult result = runner.run(
                label + ":" + profile.id(),
                bars,
                profile.signalEngine(),
                profile.riskOverlay(),
                config
            );
            PipelineSummary s = result.summary();
            assertTrue(Double.isFinite(s.finalEquityUsd()), label + " finalEquityUsd finite");
            assertTrue(Double.isFinite(s.totalReturnPct()), label + " totalReturnPct finite");
            assertTrue(Double.isFinite(s.netSharpeRatio()), label + " netSharpeRatio finite");
            assertTrue(Double.isFinite(s.spotOnlySharpeRatio()), label + " spotOnlySharpeRatio finite");
            assertTrue(Double.isFinite(s.maxDrawdownPct()), label + " maxDrawdownPct finite");
            assertTrue(Double.isFinite(s.annualizedVolPct()), label + " annualizedVolPct finite");
            assertTrue(Double.isFinite(s.annualizedTurnover()), label + " annualizedTurnover finite");
            assertTrue(s.maxDrawdownPct() <= 0.0 && s.maxDrawdownPct() >= -100.0, label + " drawdown within [-100, 0]");
            assertTrue(s.totalFrictionCostUsd() >= 0.0, label + " friction non-negative");
            assertTrue(s.executedTradesCount() >= 0, label + " executed trades non-negative");
            assertFalse(result.equityCurve().isEmpty(), label + " curve non-empty");

            for (LedgerSnapshot snap : result.equityCurve()) {
                assertTrue(Double.isFinite(snap.equityUsd()) && snap.equityUsd() >= 0.0);
                assertTrue(Double.isFinite(snap.grossLeverage()) && snap.grossLeverage() >= 0.0);
                assertTrue(Double.isFinite(snap.drawdownPct()) && snap.drawdownPct() <= 0.0);
            }

            LedgerSnapshot lastSnap = result.equityCurve().getLast();
            if (lastSnap.equityUsd() > 0.0) {
                double curveDelta = lastSnap.equityUsd() - s.initialEquityUsd();
                double curveAttributed = lastSnap.cumulativeSpotPnlUsd()
                    + lastSnap.cumulativeCarryPnlUsd()
                    - lastSnap.cumulativeFrictionCostUsd();
                assertThat(curveDelta)
                    .as(label + " unrounded curve attribution identity for " + profile.id())
                    .isCloseTo(curveAttributed, within(1e-6));

                double netDelta = s.finalEquityUsd() - s.initialEquityUsd();
                double attributed = s.totalSpotPnlUsd() + s.totalCarryPnlUsd() - s.totalFrictionCostUsd();
                assertThat(netDelta)
                    .as(label + " rounded summary attribution identity for " + profile.id())
                    .isCloseTo(attributed, within(0.02));
            }
        }
    }

    static Map<String, List<FxDailyBar>> canonicalMultiPairFixture() {
        LocalDate start = LocalDate.of(2022, 1, 3);
        int days = 380;
        Map<String, List<FxDailyBar>> map = new LinkedHashMap<>();
        map.put("EUR/USD", deterministicRegimeSeries("EUR/USD", start, days, 1.1300, -0.00025, 0.0045, 3.25, 4.75));
        map.put("USD/JPY", deterministicRegimeSeries("USD/JPY", start, days, 115.50, 0.00075, 0.0065, 4.75, 0.10));
        map.put("GOLD/USD", deterministicRegimeSeries("GOLD/USD", start, days, 1820.0, 0.00055, 0.0080, 0.0, 4.75));
        return map;
    }

    private static List<FxDailyBar> deterministicRegimeSeries(
        String pair,
        LocalDate start,
        int count,
        double initialPrice,
        double drift,
        double waveAmp,
        double baseRate,
        double quoteRate
    ) {
        List<FxDailyBar> bars = new ArrayList<>(count);
        LocalDate date = start;
        double price = initialPrice;
        for (int i = 0; i < count; i++) {
            date = nextWeekday(date);
            double cycle = Math.sin(i * 0.07) * waveAmp;
            double shock = (i >= 300 && i < 325) ? -0.0055 : 0.0;
            double ret = drift + cycle * 0.25 + shock;
            double open = price;
            double close = Math.max(initialPrice * 0.2, open * (1.0 + ret));
            double high = Math.max(open, close) * 1.0035;
            double low = Math.min(open, close) * 0.9965;
            double dynBase = baseRate + (i > 240 ? 0.50 : 0.0);
            bars.add(new FxDailyBar(pair, date, open, high, low, close, 1000.0 + i, dynBase, quoteRate));
            price = close;
            date = date.plusDays(1);
        }
        return bars;
    }

    private static List<FxDailyBar> randomWalkBars(
        String pair,
        LocalDate start,
        int count,
        double initialPrice,
        SplittableRandom rng
    ) {
        List<FxDailyBar> bars = new ArrayList<>(count);
        LocalDate date = start;
        double price = initialPrice;
        double baseRate = 2.0 + rng.nextDouble(3.5);
        double quoteRate = 0.25 + rng.nextDouble(4.5);
        for (int i = 0; i < count; i++) {
            date = nextWeekday(date);
            double ret = rng.nextGaussian() * 0.009 + 0.0002;
            ret = Math.max(-0.15, Math.min(0.15, ret));
            double open = price;
            double close = Math.max(initialPrice * 0.1, open * (1.0 + ret));
            double high = Math.max(open, close) * (1.0 + rng.nextDouble(0.006));
            double low = Math.min(open, close) * (1.0 - rng.nextDouble(0.006));
            if (i % 45 == 0 && i > 0) {
                baseRate = Math.max(0.0, Math.min(10.0, baseRate + (rng.nextDouble() - 0.5)));
            }
            bars.add(new FxDailyBar(pair, date, open, high, low, close, 500.0, baseRate, quoteRate));
            price = close;
            date = date.plusDays(1);
        }
        return bars;
    }

    private static LocalDate nextWeekday(LocalDate date) {
        LocalDate current = date;
        while (current.getDayOfWeek() == DayOfWeek.SATURDAY || current.getDayOfWeek() == DayOfWeek.SUNDAY) {
            current = current.plusDays(1);
        }
        return current;
    }
}
