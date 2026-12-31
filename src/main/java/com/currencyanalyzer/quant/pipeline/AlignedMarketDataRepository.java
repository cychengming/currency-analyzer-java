package com.currencyanalyzer.quant.pipeline;

import com.currencyanalyzer.marketdata.OhlcBar;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Stage 1 persistence store for NY 5:00 PM aligned daily OHLC bars,
 * point-in-time central-bank policy rates, and persisted Master Arena runs.
 */
@Repository
public class AlignedMarketDataRepository {

    private static final int JDBC_BATCH_SIZE = 500;
    private static final String POLICY_RATE_CACHE_KEY = "default";
    private static final Duration POLICY_RATE_CACHE_TTL = Duration.ofMinutes(5);
    private static final String UPDATE_OHLC_SQL = """
            UPDATE ohlc_history
            SET open_price = ?, high_price = ?, low_price = ?, close_price = ?,
                volume = ?, source = ?, fetched_at = ?
            WHERE pair = ? AND bar_date = ?
            """;
    private static final String INSERT_OHLC_SQL = """
            INSERT INTO ohlc_history (
                pair, bar_date, open_price, high_price, low_price, close_price,
                volume, source, fetched_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;
    private static final String UPDATE_POLICY_RATE_SQL = """
            UPDATE policy_rate_history
            SET annual_rate_pct = ?, source = ?, fetched_at = ?
            WHERE currency = ? AND effective_date = ?
            """;
    private static final String INSERT_POLICY_RATE_SQL = """
            INSERT INTO policy_rate_history (
                currency, effective_date, annual_rate_pct, source, fetched_at
            ) VALUES (?, ?, ?, ?, ?)
            """;

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedParameterJdbcTemplate;
    private final Cache<String, PolicyRateResolver> policyRateResolverCache;

    @Autowired
    public AlignedMarketDataRepository(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, POLICY_RATE_CACHE_TTL, Ticker.systemTicker());
    }

    AlignedMarketDataRepository(JdbcTemplate jdbcTemplate, Duration policyRateCacheTtl, Ticker ticker) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedParameterJdbcTemplate = new NamedParameterJdbcTemplate(jdbcTemplate);
        this.policyRateResolverCache = Caffeine.newBuilder()
            .maximumSize(1)
            .expireAfterWrite(policyRateCacheTtl)
            .ticker(ticker)
            .build();
    }

    @Transactional
    public int upsertOhlcBars(String pair, String source, List<OhlcBar> bars, Instant fetchedAt) {
        if (pair == null || pair.isBlank() || bars == null || bars.isEmpty()) {
            return 0;
        }
        String normalizedPair = pair.strip().toUpperCase(Locale.ROOT);
        String resolvedSource = (source == null || source.isBlank()) ? "YAHOO" : source.strip();
        OffsetDateTime timestamp = OffsetDateTime.ofInstant(fetchedAt, ZoneOffset.UTC);
        Map<LocalDate, OhlcBar> validBars = new LinkedHashMap<>();
        LocalDate minDate = null;
        LocalDate maxDate = null;

        for (OhlcBar bar : bars) {
            if (bar == null || bar.date() == null || !isValidBar(bar)) {
                continue;
            }
            LocalDate barDate = LocalDate.parse(bar.date().strip());
            validBars.put(barDate, bar);
            if (minDate == null || barDate.isBefore(minDate)) {
                minDate = barDate;
            }
            if (maxDate == null || barDate.isAfter(maxDate)) {
                maxDate = barDate;
            }
        }
        if (validBars.isEmpty()) {
            return 0;
        }

        Set<LocalDate> existingDates = new HashSet<>(jdbcTemplate.query(
            """
            SELECT bar_date
            FROM ohlc_history
            WHERE pair = ? AND bar_date >= ? AND bar_date <= ?
            """,
            (rs, rowNum) -> rs.getDate("bar_date").toLocalDate(),
            normalizedPair,
            Date.valueOf(minDate),
            Date.valueOf(maxDate)
        ));

        List<Object[]> updateBatch = new ArrayList<>();
        List<Object[]> insertBatch = new ArrayList<>();
        for (Map.Entry<LocalDate, OhlcBar> entry : validBars.entrySet()) {
            LocalDate barDate = entry.getKey();
            OhlcBar bar = entry.getValue();
            Date sqlDate = Date.valueOf(barDate);
            if (existingDates.contains(barDate)) {
                updateBatch.add(new Object[] {
                    bar.open(), bar.high(), bar.low(), bar.close(), bar.volume(),
                    resolvedSource, timestamp, normalizedPair, sqlDate
                });
            } else {
                insertBatch.add(new Object[] {
                    normalizedPair, sqlDate, bar.open(), bar.high(), bar.low(), bar.close(),
                    bar.volume(), resolvedSource, timestamp
                });
            }
        }
        executeBatch(UPDATE_OHLC_SQL, updateBatch);
        executeBatch(INSERT_OHLC_SQL, insertBatch);
        return validBars.size();
    }

    @Transactional
    public int upsertPolicyRates(List<PolicyRateEntry> entries, Instant fetchedAt) {
        if (entries == null || entries.isEmpty()) {
            return 0;
        }
        OffsetDateTime timestamp = OffsetDateTime.ofInstant(fetchedAt, ZoneOffset.UTC);
        Map<PolicyRateKey, NormalizedPolicyRate> validEntries = new LinkedHashMap<>();
        Set<String> currencies = new LinkedHashSet<>();

        for (PolicyRateEntry entry : entries) {
            if (entry == null || entry.currency() == null || entry.effectiveDate() == null
                || !Double.isFinite(entry.annualRatePct())) {
                continue;
            }
            String currency = entry.currency().strip().toUpperCase(Locale.ROOT);
            String source = (entry.source() == null || entry.source().isBlank()) ? "MANUAL" : entry.source().strip();
            PolicyRateKey key = new PolicyRateKey(currency, entry.effectiveDate());
            validEntries.put(key, new NormalizedPolicyRate(currency, entry.effectiveDate(), entry.annualRatePct(), source));
            currencies.add(currency);
        }
        if (validEntries.isEmpty()) {
            return 0;
        }

        Set<PolicyRateKey> existingKeys = new HashSet<>(namedParameterJdbcTemplate.query(
            """
            SELECT currency, effective_date
            FROM policy_rate_history
            WHERE currency IN (:currencies)
            """,
            new MapSqlParameterSource("currencies", List.copyOf(currencies)),
            (rs, rowNum) -> new PolicyRateKey(
                rs.getString("currency").strip().toUpperCase(Locale.ROOT),
                rs.getDate("effective_date").toLocalDate()
            )
        ));

        List<Object[]> updateBatch = new ArrayList<>();
        List<Object[]> insertBatch = new ArrayList<>();
        for (Map.Entry<PolicyRateKey, NormalizedPolicyRate> entry : validEntries.entrySet()) {
            NormalizedPolicyRate rate = entry.getValue();
            Date sqlDate = Date.valueOf(rate.effectiveDate());
            if (existingKeys.contains(entry.getKey())) {
                updateBatch.add(new Object[] {
                    rate.annualRatePct(), rate.source(), timestamp, rate.currency(), sqlDate
                });
            } else {
                insertBatch.add(new Object[] {
                    rate.currency(), sqlDate, rate.annualRatePct(), rate.source(), timestamp
                });
            }
        }
        executeBatch(UPDATE_POLICY_RATE_SQL, updateBatch);
        executeBatch(INSERT_POLICY_RATE_SQL, insertBatch);
        policyRateResolverCache.invalidateAll();
        return validEntries.size();
    }

    @Transactional
    public int seedClasspathPolicyRatesIfEmpty(Clock clock) {
        Long existingCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM policy_rate_history", Long.class);
        if (existingCount != null && existingCount > 0) {
            return 0;
        }
        return upsertPolicyRates(PolicyRateResolver.loadClasspathSeed(), clock.instant());
    }

    public List<PolicyRateEntry> findAllPolicyRates() {
        return jdbcTemplate.query("""
                SELECT currency, effective_date, annual_rate_pct, source
                FROM policy_rate_history
                ORDER BY currency ASC, effective_date ASC
                """,
            (rs, rowNum) -> new PolicyRateEntry(
                rs.getString("currency"),
                rs.getDate("effective_date").toLocalDate(),
                rs.getDouble("annual_rate_pct"),
                rs.getString("source")
            )
        );
    }

    public PolicyRateResolver loadPolicyRateResolver() {
        return policyRateResolverCache.get(POLICY_RATE_CACHE_KEY, ignored -> buildPolicyRateResolver());
    }

    private PolicyRateResolver buildPolicyRateResolver() {
        List<PolicyRateEntry> combined = new ArrayList<>(PolicyRateResolver.loadClasspathSeed());
        combined.addAll(findAllPolicyRates());
        return PolicyRateResolver.fromEntries(combined);
    }

    public Map<String, LocalDate> findLatestOhlcDates(Collection<String> pairs) {
        List<String> normalizedPairs = normalizePairs(pairs);
        if (normalizedPairs.isEmpty()) {
            return Map.of();
        }
        Map<String, LocalDate> latestByPair = new LinkedHashMap<>();
        namedParameterJdbcTemplate.query(
            """
            SELECT pair, MAX(bar_date) AS latest_date
            FROM ohlc_history
            WHERE pair IN (:pairs)
            GROUP BY pair
            """,
            new MapSqlParameterSource("pairs", normalizedPairs),
            rs -> {
                Date maxDate = rs.getDate("latest_date");
                if (maxDate != null) {
                    latestByPair.put(rs.getString("pair"), maxDate.toLocalDate());
                }
            }
        );
        return Map.copyOf(latestByPair);
    }

    public Optional<LocalDate> findLatestOhlcDate(String pair) {
        if (pair == null || pair.isBlank()) {
            return Optional.empty();
        }
        String normalizedPair = pair.strip().toUpperCase(Locale.ROOT);
        Date maxDate = jdbcTemplate.queryForObject(
            "SELECT MAX(bar_date) FROM ohlc_history WHERE pair = ?",
            Date.class,
            normalizedPair
        );
        return Optional.ofNullable(maxDate).map(Date::toLocalDate);
    }

    public long countOhlcBars(String pair) {
        if (pair == null || pair.isBlank()) {
            return 0L;
        }
        String normalizedPair = pair.strip().toUpperCase(Locale.ROOT);
        Long count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM ohlc_history WHERE pair = ?",
            Long.class,
            normalizedPair
        );
        return count == null ? 0L : count;
    }

    public Map<String, List<OhlcBar>> findOhlcBarsForPairs(
        Collection<String> pairs,
        LocalDate startDate,
        LocalDate endDate
    ) {
        if (startDate == null || endDate == null) {
            return Map.of();
        }
        List<String> normalizedPairs = normalizePairs(pairs);
        if (normalizedPairs.isEmpty()) {
            return Map.of();
        }
        Map<String, List<OhlcBar>> barsByPair = new HashMap<>();
        namedParameterJdbcTemplate.query(
            """
            SELECT pair, bar_date, open_price, high_price, low_price, close_price, volume
            FROM ohlc_history
            WHERE pair IN (:pairs) AND bar_date >= :startDate AND bar_date <= :endDate
            ORDER BY pair ASC, bar_date ASC
            """,
            new MapSqlParameterSource()
                .addValue("pairs", normalizedPairs)
                .addValue("startDate", Date.valueOf(startDate))
                .addValue("endDate", Date.valueOf(endDate)),
            rs -> {
                String pair = rs.getString("pair");
                barsByPair.computeIfAbsent(pair, ignored -> new ArrayList<>())
                    .add(mapOhlcBar(rs));
            }
        );
        Map<String, List<OhlcBar>> immutable = new LinkedHashMap<>();
        for (Map.Entry<String, List<OhlcBar>> entry : barsByPair.entrySet()) {
            immutable.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return Map.copyOf(immutable);
    }

    public List<OhlcBar> findOhlcBars(String pair, LocalDate startDate, LocalDate endDate) {
        if (pair == null || pair.isBlank() || startDate == null || endDate == null) {
            return List.of();
        }
        String normalizedPair = pair.strip().toUpperCase(Locale.ROOT);
        return jdbcTemplate.query("""
                SELECT bar_date, open_price, high_price, low_price, close_price, volume
                FROM ohlc_history
                WHERE pair = ? AND bar_date >= ? AND bar_date <= ?
                ORDER BY bar_date ASC
                """,
            (rs, rowNum) -> mapOhlcBar(rs),
            normalizedPair,
            Date.valueOf(startDate),
            Date.valueOf(endDate)
        );
    }

    /**
     * Emits Stage 1 daily bars enriched with point-in-time base and quote policy rates.
     */
    public Map<String, List<FxDailyBar>> emitAlignedBars(
        List<String> pairs,
        LocalDate startDate,
        LocalDate endDate
    ) {
        if (pairs == null || pairs.isEmpty() || startDate == null || endDate == null) {
            return Map.of();
        }
        List<InstrumentSpec> specs = new ArrayList<>(pairs.size());
        Set<String> resolvedPairs = new LinkedHashSet<>();
        for (String rawPair : pairs) {
            if (rawPair == null || rawPair.isBlank()) {
                continue;
            }
            InstrumentSpec spec = InstrumentCatalog.forPair(rawPair);
            specs.add(spec);
            resolvedPairs.add(spec.pair());
        }
        if (specs.isEmpty()) {
            return Map.of();
        }

        PolicyRateResolver resolver = loadPolicyRateResolver();
        Map<String, List<OhlcBar>> barsByPair = findOhlcBarsForPairs(resolvedPairs, startDate, endDate);
        Map<String, List<FxDailyBar>> result = new LinkedHashMap<>();

        for (InstrumentSpec spec : specs) {
            List<OhlcBar> ohlcBars = barsByPair.getOrDefault(spec.pair(), List.of());
            List<FxDailyBar> aligned = new ArrayList<>(ohlcBars.size());
            for (OhlcBar bar : ohlcBars) {
                LocalDate date = LocalDate.parse(bar.date());
                double baseRate = resolver.rateAsOf(spec.baseCurrency(), date);
                double quoteRate = resolver.rateAsOf(spec.quoteCurrency(), date);
                aligned.add(new FxDailyBar(
                    spec.pair(),
                    date,
                    bar.open(),
                    bar.high(),
                    bar.low(),
                    bar.close(),
                    bar.volume(),
                    baseRate,
                    quoteRate
                ));
            }
            result.put(spec.pair(), List.copyOf(aligned));
        }
        return Map.copyOf(result);
    }

    @Transactional
    public void saveBacktestRun(
        UUID id,
        String username,
        String profileId,
        LocalDate startDate,
        LocalDate endDate,
        String configJson,
        String summaryJson,
        Instant createdAt
    ) {
        jdbcTemplate.update("""
                INSERT INTO pipeline_backtest_runs (
                    id, username, profile_id, start_date, end_date,
                    config_json, summary_json, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
            id,
            username,
            profileId,
            Date.valueOf(startDate),
            Date.valueOf(endDate),
            configJson,
            summaryJson,
            OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC)
        );
    }

    public List<PipelineRunRecord> findRunsByUsername(String username, int limit) {
        int safeLimit = Math.max(1, Math.min(100, limit));
        return jdbcTemplate.query("""
                SELECT id, username, profile_id, start_date, end_date,
                       config_json, summary_json, created_at
                FROM pipeline_backtest_runs
                WHERE username = ?
                ORDER BY created_at DESC
                LIMIT ?
                """,
            (rs, rowNum) -> new PipelineRunRecord(
                UUID.fromString(rs.getString("id")),
                rs.getString("username"),
                rs.getString("profile_id"),
                rs.getDate("start_date").toLocalDate(),
                rs.getDate("end_date").toLocalDate(),
                rs.getString("config_json"),
                rs.getString("summary_json"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant()
            ),
            username,
            safeLimit
        );
    }

    private void executeBatch(String sql, List<Object[]> rows) {
        if (rows.isEmpty()) {
            return;
        }
        for (int start = 0; start < rows.size(); start += JDBC_BATCH_SIZE) {
            int end = Math.min(rows.size(), start + JDBC_BATCH_SIZE);
            jdbcTemplate.batchUpdate(sql, rows.subList(start, end));
        }
    }

    private static List<String> normalizePairs(Collection<String> pairs) {
        if (pairs == null || pairs.isEmpty()) {
            return List.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String rawPair : pairs) {
            if (rawPair != null && !rawPair.isBlank()) {
                normalized.add(rawPair.strip().toUpperCase(Locale.ROOT));
            }
        }
        return List.copyOf(normalized);
    }

    private static OhlcBar mapOhlcBar(ResultSet rs) throws SQLException {
        return new OhlcBar(
            rs.getDate("bar_date").toLocalDate().toString(),
            rs.getDouble("open_price"),
            rs.getDouble("high_price"),
            rs.getDouble("low_price"),
            rs.getDouble("close_price"),
            rs.getDouble("volume")
        );
    }

    private static boolean isValidBar(OhlcBar bar) {
        return Double.isFinite(bar.open()) && bar.open() > 0
            && Double.isFinite(bar.high()) && bar.high() > 0
            && Double.isFinite(bar.low()) && bar.low() > 0
            && Double.isFinite(bar.close()) && bar.close() > 0
            && bar.high() >= bar.low()
            && Double.isFinite(bar.volume()) && bar.volume() >= 0;
    }

    private record PolicyRateKey(String currency, LocalDate effectiveDate) {
    }

    private record NormalizedPolicyRate(
        String currency,
        LocalDate effectiveDate,
        double annualRatePct,
        String source
    ) {
    }

    public record PipelineRunRecord(
        UUID id,
        String username,
        String profileId,
        LocalDate startDate,
        LocalDate endDate,
        String configJson,
        String summaryJson,
        Instant createdAt
    ) {
    }
}
