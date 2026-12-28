# High Availability, High Scalability & High Performance — Architecture Audit & Practical Roadmap

**Audit Date:** 2026-12-28  
**Baseline:** `v1.0.0` + PR #58 (Live WebSocket Markets Panel & Metals Streaming) + PR #59 (Phase 1 HA Hardening)  
**Stack:** Java 25 · Spring Boot 4.1.2 · Spring AI 2.0.2 · PostgreSQL 16 (`pgvector` + `pg_trgm`) · ONNX Runtime (`MiniLM-L12-v2`) · GCP Cloud Run · Cloud SQL · GCS · Pub/Sub  

---

## 1. Executive Scorecard & Current Topology

`currency-analyzer-java` is currently deployed as a **cost-optimized, single-instance scale-to-zero monolith** (`--min-instances=0`, `--max-instances=1`, `--cpu-throttling`, 2 vCPU / 2 GiB) co-located with a single-zone Cloud SQL PostgreSQL instance in `us-west1`.

| Pillar | Current Maturity | Key Strengths Today | Primary Bottlenecks / Risks |
|---|---|---|---|
| **High Availability (HA)** | **Low → Medium-Low** | Keyless OIDC deploys, pre-baked ONNX model, graceful shutdown, DB-anchored `CA_SESSION` cookies, atomic Pub/Sub email claims, 10-min RAG recovery lease, Yahoo 429 cooldown, WS reconnect jitter (PR #59). | Single pod (`min=0, max=1`), scale-to-zero pauses background quote/alert streaming when idle, mixed Web + ONNX + Backtest memory blast radius, single-zone Cloud SQL `micro`, no LLM/commodity provider failover. |
| **High Scalability (HS)** | **Single-Node Bound (`N = 1`)** | Stateless HMAC cookie auth, conditional SQL rule claiming (`ONCE` / `RECURRING`), SHA-256 optimistic RAG chunk replacement, externalized GCS storage. | Pod-local WebSocket registry & alert push split-brain, duplicate Tiingo/Yahoo ingestion per pod, pod-local AI SSE cancellation & semaphores, Cloud SQL connection pool ceiling (`8 × N`). |
| **High Performance (HP)** | **Medium (High-ROI Wins Available)** | Pure-Java 5-stage quant math, bounded platform pools for ONNX, Caffeine quote & query-embedding caches, `RetrievalIntentGate` skipping RAG on spot queries, in-place DOM tick patching (PR #58). | `pg_trgm` GIN indexes bypassed by non-indexable SQL predicates, HTTP compression & static asset caching disabled, 1–2 auth DB queries per API call, 6–8 sequential DB round-trips + serialized RAG before first AI token, row-by-row JDBC write loops & N+1 OHLC reads. |

### Current Single-Pod Runtime Topology

```mermaid
flowchart TB
    Browser["User Browser - REST, SSE, WebSocket"] --> CR["Cloud Run Single Pod - 2 vCPU, 2 GiB, min 0, max 1"]

    subgraph JVM["In-Process JVM State and Compute"]
        AUTH["PersistentSessionFilter + AccountStatusFilter"]
        WS["LiveRateBroadcaster - Pod-Local Clients Map"]
        ING["TiingoFxClient + YahooQuotePoller + LiveQuoteBook"]
        ALRT["LiveQuoteAlertListener + AlertEvaluationService 5s Cache"]
        AI["AiConversationService - Pod-Local SSE Map and Semaphores"]
        RAG["RagChunkRetriever + RagIngestionService + 1 GiB ONNX Runtime"]
        QUANT["MasterPipelineService - 2-Thread Compute Pool"]
    end

    CR --> JVM
    ING --> WS
    ING --> ALRT
    AUTH --> SQL[("Cloud SQL PostgreSQL 16 - Zonal Micro, Pool Size 8")]
    ALRT --> SQL
    AI --> SQL
    RAG --> SQL
    QUANT --> SQL
    RAG --> GCS["GCS Bucket - gs://currency-analyze/knowledge"]
    ALRT --> PS["GCP Pub/Sub Push - Alerts, Post-Close OHLC, GCS Sync"]
    PS --> CR
    ING --> EXT["Tiingo FX WS / Yahoo Finance / Frankfurter"]
    AI --> LLM["DeepSeek SSE / Resend Email"]
```

---

## 2. What Is Already Strong (Baseline Foundations)

Before changing anything, it is important to recognize the parts of the codebase that are already well-designed and multi-instance friendly:

| Area | Existing Implementation | Evidence |
|---|---|---|
| **Stateless session survival** | HMAC-SHA256 `CA_SESSION` cookie signed with a DB-persisted secret (`internal_auth_session_secret`) rehydrates Spring Security across restarts and pods without sticky Tomcat sessions. | `src/main/java/com/currencyanalyzer/auth/PersistentSessionService.java` |
| **Atomic alert trigger & delivery claims** | `claimOnceTrigger` and `claimRecurringTrigger` use conditional SQL `UPDATE ... WHERE status = 'ARMED'`; PR #59 added pre-dispatch `markAlertDelivered` claim + rollback on HTTP failure so Pub/Sub retries never double-send emails. | `src/main/java/com/currencyanalyzer/alerts/UserAlertRuleRepository.java`, `AlertNotificationService.java` |
| **Optimistic RAG concurrency & recovery lease** | Chunk replacements check `(id, sha256)` + monotonic per-doc sequences; PR #59 added a 10-minute `updated_at < cutoff` staleness guard on `findStuckDocuments` so rolling deploys do not steal active indexing jobs. | `src/main/java/com/currencyanalyzer/ai/rag/RagIngestionService.java`, `RagDocumentRepository.java` |
| **CPU/JNI thread isolation** | ONNX query embedding (`2` threads), RAG ingestion (`1` thread), and 5-stage Arena backtests (`2` threads) run on bounded platform pools rather than unbounded virtual threads. | `RagChunkRetriever.java`, `RagIngestionService.java`, `MasterPipelineService.java` |
| **Self-contained container image** | Multi-stage `Dockerfile` pre-bakes quantized `MiniLM-L12-v2` ONNX weights, caps heap at `MaxRAMPercentage=50.0` (leaving ~1 GiB for native ONNX/Netty), and enables graceful shutdown. | `Dockerfile`, `src/main/resources/application.yml` |
| **Upstream rate-limit protection & telemetry** | PR #59 added a 60s Yahoo HTTP `429` cooldown (falling back immediately to Frankfurter for FX), Micrometer Tiingo/Yahoo health metrics, and cryptographic `±30%` WebSocket reconnect jitter. | `MarketDataService.java`, `MarketDataMetrics.java`, `static/dashboard.js` |

---

## 3. High Performance (HP) Audit — Hot-Path Bottlenecks

Severity: **High** · **Medium-High** · **Medium** · **Low-Medium**

| ID | Severity | Component / File | Root Cause Verified in Code | Impact | Practical Fix |
|---|---|---|---|---|---|
| **HP-1** | **High** | Hybrid RAG Lexical SQL (`RagDocumentRepository.java:46-71`, `V7__rag_pg_trgm.sql`) | `SEARCH_LEXICAL_PG_TRGM_SQL` filters with `WHERE ... (word_similarity(?, c.content) > 0.15 OR word_similarity(?, COALESCE(c.heading, '')) > 0.20 OR ...)`. In PostgreSQL `pg_trgm`, function calls (`word_similarity(...) > X`) are **not indexable** by `gin_trgm_ops` (only operators `<%`, `%>`, `%`, `ILIKE` use GIN), and `COALESCE(c.heading, '')` mismatches the bare `heading` index. Joined by `OR`, Postgres cannot use any of the three `V7` GIN indexes. | Full sequential scan + trigram evaluation across all ready chunks on every RAG query; degrades linearly as corpus grows. | Use indexable `pg_trgm` operators (`? <% c.content`, `c.heading IS NOT NULL AND ? <% c.heading`, `? <% d.title`) with `SET LOCAL pg_trgm.word_similarity_threshold = 0.15` inside a read transaction, keeping `word_similarity(...)` only in `ORDER BY`. |
| **HP-2** | **High** | HTTP Compression & Static Asset Caching (`application.yml:38-45`, `dashboard.html:7-9`) | `spring.web.resources.cache.period: 0` disables browser caching for all `/static/**` assets (even though `dashboard.html` already uses `?v=...` cache-busting), and `server.compression.enabled` is not enabled (`false` by default). Two external Chart.js `<script>` tags in `<head>` lack `defer`. | ~300 KB of uncompressed JS/CSS re-transferred on reloads; 10-year `/api/historical-ohlc` and Master Arena JSON responses transfer 4–5× larger payloads over the wire; CDN scripts block first paint. | Enable `server.compression.enabled: true` (`min-response-size: 1024` for JSON/JS/CSS/HTML), set `max-age=3600` on `/static/**` (keeping HTML `no-cache`), and add `defer` to `<head>` scripts. |
| **HP-3** | **Medium-High** | Per-Request Auth DB Lookups (`AccountStatusFilter.java:53-75`, `PersistentSessionFilter.java:53-80`) | `AccountStatusFilter` executes `userRepository.findByUsername(...)` on **every** authenticated `/api/*` call. When rehydrating via `CA_SESSION`, `PersistentSessionFilter` queries `users` first and `AccountStatusFilter` queries `users` a second time in the same request. | 6–16 redundant `SELECT ... FROM users` round-trips on initial dashboard load (~8 parallel API calls) and steady DB noise under load. | Pass the hydrated `UserAccount` via `request.setAttribute(...)` within the request, and add a 10-second bounded Caffeine cache in `AccountStatusFilter` evicted immediately on local admin user updates. |
| **HP-4** | **Medium-High** | AskAI Time-To-First-Token (`AiConversationService.java:186-345`, `RagChunkRetriever.java:108-110`) | Pre-stream setup performs 6–8 sequential DB queries (`ownsConversation` → `globalCostSince` → `totalsSince` → `addUserMessage` → `findBinding` → `findTitle` → `findRecentMessages`). Then `RagChunkRetriever.search()` awaits `vectorSearch` (ONNX + HNSW) before starting `lexicalSearch`. | Adds avoidable pre-token latency (TTFT) before DeepSeek/Gemini even receives the prompt. | Combine conversation ownership + title + model binding into 1 query, combine user/global usage totals into 1 query, and run `vectorSearch` and `lexicalSearch` concurrently via `CompletableFuture`. |
| **HP-5** | **Medium-High** | Row-by-Row JDBC Write Loops (`AlignedMarketDataRepository.java:35-75`, `RagDocumentRepository.java`) | `upsertOhlcBars` loops bar-by-bar running `UPDATE` then conditional `INSERT` (up to 2 SQL round-trips per bar). `replaceChunks` inserts chunks one row at a time. PostgreSQL JDBC URL in `deploy-cloud-run.yml` omits `reWriteBatchedInserts=true`. | A 9-pair 10-year initial OHLC backfill performs **~45,000 sequential JDBC statements**; multi-hundred-chunk RAG indexing makes hundreds of individual round-trips. | Append `reWriteBatchedInserts=true` to the Postgres JDBC URL and switch `upsertOhlcBars`, `upsertPolicyRates`, and `replaceChunks` to `jdbcTemplate.batchUpdate(...)`. |
| **HP-6** | **Medium** | Quant Pipeline N+1 Reads & Seed Re-Parsing (`AlignedMarketDataRepository.java:136-229`, `PolicyRateResolver.java:56-86`, `MasterPipelineService.java:41`) | `ensureSyncedAndEmitAlignedBars` runs `findLatestOhlcDate` + `findOhlcBars` in a per-pair loop (`18` SQL queries for a 9-pair Arena run) and calls `PolicyRateResolver.loadClasspathSeed()` on every call (re-parsing `policy-rates.csv` from the JAR + querying all `policy_rate_history` rows). `computeExecutor` (`2` threads) runs candidate Arena profiles sequentially. | Slower 5-Stage Master Arena and Live Target Sheet responses; 2 concurrent Arena runs saturate `computeExecutor` and queue other users toward the 30s timeout. | Cache parsed `policy-rates.csv` in a `static final` list + 5-min cached `PolicyRateResolver`; batch-fetch OHLC bars with `WHERE pair IN (:pairs) AND bar_date BETWEEN :start AND :end`. |
| **HP-7** | **Low-Medium** | Unread Alert Inbox Index (`V8__user_alert_rules.sql`) | `idx_alerts_user_timestamp` indexes `(user_id, timestamp DESC)`, so unread counts / unread inbox filtering (`WHERE user_id = ? AND read_at IS NULL`) scan all historical alerts for active users. | Minor today; grows linearly with user alert history. | Add a partial index `CREATE INDEX idx_alerts_user_unread ON alerts (user_id, timestamp DESC) WHERE read_at IS NULL`. |

---

## 4. High Availability (HA) Audit — Remaining SPOFs & Blast-Radius Risks

| ID | Severity | Area / File | Architectural Risk | Practical Mitigation |
|---|---|---|---|---|
| **HA-1** | **High** | Single-Pod Scale-to-Zero (`deploy-cloud-run.yml:180-187`) | `--min-instances=0 --max-instances=1 --cpu-throttling`: (1) cold starts incur 10–25s JVM + Spring + Cloud SQL init latency; (2) zero redundancy during OOMKill or revision rollout; (3) CPU throttling freezes `TiingoFxClient` and `YahooQuotePoller` whenever no HTTP/WS request is active, meaning **tick-level alerts do not evaluate while all browsers are closed**. | Short term: schedule `--min-instances=1` during FX market hours (Mon 06:00–Sat 06:00 UTC+8) and `0` on weekends, or rely on Cloud Scheduler `/internal/pubsub/monitoring-tick` if periodic checks suffice. Medium term: `min=1..2, max=4` once Tier 3 HS coordination is in place. |
| **HA-2** | **High** | Monolithic JVM Memory & CPU Blast Radius (`Dockerfile:52-59`, `RagIngestionService.java`) | Web serving, WebSocket fan-out, DeepSeek SSE streaming, 5-Stage Arena backtests, and native ONNX Runtime embedding (~1 GiB native RSS peak) share one 2 vCPU / 2 GiB container with `-XX:+ExitOnOutOfMemoryError`. Bulk RAG indexing can starve or OOMKill live user sessions. | Extract batch RAG ONNX ingestion and post-close OHLC sync into a **Cloud Run Job** (`--spring.main.web-application-type=none`, ADR-007 Option A) and set `RAG_SYNC_ON_STARTUP=false` on web pods. |
| **HA-3** | **Medium-High** | Zonal Single-Primary Cloud SQL (`deploy-cloud-run.yml:87`, `currency-analyzer-micro`) | Single-zone PostgreSQL instance with no automatic regional failover standby; DB maintenance or zone outage takes the entire app offline. | Verify automated daily backups + Point-in-Time Recovery (PITR) are active now; upgrade to Cloud SQL Regional HA when moving beyond personal/small-team SLA. |
| **HA-4** | **Medium** | External Provider SPOFs (`MarketDataService.java`, `DeepSeekAiProvider.java`) | Commodities/indices (`WTI`, `BRENT`, `COPPER`, `NDX`, `SPX`) depend solely on unofficial `query1.finance.yahoo.com` with no secondary source. AskAI has no automatic runtime failover from DeepSeek to Gemini on `5xx`/timeouts even though Gemini properties exist in `application.yml`. | Add an `AiProvider` fallback wrapper (DeepSeek → Gemini on `5xx`/timeout when `GEMINI_API_KEY` is present), and serve last-known DB `ohlc_history` close with a `"stale"` marker if Yahoo is unreachable. |
| **HA-5** | **Low-Medium** | Permanent Tiingo Stream Halt on `AUTH_ERROR` (`TiingoFxClient.java:377-387`) | Any `AUTH_ERROR` frame sets `running.set(false)` permanently for the container's lifetime. If Tiingo has a transient auth-gateway glitch, streaming never self-heals until redeploy/restart (though PR #59 now exposes `currency_analyzer_market_tiingo_stream_active == 0` for alerting). | Retry `AUTH_ERROR` on a slow backoff (e.g., every 15–30 minutes) instead of permanent termination while keeping the Prometheus alert on `auth_error` counter increments. |

---

## 5. High Scalability (HS) Audit — What Blocks `max-instances > 1`

If `--max-instances` in `deploy-cloud-run.yml` were raised from `1` to `4` today without code changes, the following behaviors would break or degrade:

| ID | Severity | Stateful Component | Multi-Instance Failure Mode at `N > 1` | Required Coordination Mechanism |
|---|---|---|---|---|
| **HS-1** | **Blocker** | `LiveRateBroadcaster` + `TiingoFxClient` + `YahooQuotePoller` + `AlertEvaluationService.pushToOwner` | 1. **Alert push split-brain:** Pod A claims an alert trigger in SQL and calls `pushToUsername`, which only checks Pod A's `clients` map—users connected to Pod B miss real-time in-app alert notifications.<br>2. **Upstream multiplication:** All `N` pods open independent Tiingo WebSockets (risking account connection limits) and run `N×` Yahoo polling loops.<br>3. **Price/cache drift:** `LiveQuoteBook` and `AlertEvaluationService`'s 5s rule cache (`AlertConfigChangedEvent`) are pod-local. | Single elected **Market Ingestor Leader** (1 active streamer/evaluator at a time) publishing quote diffs, stream status, rule-cache invalidations, and user alert notices over a shared pub/sub bus (**PostgreSQL `LISTEN/NOTIFY`** for `< 10` pods, or **Redis Pub/Sub** at larger scale) to all web pods. |
| **HS-2** | **Blocker** | `AiConversationService` (`activeResponses`, `userActiveStreams`, `globalConcurrency`) | 1. **Broken Stop button:** `POST /api/ai/conversations/{id}/cancel` hitting Pod B returns `404` while Pod A continues streaming and billing tokens.<br>2. **Uncoordinated limits:** Per-user (`2`) and global (`32`) concurrency limits multiply by `N`, and concurrent sends to the same conversation on different pods bypass `activeResponses.containsKey(id)`. | Enable Cloud Run `--session-affinity` **plus** broadcast cancellation events over PG `NOTIFY ai_cancel` (or check a lightweight DB/Redis cancellation flag) and guard active conversation turns with a DB lease column or advisory lock. |
| **HS-3** | **High** | HikariCP (`DATABASE_POOL_SIZE=8`) & Startup Flyway (`application.yml:22-37`) | `8` connections/pod × `N` pods quickly exhausts `currency-analyzer-micro` `max_connections` (`~25–100`). Concurrent pod cold starts contend on Flyway's migration lock. | Lower `DATABASE_POOL_SIZE` to `4` per web pod (or add PgBouncer / Cloud SQL connection pooling) and execute Flyway migrations once in a pre-deploy CI/Cloud Run Job step. |
| **HS-4** | **Medium** | `LoginAttemptLimiter`, `LiveRateCache`, `McpServerCircuitBreaker` | Per-JVM Caffeine login rate limiter allows `10 × N` brute-force password attempts across `N` pods; cold pods experience duplicate upstream cache misses. | Back failed-login counters with PostgreSQL (or Redis) and feed `LiveQuoteBook` on follower pods from the leader's pub/sub snapshot/updates. |
| **HS-5** | **Medium** | `AlertEvaluationService.evaluatePriceCrossing` & `AiUsageService` | Multiple pods writing `last_evaluated_rate` concurrently can overwrite newer ticks with older ticks; `AiUsageService.ensureWithinDailyLimit` only counts pod-local `inFlightUserRequests` (soft daily cap overshoot under burst). | Solved automatically for alerts once single-leader evaluation (`HS-1`) is active; enforce strict AI daily budgets via atomic SQL budget reservation if hard multi-tenant caps are required. |

---

## 6. Practical Implementation Roadmap (Right-Sized by ROI & Cost)

Rather than introducing heavy distributed infrastructure (Kafka, Kubernetes, microservices), the system can achieve **fast performance, clean workload isolation, and multi-pod HA/HS** inside this single repository in three pragmatic tiers:

### Tier 1 — Zero-Infra, High-ROI Performance Wins (\$0/mo extra, ~1–2 days)
*Goal: Eliminate obvious latency and DB waste immediately without changing deployment topology.*

1. **HTTP & Frontend Delivery (`HP-2`):**
   - Enable `server.compression.enabled: true` (`min-response-size: 1024`, compressible MIME types: JSON, JS, CSS, HTML, SVG) in `application.yml`.
   - Configure `/static/**` resource handler with `CacheControl.maxAge(1, TimeUnit.HOURS).cachePublic()` (keeping HTML entrypoints uncached) and add `defer` to `<head>` CDN scripts in `dashboard.html`.
2. **Fix `pg_trgm` GIN Index Utilization (`HP-1`):**
   - Rewrite `SEARCH_LEXICAL_PG_TRGM_SQL` in `RagDocumentRepository` to filter using indexable trigram/ILIKE operators (`<%` and bare-column `ILIKE` without `COALESCE` wrapper) and rank only matched candidates with `word_similarity(...)` in `ORDER BY`. Verify with `EXPLAIN (ANALYZE, BUFFERS)` in `PostgresMigrationAndRagIT`.
3. **Auth Filter Deduplication & 10s Micro-Cache (`HP-3`):**
   - Attach hydrated `UserAccount` as a request attribute in `PersistentSessionFilter` and cache active `UserAccount` lookups for 10 seconds in `AccountStatusFilter` (with explicit eviction on admin user role/status/password mutations).
4. **JDBC Batching & Quant Read Consolidation (`HP-5`, `HP-6`, `HP-7`):**
   - Add `reWriteBatchedInserts=true` to the Cloud Run `DATABASE_URL`.
   - Convert `upsertOhlcBars`, `upsertPolicyRates`, and `replaceChunks` to `jdbcTemplate.batchUpdate(...)`.
   - Cache `PolicyRateResolver.loadClasspathSeed()` statically, cache `PolicyRateResolver` with a 5-minute TTL (invalidated on `upsertPolicyRates`), collapse per-pair OHLC reads into a single `WHERE pair IN (:pairs)` query, and add the partial unread-alerts index (`V12__unread_alerts_partial_index.sql`).
5. **Parallel Hybrid Retrieval & Pre-TTFT Query Consolidation (`HP-4`):**
   - Run `vectorSearch` and `lexicalSearch` concurrently in `RagChunkRetriever`, and collapse pre-stream conversation metadata checks in `AiConversationService` into a single SQL read.

---

### Tier 2 — Blast-Radius Isolation & Practical HA (\$0–\$20/mo, Same Single Repo)
*Goal: Protect live user traffic from OOMKills/CPU spikes and survive upstream provider outages.*

1. **Decouple Batch RAG & OHLC Jobs via Cloud Run Jobs (`HA-2`, ADR-007 Option A):**
   - Deploy the same container image as a **Cloud Run Job** (`--spring.main.web-application-type=none`) triggered by Cloud Scheduler / GCS Pub/Sub for bulk ONNX document indexing and 5:15 PM NY OHLC sync.
   - Set `RAG_SYNC_ON_STARTUP=false` on the interactive web service so web pods stay lean and boot quickly.
2. **Provider Resilience (`HA-4`, `HA-5`):**
   - Add automatic `DeepSeek → Gemini` fallback when DeepSeek fails with `5xx`/network timeout and `GEMINI_API_KEY` is configured.
   - Replace permanent `TiingoFxClient` shutdown on `AUTH_ERROR` with a 15-minute slow retry loop.
3. **Database & Market-Hours Availability (`HA-1`, `HA-3`):**
   - Confirm Cloud SQL automated daily backups + PITR are enabled.
   - Optionally use Cloud Scheduler to set Cloud Run `--min-instances=1` during FX market hours (Mon–Fri) and `--min-instances=0` over the weekend (~30% cheaper than 24/7 `min=1` while eliminating weekday cold starts).

---

### Tier 3 — Horizontal Scale-Out (`max-instances: 2..6`) Without Redis Cost
*Goal: Unlock true multi-pod HA failover and horizontal scaling using existing PostgreSQL before paying for Redis.*

```mermaid
flowchart LR
    LB["Cloud Run Load Balancer - Session Affinity Enabled"] --> P1["Web Pod 1 - Leader via pg_try_advisory_lock"]
    LB --> P2["Web Pod 2 - Follower"]
    LB --> PN["Web Pod N - Follower"]

    EXT["Tiingo FX WS + Yahoo Poller"] -->|"Single Upstream Stream"| P1
    P1 -->|"Atomic Rule Eval + NOTIFY live_rates / user_alerts / ai_cancel"| PG[("Cloud SQL PostgreSQL - Regional HA, Pool Size 4 per Pod")]
    PG -->|"LISTEN live_rates / user_alerts / ai_cancel"| P1
    PG -->|"LISTEN live_rates / user_alerts / ai_cancel"| P2
    PG -->|"LISTEN live_rates / user_alerts / ai_cancel"| PN

    P1 --> WS1["Pod 1 Local WS Clients"]
    P2 --> WS2["Pod 2 Local WS Clients"]
    PN --> WSN["Pod N Local WS Clients"]
```

1. **PostgreSQL Advisory-Lock Leader Election (`HS-1`, `HS-5`):**
   - One background coordinator connection attempts `SELECT pg_try_advisory_lock(key)` every 5–10s.
   - **Only the leader pod** runs `TiingoFxClient`, `YahooQuotePoller`, and `AlertEvaluationService`. If the leader pod restarts or scales down, PostgreSQL automatically releases its session lock and a follower pod takes over within seconds—**giving automatic HA failover and zero duplicate Tiingo/Yahoo connections**.
2. **PostgreSQL `LISTEN / NOTIFY` Cross-Pod Event Bus (`HS-1`, `HS-2`):**
   - Leader publishes compact JSON notifications on `NOTIFY ca_live_rates` and `NOTIFY ca_user_alerts`; any pod receiving `POST /api/ai/conversations/{id}/cancel` for a non-local stream publishes `NOTIFY ca_ai_cancel`.
   - Every pod maintains 1 dedicated `LISTEN` connection and forwards frames to its local `LiveRateBroadcaster` sessions or cancels the matching `ActiveResponse`.
3. **Cloud Run & HikariCP Multi-Pod Tuning (`HS-2`, `HS-3`, `HS-4`):**
   - Enable `--session-affinity`, set `--min-instances=2 --max-instances=4` (for zero-downtime deploys), set `DATABASE_POOL_SIZE=4` (`4` pool + `1` listener = `5` DB connections/pod → `20` total at 4 pods), move `LoginAttemptLimiter` state to SQL, and run Flyway in a pre-deploy job.
4. **When to Graduate from PG `LISTEN/NOTIFY` to Redis Memorystore + PgBouncer:**
   - Only needed once you exceed **~8–10 web pods**, **> 1,000 concurrent WebSocket sessions**, or **> 50 msg/sec** sustained broadcast rate (where PG `NOTIFY`'s 8 KB payload limit and global commit-order serialization become a bottleneck).

---

## 7. Recommended Verification Gates Per Tier

- **Tier 1 Gate:**
  - `EXPLAIN (ANALYZE, BUFFERS)` in Testcontainers PostgreSQL IT proves Bitmap Index Scan on `idx_rag_chunks_content_trgm` (no `Seq Scan` on `rag_chunks`).
  - Browser Network tab confirms `Content-Encoding: gzip` and `304 / (disk cache)` on `/static/dashboard.js` and `/static/styles.css`.
  - SQL query counter test asserts `<= 1` `users` lookup per uncached window and `1` batched OHLC query for multi-pair `emitAlignedBars`.
- **Tier 2 Gate:**
  - Container RSS stays `< 950 MiB` under concurrent Master Arena + AskAI load with `RAG_SYNC_ON_STARTUP=false`.
  - Fault-injection test confirms automatic fallback from DeepSeek `503` to Gemini.
- **Tier 3 Gate:**
  - Two-instance integration test (Testcontainers PostgreSQL + 2 Spring contexts) verifies: (a) only 1 instance opens `TiingoFxClient`, (b) killing Instance 1 fails leadership over to Instance 2 within 10s, (c) an alert triggered on Instance 1 arrives on a WebSocket connected to Instance 2, and (d) `POST /cancel` on Instance 2 terminates an active SSE stream on Instance 1.

Related Architecture Docs:
- [System Architecture & ADR Log](SYSTEM_ARCHITECTURE_AND_DECISIONS.md)
- [AI Chat & RAG Architecture Review](AI_RAG_ARCHITECTURE_REVIEW.md)
- [GCP Cloud Run Deployment Plan](GCP_CLOUD_RUN_DEPLOYMENT_PLAN.md)
