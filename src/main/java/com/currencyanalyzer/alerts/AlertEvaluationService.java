package com.currencyanalyzer.alerts;

import com.currencyanalyzer.alerts.AlertMonitoringRepository.AlertEntry;
import com.currencyanalyzer.alerts.AlertMonitoringRepository.AlertPreference;
import com.currencyanalyzer.alerts.UserAlertRuleRepository.AlertRule;
import com.currencyanalyzer.alerts.UserAlertRuleRepository.UserAlertEntry;
import com.currencyanalyzer.auth.UserRepository;
import com.currencyanalyzer.marketdata.HistoricalPoint;
import com.currencyanalyzer.marketdata.LiveRate;
import com.currencyanalyzer.marketdata.MarketDataService;
import com.currencyanalyzer.marketdata.UserAlertNotice;
import com.currencyanalyzer.marketdata.UserAlertPush;
import com.currencyanalyzer.pubsub.AlertEventPublisher;
import com.currencyanalyzer.pubsub.AlertTriggeredEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class AlertEvaluationService {

    private static final Logger log = LoggerFactory.getLogger(AlertEvaluationService.class);
    private static final String TYPE_PERCENTAGE_CHANGE = "percentage_change";
    private static final String TYPE_PRICE_THRESHOLD = "price_threshold";
    private static final String TYPE_MA_CROSSOVER = "moving_average_crossover";
    private static final String TRIGGER_OUTSIDE_RANGE = "outside_range";
    private static final String STATUS_SKIPPED = "skipped";
    private static final long MIN_COOLDOWN_SECONDS = 60L;

    private final AlertMonitoringRepository repository;
    private final UserAlertRuleRepository userRuleRepository;
    private final AlertMonitoringService monitoringService;
    private final MarketDataService marketDataService;
    private final AlertEventPublisher eventPublisher;
    private final Clock clock;
    private final long alertCooldownSeconds;
    private final long evalCacheTtlMs;
    private final Object cacheLock = new Object();
    private final Set<String> warnedUnconfiguredPairs = ConcurrentHashMap.newKeySet();
    private CachedEvaluationState cachedState;
    private UserRepository userRepository;
    private UserAlertPush userAlertPush;

    @Autowired
    public AlertEvaluationService(
        AlertMonitoringRepository repository,
        UserAlertRuleRepository userRuleRepository,
        AlertMonitoringService monitoringService,
        MarketDataService marketDataService,
        AlertEventPublisher eventPublisher,
        Clock clock,
        @Value("${app.pubsub.alert-cooldown-seconds:3600}") long alertCooldownSeconds,
        @Value("${app.market.alert-eval-cache-ms:5000}") long evalCacheTtlMs
    ) {
        this.repository = repository;
        this.userRuleRepository = userRuleRepository;
        this.monitoringService = monitoringService;
        this.marketDataService = marketDataService;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
        this.alertCooldownSeconds = Math.max(MIN_COOLDOWN_SECONDS, alertCooldownSeconds);
        this.evalCacheTtlMs = Math.max(0L, evalCacheTtlMs);
    }

    AlertEvaluationService(
        AlertMonitoringRepository repository,
        UserAlertRuleRepository userRuleRepository,
        AlertMonitoringService monitoringService,
        MarketDataService marketDataService,
        AlertEventPublisher eventPublisher,
        Clock clock,
        long alertCooldownSeconds
    ) {
        this(
            repository,
            userRuleRepository,
            monitoringService,
            marketDataService,
            eventPublisher,
            clock,
            alertCooldownSeconds,
            0L
        );
    }

    @Autowired
    public void bindUserAlertDelivery(UserRepository userRepository, UserAlertPush userAlertPush) {
        this.userRepository = userRepository;
        this.userAlertPush = userAlertPush;
    }

    AlertEvaluationService(
        AlertMonitoringRepository repository,
        AlertMonitoringService monitoringService,
        MarketDataService marketDataService,
        AlertEventPublisher eventPublisher,
        Clock clock,
        long alertCooldownSeconds
    ) {
        this(repository, null, monitoringService, marketDataService, eventPublisher, clock, alertCooldownSeconds, 0L);
    }

    @EventListener
    public void onAlertConfigChanged(AlertConfigChangedEvent event) {
        invalidateCache();
    }

    void invalidateCache() {
        synchronized (cacheLock) {
            cachedState = null;
        }
    }

    public EvaluationSummary evaluateTick() {
        invalidateCache();
        CachedEvaluationState state = loadFreshState(clock.millis());
        if (!state.monitoringActive) {
            return new EvaluationSummary(STATUS_SKIPPED, "monitoring_disabled", 0, 0, List.of());
        }
        if (!Boolean.TRUE.equals(state.settings.get("enable_alerts"))) {
            return new EvaluationSummary(STATUS_SKIPPED, "alerts_disabled", 0, 0, List.of());
        }

        return evaluateLoaded(state, marketDataService.fetchLiveRates(), null);
    }

    /**
     * Evaluates rules for pairs that just changed. Does not fetch quotes.
     * Monitoring or alerts switched off skips the rules and leaves the rate push alone.
     */
    public EvaluationSummary evaluateChanged(Map<String, LiveRate> liveRates, Set<String> changedPairs) {
        if (changedPairs == null || changedPairs.isEmpty()) {
            return new EvaluationSummary(STATUS_SKIPPED, "no_changes", 0, 0, List.of());
        }
        CachedEvaluationState state = getEvaluationState();
        if (!state.monitoringActive) {
            return new EvaluationSummary(STATUS_SKIPPED, "monitoring_disabled", 0, 0, List.of());
        }
        if (!Boolean.TRUE.equals(state.settings.get("enable_alerts"))) {
            return new EvaluationSummary(STATUS_SKIPPED, "alerts_disabled", 0, 0, List.of());
        }
        if (userRuleRepository != null
            && state.totalRuleCount > 0
            && Collections.disjoint(state.armedPairs, changedPairs)) {
            return new EvaluationSummary("ok", null, 0, 0, List.of());
        }
        return evaluateLoaded(state, liveRates == null ? Map.of() : liveRates, changedPairs);
    }

    private CachedEvaluationState getEvaluationState() {
        long nowMillis = clock.millis();
        if (evalCacheTtlMs <= 0L) {
            return loadFreshState(nowMillis);
        }
        synchronized (cacheLock) {
            if (cachedState != null && nowMillis - cachedState.loadedAtMillis < evalCacheTtlMs) {
                return cachedState;
            }
        }
        CachedEvaluationState fresh = loadFreshState(nowMillis);
        synchronized (cacheLock) {
            cachedState = fresh;
            return fresh;
        }
    }

    private CachedEvaluationState loadFreshState(long nowMillis) {
        if (!monitoringService.isMonitoringActive()) {
            return new CachedEvaluationState(nowMillis, false, Map.of(), 0L, List.of(), Set.of());
        }
        Map<String, Object> settings = monitoringService.getSettings();
        if (!Boolean.TRUE.equals(settings.get("enable_alerts"))) {
            return new CachedEvaluationState(nowMillis, true, settings, 0L, List.of(), Set.of());
        }
        long totalRuleCount = userRuleRepository != null ? userRuleRepository.countAllRules() : 0L;
        if (totalRuleCount <= 0L) {
            return new CachedEvaluationState(nowMillis, true, settings, 0L, List.of(), Set.of());
        }
        List<AlertRule> armed = userRuleRepository.findAllArmedRules();
        Set<String> pairs = new LinkedHashSet<>();
        for (AlertRule rule : armed) {
            if (rule.pair() != null) {
                pairs.add(rule.pair());
            }
        }
        return new CachedEvaluationState(
            nowMillis,
            true,
            settings,
            totalRuleCount,
            new ArrayList<>(armed),
            Set.copyOf(pairs)
        );
    }

    private EvaluationSummary evaluateLoaded(
        CachedEvaluationState state,
        Map<String, LiveRate> liveRates,
        Set<String> onlyPairs
    ) {
        if (userRuleRepository != null && state.totalRuleCount > 0) {
            return evaluateUserRules(state.snapshotArmedRules(), liveRates, onlyPairs);
        }
        return evaluateLegacyPreferences(state.settings, liveRates, onlyPairs);
    }

    private EvaluationSummary evaluateLegacyPreferences(
        Map<String, Object> settings,
        Map<String, LiveRate> liveRates,
        Set<String> onlyPairs
    ) {
        double defaultThreshold = ((Number) settings.get("trend_threshold")).doubleValue();
        int defaultPeriod = ((Number) settings.get("detection_period")).intValue();

        int evaluated = 0;
        List<AlertEntry> triggered = new ArrayList<>();
        for (AlertPreference preference : monitoringService.getEffectivePreferences()) {
            if (onlyPairs != null && !onlyPairs.contains(preference.pair())) {
                continue;
            }
            if (!preference.enabled()) {
                continue;
            }
            LiveRate liveRate = liveRates.get(preference.pair());
            if (liveRate == null || liveRate.rate() <= 0) {
                continue;
            }
            evaluated++;
            evaluatePreference(preference, liveRate, defaultThreshold, defaultPeriod)
                .flatMap(match -> persistAndPublish(preference.pair(), preference.alertType(), match))
                .ifPresent(triggered::add);
        }

        if (onlyPairs == null) {
            log.info("Monitoring tick evaluated={} triggered={}", evaluated, triggered.size());
        } else {
            log.debug("Quote change evaluated={} triggered={}", evaluated, triggered.size());
        }
        return new EvaluationSummary("ok", null, evaluated, triggered.size(), List.copyOf(triggered));
    }

    private EvaluationSummary evaluateUserRules(
        List<AlertRule> armedRules,
        Map<String, LiveRate> liveRates,
        Set<String> onlyPairs
    ) {
        Instant now = clock.instant();
        int evaluated = 0;
        List<AlertEntry> triggered = new ArrayList<>();
        for (AlertRule rule : armedRules) {
            if (onlyPairs != null && !onlyPairs.contains(rule.pair())) {
                continue;
            }
            LiveRate liveRate = liveRates.get(rule.pair());
            if (liveRate == null || liveRate.rate() <= 0) {
                if (liveRate == null) {
                    warnIfUnconfiguredPair(rule.pair());
                }
                continue;
            }
            evaluated++;
            evaluateSingleUserRule(rule, liveRate, now).ifPresent(triggered::add);
        }

        if (onlyPairs == null) {
            log.info("Monitoring tick (v2 rules) evaluated={} triggered={}", evaluated, triggered.size());
        } else {
            log.debug("Quote change (v2 rules) evaluated={} triggered={}", evaluated, triggered.size());
        }
        return new EvaluationSummary("ok", null, evaluated, triggered.size(), List.copyOf(triggered));
    }

    private void warnIfUnconfiguredPair(String pair) {
        if (pair == null || marketDataService == null) {
            return;
        }
        List<String> configured = marketDataService.configuredPairs();
        if (configured != null && !configured.isEmpty() && !configured.contains(pair)
            && warnedUnconfiguredPairs.add(pair)) {
            log.warn("Armed alert rule targets unconfigured pair {} and will not trigger", pair);
        }
    }

    private Optional<AlertEntry> evaluateSingleUserRule(AlertRule rule, LiveRate liveRate, Instant now) {
        Optional<RuleMatch> matchOpt = matchUserRule(rule, liveRate);
        if (matchOpt.isEmpty()) {
            recordEvaluatedRate(rule, liveRate.rate(), now);
            return Optional.empty();
        }

        boolean claimed = claimUserRuleTrigger(rule, liveRate.rate(), now);
        if (!claimed) {
            recordEvaluatedRate(rule, liveRate.rate(), now);
            return Optional.empty();
        }
        invalidateCache();

        RuleMatch match = matchOpt.get();
        UserAlertEntry saved = userRuleRepository.insertUserAlert(
            rule.userId(),
            rule.id(),
            rule.nickname(),
            rule.pair(),
            round2(match.percentChange()),
            round4(match.oldRate()),
            round4(match.newRate()),
            now,
            rule.conditionType(),
            round4(match.triggerValue()),
            round4(match.thresholdValue())
        );

        try {
            eventPublisher.publish(AlertTriggeredEvent.from(saved, rule.notifyEmail()));
        } catch (RuntimeException exception) {
            log.warn("User alert {} saved for rule {} ({}) but Pub/Sub publish failed: {}",
                saved.id(), rule.id(), rule.pair(), exception.getMessage());
        }
        pushToOwner(rule, saved);

        return Optional.of(new AlertEntry(
            saved.id(),
            saved.pair(),
            saved.percentChange(),
            saved.oldRate(),
            saved.newRate(),
            saved.timestamp(),
            saved.emailSent(),
            saved.alertType(),
            saved.triggerValue(),
            saved.thresholdValue()
        ));
    }

    private void pushToOwner(AlertRule rule, UserAlertEntry saved) {
        if (userAlertPush == null || userRepository == null || saved == null || saved.pair() == null) {
            return;
        }
        try {
            userRepository.findById(rule.userId()).ifPresent(account -> {
                String username = account.username();
                if (username == null || username.isBlank()) {
                    return;
                }
                userAlertPush.pushToUsername(username, new UserAlertNotice(
                    saved.id(),
                    saved.pair(),
                    saved.alertType(),
                    saved.percentChange() == null ? 0 : saved.percentChange(),
                    saved.oldRate() == null ? 0 : saved.oldRate(),
                    saved.newRate() == null ? 0 : saved.newRate(),
                    saved.timestamp()
                ));
            });
        } catch (RuntimeException exception) {
            log.warn("User alert {} was saved but the socket push failed", saved.id());
        }
    }

    private boolean claimUserRuleTrigger(AlertRule rule, double currentRate, Instant now) {
        if (UserAlertRuleRepository.FREQ_ONCE.equals(rule.frequency())) {
            return userRuleRepository.claimOnceTrigger(rule.id(), currentRate, now);
        }
        Instant cutoff = now.minusSeconds(Math.max(MIN_COOLDOWN_SECONDS, rule.cooldownSeconds()));
        return userRuleRepository.claimRecurringTrigger(rule.id(), currentRate, now, cutoff);
    }

    private Optional<RuleMatch> matchUserRule(AlertRule rule, LiveRate liveRate) {
        return switch (rule.conditionType()) {
            case UserAlertRuleRepository.COND_CROSS_ABOVE -> evaluatePriceCrossing(rule, liveRate, true);
            case UserAlertRuleRepository.COND_CROSS_BELOW -> evaluatePriceCrossing(rule, liveRate, false);
            case UserAlertRuleRepository.COND_PCT_MOVE -> evaluateUserPercentMove(rule, liveRate);
            case UserAlertRuleRepository.COND_MA_CROSSOVER -> evaluateMaCrossover(
                rule.pair(), rule.maShortPeriod(), rule.maLongPeriod(), rule.signalType(), liveRate
            );
            default -> Optional.empty();
        };
    }

    private Optional<RuleMatch> evaluatePriceCrossing(AlertRule rule, LiveRate liveRate, boolean above) {
        Double target = rule.targetValue();
        Double previous = rule.lastEvaluatedRate();
        double current = liveRate.rate();
        if (target == null || target <= 0 || previous == null || previous <= 0) {
            return Optional.empty();
        }
        boolean crossed = above
            ? (previous < target && current >= target)
            : (previous > target && current <= target);
        if (!crossed) {
            return Optional.empty();
        }
        double pct = (current - previous) / previous * 100.0;
        return Optional.of(new RuleMatch(pct, previous, current, current, target));
    }

    private Optional<RuleMatch> evaluateUserPercentMove(AlertRule rule, LiveRate liveRate) {
        Double threshold = rule.targetValue();
        if (threshold == null || threshold <= 0) {
            return Optional.empty();
        }
        double current = liveRate.rate();
        double oldRate;
        if (rule.windowDays() <= 1) {
            oldRate = current - liveRate.change();
        } else {
            List<HistoricalPoint> history = marketDataService.fetchHistorical(rule.pair(), rule.windowDays());
            if (history.size() < 2) {
                return Optional.empty();
            }
            oldRate = history.getFirst().rate();
        }
        if (oldRate <= 0) {
            return Optional.empty();
        }
        double percentChange = (current - oldRate) / oldRate * 100.0;
        if (Math.abs(percentChange) < threshold) {
            return Optional.empty();
        }
        return Optional.of(new RuleMatch(percentChange, oldRate, current, Math.abs(percentChange), threshold));
    }

    private Optional<AlertEntry> persistAndPublish(String pair, String alertType, RuleMatch match) {
        Instant now = clock.instant();
        Instant cutoff = now.minusSeconds(alertCooldownSeconds);
        if (!repository.claimCooldownWindow(pair, now, cutoff)) {
            log.debug("Skipping alert for {} because cooldown window is still active", pair);
            return Optional.empty();
        }

        AlertEntry saved = repository.insertAlert(
            pair,
            round2(match.percentChange()),
            round4(match.oldRate()),
            round4(match.newRate()),
            now,
            alertType,
            round4(match.triggerValue()),
            round4(match.thresholdValue())
        );

        try {
            eventPublisher.publish(AlertTriggeredEvent.from(saved));
        } catch (RuntimeException exception) {
            log.warn("Alert {} saved for {} but Pub/Sub publish failed: {}", saved.id(), pair, exception.getMessage());
        }
        // Legacy rows have no user id, so they are not pushed on the socket.
        return Optional.of(saved);
    }

    private Optional<RuleMatch> evaluatePreference(
        AlertPreference preference,
        LiveRate liveRate,
        double defaultThreshold,
        int defaultPeriod
    ) {
        return switch (preference.alertType()) {
            case TYPE_PERCENTAGE_CHANGE -> evaluatePercentageChange(preference, liveRate, defaultThreshold, defaultPeriod);
            case TYPE_PRICE_THRESHOLD -> evaluatePriceThreshold(preference, liveRate);
            case TYPE_MA_CROSSOVER -> evaluateMovingAverageCrossover(preference, liveRate);
            default -> Optional.empty();
        };
    }

    private Optional<RuleMatch> evaluatePercentageChange(
        AlertPreference preference,
        LiveRate liveRate,
        double defaultThreshold,
        int defaultPeriod
    ) {
        double threshold = preference.customThreshold() != null ? preference.customThreshold() : defaultThreshold;
        int period = preference.customPeriod() != null ? preference.customPeriod() : defaultPeriod;
        double current = liveRate.rate();

        double oldRate;
        List<HistoricalPoint> history = List.of();
        if (period <= 1) {
            oldRate = current - liveRate.change();
        } else {
            history = marketDataService.fetchHistorical(preference.pair(), period);
            if (history.size() < 2) {
                return Optional.empty();
            }
            oldRate = history.getFirst().rate();
        }

        if (oldRate <= 0) {
            return Optional.empty();
        }

        double percentChange = (current - oldRate) / oldRate * 100.0;
        if (Math.abs(percentChange) < threshold) {
            return Optional.empty();
        }
        if (preference.enableTrendConsistency() && !isTrendConsistent(history, percentChange >= 0)) {
            return Optional.empty();
        }

        return Optional.of(new RuleMatch(percentChange, oldRate, current, Math.abs(percentChange), threshold));
    }

    private Optional<RuleMatch> evaluatePriceThreshold(AlertPreference preference, LiveRate liveRate) {
        double current = liveRate.rate();
        String triggerType = preference.triggerType() == null ? TRIGGER_OUTSIDE_RANGE : preference.triggerType();
        Double high = preference.priceHigh();
        Double low = preference.priceLow();

        boolean hitHigh = high != null && high > 0 && current >= high;
        boolean hitLow = low != null && low > 0 && current <= low;

        if (("above".equals(triggerType) || TRIGGER_OUTSIDE_RANGE.equals(triggerType)) && hitHigh) {
            double pct = (current - high) / high * 100.0;
            return Optional.of(new RuleMatch(pct, high, current, current, high));
        }
        if (("below".equals(triggerType) || TRIGGER_OUTSIDE_RANGE.equals(triggerType)) && hitLow) {
            double pct = (current - low) / low * 100.0;
            return Optional.of(new RuleMatch(pct, low, current, current, low));
        }
        return Optional.empty();
    }

    private Optional<RuleMatch> evaluateMovingAverageCrossover(AlertPreference preference, LiveRate liveRate) {
        return evaluateMaCrossover(
            preference.pair(),
            preference.maShortPeriod(),
            preference.maLongPeriod(),
            preference.signalType(),
            liveRate
        );
    }

    private Optional<RuleMatch> evaluateMaCrossover(
        String pair,
        int rawShortPeriod,
        int rawLongPeriod,
        String rawSignalType,
        LiveRate liveRate
    ) {
        int shortPeriod = Math.max(2, rawShortPeriod);
        int longPeriod = Math.max(shortPeriod + 1, rawLongPeriod);

        List<HistoricalPoint> history = marketDataService.fetchHistorical(pair, longPeriod + 5);
        List<Double> closes = new ArrayList<>(history.size() + 1);
        for (HistoricalPoint point : history) {
            if (point.rate() > 0) {
                closes.add(point.rate());
            }
        }
        if (closes.isEmpty() || Math.abs(closes.getLast() - liveRate.rate()) > 1e-9) {
            closes.add(liveRate.rate());
        }
        if (closes.size() < longPeriod + 1) {
            return Optional.empty();
        }

        int n = closes.size();
        double prevShort = trailingAverage(closes, n - 1, shortPeriod);
        double prevLong = trailingAverage(closes, n - 1, longPeriod);
        double currShort = trailingAverage(closes, n, shortPeriod);
        double currLong = trailingAverage(closes, n, longPeriod);

        boolean goldenCross = prevShort <= prevLong && currShort > currLong;
        boolean deathCross = prevShort >= prevLong && currShort < currLong;
        String signalType = rawSignalType == null ? "both" : rawSignalType;

        boolean matched = ("golden_cross".equals(signalType) && goldenCross)
            || ("death_cross".equals(signalType) && deathCross)
            || ("both".equals(signalType) && (goldenCross || deathCross));
        if (!matched) {
            return Optional.empty();
        }

        double pct = currLong > 0 ? (currShort - currLong) / currLong * 100.0 : 0.0;
        return Optional.of(new RuleMatch(pct, currLong, liveRate.rate(), currShort, currLong));
    }

    private static boolean isTrendConsistent(List<HistoricalPoint> history, boolean upward) {
        if (history.size() < 3) {
            return true;
        }
        int alignedSteps = 0;
        int totalSteps = 0;
        for (int index = 1; index < history.size(); index++) {
            double delta = history.get(index).rate() - history.get(index - 1).rate();
            if (Math.abs(delta) < 1e-12) {
                continue;
            }
            totalSteps++;
            if ((upward && delta > 0) || (!upward && delta < 0)) {
                alignedSteps++;
            }
        }
        return totalSteps == 0 || ((double) alignedSteps / totalSteps) >= 0.55;
    }

    private static double trailingAverage(List<Double> values, int exclusiveEnd, int window) {
        double sum = 0.0;
        for (int index = exclusiveEnd - window; index < exclusiveEnd; index++) {
            sum += values.get(index);
        }
        return sum / window;
    }

    private static double round4(double value) {
        return Math.round(value * 10_000.0) / 10_000.0;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private void recordEvaluatedRate(AlertRule rule, double rate, Instant now) {
        if (rule.lastEvaluatedRate() != null && Double.compare(rule.lastEvaluatedRate(), rate) == 0) {
            return;
        }
        userRuleRepository.updateLastEvaluatedRate(rule.id(), rate, now);
        synchronized (cacheLock) {
            if (cachedState != null) {
                cachedState.updateRuleRate(rule.id(), rate, now);
            }
        }
    }

    private static final class CachedEvaluationState {
        private final long loadedAtMillis;
        private final boolean monitoringActive;
        private final Map<String, Object> settings;
        private final long totalRuleCount;
        private final List<AlertRule> armedRules;
        private final Set<String> armedPairs;

        private CachedEvaluationState(
            long loadedAtMillis,
            boolean monitoringActive,
            Map<String, Object> settings,
            long totalRuleCount,
            List<AlertRule> armedRules,
            Set<String> armedPairs
        ) {
            this.loadedAtMillis = loadedAtMillis;
            this.monitoringActive = monitoringActive;
            this.settings = settings;
            this.totalRuleCount = totalRuleCount;
            this.armedRules = armedRules;
            this.armedPairs = armedPairs;
        }

        private synchronized List<AlertRule> snapshotArmedRules() {
            return List.copyOf(armedRules);
        }

        private synchronized void updateRuleRate(UUID ruleId, double rate, Instant now) {
            for (int index = 0; index < armedRules.size(); index++) {
                AlertRule existing = armedRules.get(index);
                if (existing.id().equals(ruleId)) {
                    armedRules.set(index, new AlertRule(
                        existing.id(),
                        existing.userId(),
                        existing.pair(),
                        existing.nickname(),
                        existing.conditionType(),
                        existing.targetValue(),
                        existing.windowDays(),
                        existing.maShortPeriod(),
                        existing.maLongPeriod(),
                        existing.signalType(),
                        existing.frequency(),
                        existing.cooldownSeconds(),
                        existing.notifyEmail(),
                        existing.status(),
                        rate,
                        existing.lastTriggeredAt(),
                        existing.createdAt(),
                        now
                    ));
                    return;
                }
            }
        }
    }

    private record RuleMatch(
        double percentChange,
        double oldRate,
        double newRate,
        double triggerValue,
        double thresholdValue
    ) {
    }

    public record EvaluationSummary(
        String status,
        String reason,
        int evaluated,
        int triggered,
        List<AlertEntry> alerts
    ) {
    }
}
