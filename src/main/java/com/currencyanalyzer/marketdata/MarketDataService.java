package com.currencyanalyzer.marketdata;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class MarketDataService {

    private static final Logger log = LoggerFactory.getLogger(MarketDataService.class);
    private static final int MAX_HISTORY_DAYS = 3650;
    private static final int HISTORICAL_CACHE_MAX_ENTRIES = 200;
    private static final long DEFAULT_HISTORICAL_CACHE_TTL_SECONDS = 300;
    private static final long DEFAULT_FX_BASELINE_REFRESH_MS = 3_600_000L;
    private static final long DEFAULT_YAHOO_RATE_LIMIT_COOLDOWN_MS = 60_000L;
    private static final LiveRatePublisher NO_OP_PUBLISHER = (generation, snapshot) -> {
    };

    private static final Map<String, String> COMMODITY_SYMBOLS = Map.ofEntries(
        Map.entry("GOLD/USD", "GC=F"),
        Map.entry("SILVER/USD", "SI=F"),
        Map.entry("COPPER/USD", "HG=F"),
        Map.entry("WHEAT/USD", "ZW=F"),
        Map.entry("SOYBEAN/USD", "ZS=F"),
        Map.entry("CORN/USD", "ZC=F"),
        Map.entry("WTI/USD", "CL=F"),
        Map.entry("BRENT/USD", "BZ=F"),
        Map.entry("NDX/USD", "^NDX"),
        Map.entry("SPX/USD", "^GSPC")
    );

    private final YahooFinanceClient yahooClient;
    private final FrankfurterFxClient frankfurterClient;
    private final Clock clock;
    private final List<String> configuredPairs;
    private final LiveRateCache liveRateCache;
    private final Cache<HistoricalKey, List<HistoricalPoint>> historicalCache;
    private final Cache<HistoricalKey, List<OhlcBar>> ohlcCache;
    private final LiveRatePublisher liveRatePublisher;
    private final LiveQuoteBook quoteBook = new LiveQuoteBook();
    private final Object publishMonitor = new Object();
    private final AtomicLong publishedGeneration = new AtomicLong();
    private final AtomicBoolean fxStreamActive = new AtomicBoolean();
    private final long fxBaselineRefreshMs;
    private final AtomicReference<Instant> lastFxBaselineRefresh;
    private ApplicationEventPublisher eventPublisher;

    @Autowired
    public MarketDataService(
        RestClient.Builder restClientBuilder,
        Clock clock,
        @Value("${app.market.pairs:}") String pairs,
        @Value("${app.market.live-cache-ttl-seconds:60}") long liveCacheTtlSeconds,
        @Value("${app.market.historical-cache-ttl-seconds:300}") long historicalCacheTtlSeconds,
        @Value("${app.market.fx-baseline-refresh-ms:3600000}") long fxBaselineRefreshMs,
        @Value("${app.market.yahoo-rate-limit-cooldown-ms:60000}") long yahooRateLimitCooldownMs,
        LiveRatePublisher liveRatePublisher
    ) {
        this(
            MarketHttpClient.buildRestClient(restClientBuilder),
            clock,
            parseConfiguredPairs(pairs),
            new LiveRateCache(Duration.ofSeconds(liveCacheTtlSeconds), Ticker.systemTicker()),
            buildHistoricalCache(historicalCacheTtlSeconds),
            buildOhlcCache(historicalCacheTtlSeconds),
            liveRatePublisher,
            fxBaselineRefreshMs,
            yahooRateLimitCooldownMs
        );
    }

    MarketDataService(
        RestClient.Builder restClientBuilder,
        Clock clock,
        String pairs,
        long liveCacheTtlSeconds,
        long historicalCacheTtlSeconds,
        LiveRatePublisher liveRatePublisher
    ) {
        this(
            restClientBuilder,
            clock,
            pairs,
            liveCacheTtlSeconds,
            historicalCacheTtlSeconds,
            DEFAULT_FX_BASELINE_REFRESH_MS,
            DEFAULT_YAHOO_RATE_LIMIT_COOLDOWN_MS,
            liveRatePublisher
        );
    }

    MarketDataService(
        RestClient.Builder restClientBuilder,
        Clock clock,
        String pairs,
        long liveCacheTtlSeconds,
        long historicalCacheTtlSeconds,
        long fxBaselineRefreshMs,
        LiveRatePublisher liveRatePublisher
    ) {
        this(
            restClientBuilder,
            clock,
            pairs,
            liveCacheTtlSeconds,
            historicalCacheTtlSeconds,
            fxBaselineRefreshMs,
            DEFAULT_YAHOO_RATE_LIMIT_COOLDOWN_MS,
            liveRatePublisher
        );
    }

    MarketDataService(
        RestClient restClient,
        Clock clock,
        List<String> configuredPairs,
        LiveRateCache liveRateCache
    ) {
        this(restClient, clock, configuredPairs, liveRateCache, NO_OP_PUBLISHER);
    }

    MarketDataService(
        RestClient restClient,
        Clock clock,
        List<String> configuredPairs,
        LiveRateCache liveRateCache,
        LiveRatePublisher liveRatePublisher
    ) {
        this(
            restClient,
            clock,
            configuredPairs,
            liveRateCache,
            buildHistoricalCache(DEFAULT_HISTORICAL_CACHE_TTL_SECONDS),
            buildOhlcCache(DEFAULT_HISTORICAL_CACHE_TTL_SECONDS),
            liveRatePublisher
        );
    }

    MarketDataService(
        RestClient restClient,
        Clock clock,
        List<String> configuredPairs,
        LiveRateCache liveRateCache,
        Cache<HistoricalKey, List<HistoricalPoint>> historicalCache
    ) {
        this(
            restClient,
            clock,
            configuredPairs,
            liveRateCache,
            historicalCache,
            buildOhlcCache(DEFAULT_HISTORICAL_CACHE_TTL_SECONDS),
            NO_OP_PUBLISHER
        );
    }

    MarketDataService(
        RestClient restClient,
        Clock clock,
        List<String> configuredPairs,
        LiveRateCache liveRateCache,
        Cache<HistoricalKey, List<HistoricalPoint>> historicalCache,
        Cache<HistoricalKey, List<OhlcBar>> ohlcCache
    ) {
        this(
            restClient,
            clock,
            configuredPairs,
            liveRateCache,
            historicalCache,
            ohlcCache,
            NO_OP_PUBLISHER
        );
    }

    MarketDataService(
        RestClient restClient,
        Clock clock,
        List<String> configuredPairs,
        LiveRateCache liveRateCache,
        Cache<HistoricalKey, List<HistoricalPoint>> historicalCache,
        Cache<HistoricalKey, List<OhlcBar>> ohlcCache,
        LiveRatePublisher liveRatePublisher
    ) {
        this(
            restClient,
            clock,
            configuredPairs,
            liveRateCache,
            historicalCache,
            ohlcCache,
            liveRatePublisher,
            DEFAULT_FX_BASELINE_REFRESH_MS
        );
    }

    MarketDataService(
        RestClient restClient,
        Clock clock,
        List<String> configuredPairs,
        LiveRateCache liveRateCache,
        Cache<HistoricalKey, List<HistoricalPoint>> historicalCache,
        Cache<HistoricalKey, List<OhlcBar>> ohlcCache,
        LiveRatePublisher liveRatePublisher,
        long fxBaselineRefreshMs
    ) {
        this(
            restClient,
            clock,
            configuredPairs,
            liveRateCache,
            historicalCache,
            ohlcCache,
            liveRatePublisher,
            fxBaselineRefreshMs,
            DEFAULT_YAHOO_RATE_LIMIT_COOLDOWN_MS
        );
    }

    MarketDataService(
        RestClient restClient,
        Clock clock,
        List<String> configuredPairs,
        LiveRateCache liveRateCache,
        Cache<HistoricalKey, List<HistoricalPoint>> historicalCache,
        Cache<HistoricalKey, List<OhlcBar>> ohlcCache,
        LiveRatePublisher liveRatePublisher,
        long fxBaselineRefreshMs,
        long yahooRateLimitCooldownMs
    ) {
        MarketHttpClient httpClient = new MarketHttpClient(restClient);
        this.yahooClient = new YahooFinanceClient(httpClient, clock, yahooRateLimitCooldownMs);
        this.frankfurterClient = new FrankfurterFxClient(httpClient, clock);
        this.clock = clock;
        this.configuredPairs = configuredPairs.stream()
            .map(MarketDataService::normalizePair)
            .toList();
        this.liveRateCache = liveRateCache;
        this.historicalCache = historicalCache;
        this.ohlcCache = ohlcCache;
        this.liveRatePublisher = liveRatePublisher == null ? NO_OP_PUBLISHER : liveRatePublisher;
        this.fxBaselineRefreshMs = Math.max(0L, fxBaselineRefreshMs);
        this.lastFxBaselineRefresh = new AtomicReference<>(clock.instant());
    }

    @Autowired
    public void bindEventPublisher(ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    @Autowired(required = false)
    void bindMetrics(MarketDataMetrics metrics) {
        yahooClient.bindMetrics(metrics);
    }

    boolean isYahooRateLimited() {
        return yahooClient.isRateLimited();
    }

    public void setFxStreamActive(boolean active) {
        fxStreamActive.set(active);
        liveRatePublisher.updateStreamSource(active);
    }

    public boolean isFxStreamActive() {
        return fxStreamActive.get();
    }

    /**
     * Applies one streamed mid. The rate column becomes that mid. change and changePercent
     * stay the day move against the stored previous close, or zero until a close exists.
     * An unchanged rounded quote is not published.
     */
    public void ingestStreamedMid(String pair, double mid) {
        if (pair == null || pair.isBlank() || !Double.isFinite(mid) || mid <= 0) {
            return;
        }
        String normalized = normalizePair(pair);
        if (!configuredPairs.contains(normalized)) {
            return;
        }
        Published published;
        synchronized (publishMonitor) {
            published = captureLocked(quoteBook.applyMid(normalized, mid));
        }
        if (published != null) {
            deliver(published.generation(), published.snapshot(), published.changedPairs());
        }
    }

    /**
     * Yahoo refresh for pairs Tiingo does not stream, plus FX when the stream is down.
     * A poll that finishes after the stream reconnects does not overwrite streamed mids.
     */
    public void refreshPolledQuotes(boolean includeFx) {
        Map<String, LiveRate> loaded = new LinkedHashMap<>(fetchCommodityRates());
        boolean streamActive = fxStreamActive.get();
        boolean fallbackFx = includeFx && !streamActive;
        boolean refreshBaseline = streamActive && isFxBaselineDue();
        if (fallbackFx || refreshBaseline) {
            loaded.putAll(fetchFxRates());
            lastFxBaselineRefresh.set(clock.instant());
        }
        Published published;
        synchronized (publishMonitor) {
            boolean overwriteFx = includeFx && !fxStreamActive.get();
            published = captureLocked(quoteBook.applyPolled(loaded, overwriteFx));
        }
        if (published != null) {
            deliver(published.generation(), published.snapshot(), published.changedPairs());
        }
    }

    private boolean isFxBaselineDue() {
        if (fxBaselineRefreshMs <= 0L) {
            return false;
        }
        Instant last = lastFxBaselineRefresh.get();
        return last == null || !clock.instant().isBefore(last.plusMillis(fxBaselineRefreshMs));
    }

    private static Cache<HistoricalKey, List<HistoricalPoint>> buildHistoricalCache(long ttlSeconds) {
        return Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(Math.max(1, ttlSeconds)))
            .maximumSize(HISTORICAL_CACHE_MAX_ENTRIES)
            .build();
    }

    private static Cache<HistoricalKey, List<OhlcBar>> buildOhlcCache(long ttlSeconds) {
        return Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(Math.max(1, ttlSeconds)))
            .maximumSize(HISTORICAL_CACHE_MAX_ENTRIES)
            .build();
    }

    public List<String> configuredPairs() {
        return configuredPairs;
    }

    public Map<String, LiveRate> fetchLiveRates() {
        Map<String, LiveRate> cached = liveRateCache.get(this::loadLiveRates, this::publishFreshSnapshot);
        return overlayBook(cached);
    }

    private Map<String, LiveRate> overlayBook(Map<String, LiveRate> cached) {
        Map<String, LiveRate> book = quoteBook.snapshot();
        if (book.isEmpty()) {
            return cached == null ? Map.of() : cached;
        }
        Map<String, LiveRate> merged = new LinkedHashMap<>();
        if (cached != null) {
            merged.putAll(cached);
        }
        merged.putAll(book);
        Map<String, LiveRate> ordered = new LinkedHashMap<>();
        for (String pair : configuredPairs) {
            LiveRate rate = merged.get(pair);
            if (rate != null) {
                ordered.put(pair, rate);
            }
        }
        return ordered.isEmpty() ? Map.copyOf(merged) : Map.copyOf(ordered);
    }

    private void publishFreshSnapshot(long cacheGeneration, Map<String, LiveRate> snapshot) {
        boolean overwriteFx = !fxStreamActive.get();
        Published published;
        synchronized (publishMonitor) {
            Set<String> changed = quoteBook.applyPolled(snapshot, overwriteFx);
            if (changed.isEmpty()) {
                return;
            }
            long generation = publishedGeneration.updateAndGet(current -> Math.max(current + 1, cacheGeneration));
            published = new Published(generation, quoteBook.snapshot(), changed);
        }
        deliver(published.generation(), published.snapshot(), published.changedPairs());
    }

    private Published captureLocked(Set<String> changed) {
        if (changed == null || changed.isEmpty()) {
            return null;
        }
        return new Published(publishedGeneration.incrementAndGet(), quoteBook.snapshot(), changed);
    }

    private record Published(long generation, Map<String, LiveRate> snapshot, Set<String> changedPairs) {
    }

    private void deliver(long generation, Map<String, LiveRate> snapshot, Set<String> changedPairs) {
        try {
            liveRatePublisher.publishFresh(generation, snapshot);
        } catch (RuntimeException exception) {
            log.warn("Live rates were stored but the socket push failed: {}", exception.toString());
        }
        ApplicationEventPublisher publisher = eventPublisher;
        if (publisher == null || snapshot == null || snapshot.isEmpty() || changedPairs == null || changedPairs.isEmpty()) {
            return;
        }
        try {
            publisher.publishEvent(new LiveQuotesUpdated(generation, snapshot, changedPairs));
        } catch (RuntimeException exception) {
            log.warn("Quote update was pushed but alert scheduling failed: {}", exception.toString());
        }
    }

    private Map<String, LiveRate> loadLiveRates() {
        Map<String, LiveRate> rates = new LinkedHashMap<>();
        rates.putAll(fetchCommodityRates());
        rates.putAll(fetchFxRates());
        lastFxBaselineRefresh.set(clock.instant());

        Map<String, LiveRate> ordered = new LinkedHashMap<>();
        for (String pair : configuredPairs) {
            LiveRate rate = rates.get(pair);
            if (rate != null) {
                ordered.put(pair, rate);
            }
        }
        return ordered;
    }

    static InetSocketAddress resolveProxyAddress() {
        return MarketHttpClient.resolveProxyAddress();
    }

    static InetSocketAddress parseProxyAddress(String proxyUrl) {
        return MarketHttpClient.parseProxyAddress(proxyUrl);
    }

    public List<HistoricalPoint> fetchHistorical(String requestedPair, int requestedDays) {
        String pair = normalizePair(requestedPair);
        validatePair(pair);
        if (requestedDays < 1 || requestedDays > MAX_HISTORY_DAYS) {
            throw new IllegalArgumentException("days must be between 1 and " + MAX_HISTORY_DAYS);
        }

        HistoricalKey cacheKey = new HistoricalKey(pair, requestedDays);
        List<HistoricalPoint> cached = historicalCache.getIfPresent(cacheKey);
        if (cached != null) {
            return cached;
        }

        List<HistoricalPoint> loaded = List.copyOf(loadHistorical(pair, requestedDays));
        if (!loaded.isEmpty()) {
            historicalCache.put(cacheKey, loaded);
        }
        return loaded;
    }

    public List<OhlcBar> fetchHistoricalOhlc(String requestedPair, int requestedDays) {
        String pair = normalizePair(requestedPair);
        validatePair(pair);
        if (requestedDays < 1 || requestedDays > MAX_HISTORY_DAYS) {
            throw new IllegalArgumentException("days must be between 1 and " + MAX_HISTORY_DAYS);
        }

        HistoricalKey cacheKey = new HistoricalKey(pair, requestedDays);
        List<OhlcBar> cached = ohlcCache.getIfPresent(cacheKey);
        if (cached != null) {
            return cached;
        }

        List<OhlcBar> loaded = List.copyOf(loadHistoricalOhlc(pair, requestedDays));
        if (!loaded.isEmpty()) {
            ohlcCache.put(cacheKey, loaded);
        }
        return loaded;
    }

    private List<HistoricalPoint> loadHistorical(String pair, int requestedDays) {
        return loadHistoricalOhlc(pair, requestedDays).stream()
            .map(bar -> new HistoricalPoint(bar.date(), bar.close()))
            .toList();
    }

    private List<OhlcBar> loadHistoricalOhlc(String pair, int requestedDays) {
        String commoditySymbol = COMMODITY_SYMBOLS.get(pair);
        if (commoditySymbol != null) {
            return trimOhlcToRecent(yahooClient.fetchOhlcHistory(commoditySymbol, requestedDays), requestedDays);
        }

        String[] parts = pair.split("/");
        List<OhlcBar> bars = yahooClient.fetchOhlcHistory(parts[0] + parts[1] + "=X", requestedDays);
        if (bars.isEmpty()) {
            bars = frankfurterClient.fetchHistory(parts[0], parts[1], requestedDays).stream()
                .map(point -> new OhlcBar(
                    point.date(), point.rate(), point.rate(), point.rate(), point.rate(), 0.0
                ))
                .toList();
        }
        return trimOhlcToRecent(bars, requestedDays);
    }

    private Map<String, LiveRate> fetchCommodityRates() {
        Map<String, String> symbols = new LinkedHashMap<>();
        for (String pair : configuredPairs) {
            String symbol = COMMODITY_SYMBOLS.get(pair);
            if (symbol != null) {
                symbols.put(pair, symbol);
            }
        }
        return yahooClient.fetchLiveRatesBySymbol(symbols);
    }

    private Map<String, LiveRate> fetchFxRates() {
        List<String> fxPairs = configuredPairs.stream()
            .filter(pair -> !COMMODITY_SYMBOLS.containsKey(pair))
            .toList();
        if (fxPairs.isEmpty()) {
            return Map.of();
        }

        Map<String, String> yahooSymbols = new LinkedHashMap<>();
        for (String pair : fxPairs) {
            yahooSymbols.put(pair, pair.replace("/", "") + "=X");
        }
        Map<String, LiveRate> rates = new LinkedHashMap<>(yahooClient.fetchLiveRatesBySymbol(yahooSymbols));
        List<String> missingPairs = fxPairs.stream()
            .filter(pair -> !rates.containsKey(pair))
            .toList();
        if (!missingPairs.isEmpty()) {
            rates.putAll(frankfurterClient.fetchLiveRates(missingPairs));
        }
        return rates;
    }

    private static String normalizePair(String pair) {
        if (pair == null) {
            throw new IllegalArgumentException("pair is required");
        }
        return pair.trim().toUpperCase(Locale.ROOT);
    }

    private static void validatePair(String pair) {
        if (COMMODITY_SYMBOLS.containsKey(pair)) {
            return;
        }
        String[] parts = pair.split("/", -1);
        if (parts.length != 2 || !parts[0].matches("[A-Z]{3}") || !parts[1].matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("Invalid currency pair: " + pair);
        }
    }

    private static List<String> parseConfiguredPairs(String pairs) {
        String defaultPairs = String.join(",",
            "EUR/USD", "GBP/USD", "USD/JPY", "USD/CHF", "AUD/USD", "USD/CAD", "NZD/USD", "USD/CNY",
            "GOLD/USD", "SILVER/USD", "COPPER/USD",
            "WTI/USD", "BRENT/USD", "NDX/USD", "SPX/USD"
        );
        String value = pairs == null || pairs.isBlank() ? defaultPairs : pairs;
        return java.util.Arrays.stream(value.split(","))
            .map(String::trim)
            .filter(candidate -> !candidate.isEmpty())
            .map(MarketDataService::normalizePair)
            .distinct()
            .toList();
    }

    private static List<OhlcBar> trimOhlcToRecent(List<OhlcBar> bars, int days) {
        List<OhlcBar> sorted = bars.stream()
            .sorted(Comparator.comparing(OhlcBar::date))
            .toList();
        int fromIndex = Math.max(0, sorted.size() - days);
        return sorted.subList(fromIndex, sorted.size());
    }

    record HistoricalKey(String pair, int days) {
    }
}
