# Currency Analyzer (Java)

A full-stack, quant-assisted FX, metals, energy, and equity-index trading workstation built with **Java 25**, **Spring Boot 4.1.2**, **Spring AI 2.0.2**, **WebSockets**, **ta4j-core 0.29.0**, **hipparchus-stat 4.0.3**, and **PostgreSQL** (`pgvector` + `pg_trgm`). Designed for production deployment on **Google Cloud Run**, **Cloud SQL**, **Cloud Storage**, **Secret Manager**, and **Pub/Sub**.

## Key Engineering Highlights

- **Real-Time Market Data & Authenticated WebSockets:** Streams 8 major FX pairs from Tiingo's level-4 interbank WebSocket with automatic stale-frame / quote-silence fallback to Yahoo Finance, hourly previous-close baseline refresh, and non-blocking diff-only fan-out over an authenticated same-origin WebSocket (`/ws/live-rates`) with slow-client protection (`ConcurrentWebSocketSessionDecorator`).
- **Low-Latency, Owner-Scoped User Alerts:** Coalesces multi-instrument quote updates by monotonic generation (`LiveQuoteAlertListener`), caches hot-path monitoring state with event-driven invalidation, persists alerts first, pushes real-time notifications only to the rule owner's open sockets, and delivers emails/webhooks via OIDC-authenticated GCP Pub/Sub.
- **Anti-Leakage 5-Stage Quant Backtesting Engine:** Pure-Java portfolio simulator (`FxMasterPipelineRunner`) enforcing causal day `t+1` Open execution, Wednesday `3x` swap carry rollover, volatility-targeted sizing, drawdown/volatility regime overlays, and Spot vs. Carry vs. Friction P&L attribution.
- **Local Multilingual Hybrid RAG + Tool-Augmented AskAI:** Runs quantized `paraphrase-multilingual-MiniLM-L12-v2` (384-d) ONNX embeddings in-process (pre-baked into the Docker image) with PostgreSQL `pgvector` HNSW + `pg_trgm` hybrid search, SSE-streaming LLM chat (DeepSeek / Gemini), 11 deterministic Java `@Tool`s, and per-user/global daily cost quotas.
- **Fail-Closed Enterprise MCP Client Gateway:** Connects AskAI to external Model Context Protocol (MCP) servers (pre-wired for read-only CoinGecko MCP) behind explicit tool allowlists, write-tool blocking, DSML sanitization, semaphore bulkheads, and generation-guarded circuit breakers.
- **Multi-Layered CI & AI-Era Verification:** Automated pipelines across Java CI + JaCoCo + SonarCloud Quality Gate, **ArchUnit** architecture/security invariants, **PITest** diff mutation testing (75% threshold), **Testcontainers** PostgreSQL `pgvector` parity integration tests, **CodeQL** (Java + JS), **Qodana**, PR test-integrity auditing, and nightly regression sweeps.

## System Architecture

```mermaid
flowchart TB
    subgraph Entry["Client and Market Data Feeds"]
        Browser["Browser Dashboard"]
        Feeds["Tiingo FX Stream + Yahoo Finance"]
    end

    subgraph CloudRun["Google Cloud Run — Spring Boot 4 (Java 25)"]
        Market["Market Data + Quote Book"]
        WS["WebSocket Hub (/ws/live-rates)"]
        Alerts["Coalesced Alert Engine"]
        Quant["5-Stage Quant Backtester"]
        AskAI["AskAI · 11 Tools · MCP Gateway"]
        RAG["Hybrid RAG (ONNX MiniLM)"]
    end

    subgraph Infra["Data, AI, and GCP Services"]
        PG[("Cloud SQL PostgreSQL (pgvector + pg_trgm)")]
        PubSub["GCP Pub/Sub (Email / Sync)"]
        GCS["Cloud Storage (Knowledge Docs)"]
        LLM["DeepSeek · Gemini · CoinGecko MCP"]
    end

    Browser <-->|"WSS / REST"| WS
    Browser <-->|"REST"| Quant
    Browser <-->|"REST / SSE"| AskAI
    Feeds -->|"FX Ticks / Poll"| Market

    Market -->|"Diff Updates"| WS
    Market -->|"Quote Events"| Alerts
    Alerts -->|"Owner Alert"| WS
    AskAI -->|"Hybrid Search"| RAG

    Alerts -->|"Save Alerts"| PG
    Alerts -->|"Email / Webhook"| PubSub
    Quant <-->|"OHLC / Rates"| PG
    RAG <-->|"HNSW + Trgm"| PG
    RAG <-->|"Sync Docs"| GCS
    AskAI <-->|"LLM / MCP"| LLM

    style Entry fill:none,stroke:#64748b,stroke-dasharray: 5 5
    style CloudRun fill:none,stroke:#64748b,stroke-dasharray: 5 5
    style Infra fill:none,stroke:#64748b,stroke-dasharray: 5 5
```

### Core Data Flows

| Flow | Path |
|---|---|
| **Live Quotes** | Tiingo level-4 FX WebSocket + Yahoo Finance poller → `LiveQuoteBook` (normalized mids & previous-close moves) → async `LiveRateBroadcaster` → authenticated `/ws/live-rates` browser push |
| **User Alerts** | `LiveQuotesUpdated` (generation-ordered) → `LiveQuoteAlertListener` (1s multi-pair coalescing) → `AlertEvaluationService` (5s cached rules) → PostgreSQL insert → owner-only WebSocket push + GCP Pub/Sub email/webhook |
| **AskAI & RAG** | Browser SSE chat → `SpringAiChatRunner` (11 Java `@Tool`s + fail-closed CoinGecko MCP) → local quantized MiniLM ONNX embeddings + PostgreSQL `pgvector`/`pg_trgm` synced from GCS |
| **Quant & Sync** | Cloud Scheduler → OIDC Pub/Sub push (`/internal/pubsub/ohlc-post-close-sync`) → PostgreSQL 10-year OHLC & policy-rate store → 5-Stage `FxMasterPipelineRunner` (Spot vs. Carry vs. Friction P&L) |

## Implemented Workspaces & Capabilities

### Real-Time Markets & Market Data (`marketdata`, `V10`)
- **Hybrid live feed (`TiingoFxClient`, `YahooQuotePoller`, `LiveQuoteBook`):**
  - Streams 8 FX pairs (`EUR/USD`, `GBP/USD`, `USD/JPY`, `USD/CHF`, `AUD/USD`, `USD/CAD`, `NZD/USD`, `USD/CNY`) over Tiingo's level-4 interbank WebSocket when `TIINGO_API_KEY` is configured, while polling 7 non-FX instruments (`GOLD/USD`, `SILVER/USD`, `COPPER/USD`, `WTI/USD`, `BRENT/USD`, `NDX/USD`, `SPX/USD`) from Yahoo Finance.
  - Marks Tiingo active only after the first real quote arrives; detects silent sockets (`MARKET_TIINGO_STALE_TIMEOUT_MS`), failed subscribes, and auth errors (`401`/`403` without logging tokens) to fall back seamlessly to Yahoo Finance; refreshes Yahoo FX previous-close baselines hourly without overwriting streamed mids.
- **Authenticated browser push (`/ws/live-rates`):**
  - Enforces authenticated session cookies and same-origin handshake validation (`LiveRateWebSocketHandler`).
  - Offloads broadcasts onto a bounded daemon executor (`LiveRateBroadcaster`), coalesces intermediate ticks during slow sends, wraps sessions in `ConcurrentWebSocketSessionDecorator` (5s send timeout / 64 KiB buffer limit), and emits diff-only `update` frames when rounded quotes change.
  - Interactive `Markets` workspace displays live WebSocket spot prices with up/down tick flash animations, signed 24h price change + percentage move, pair search, financial candlestick/line charts, and quick jump into pair detail.
- **10-year OHLC & policy-rate store:** Stores up to 10 years (`MARKET_OHLC_BACKFILL_DAYS=3650`) of daily OHLC history and central-bank policy rates in PostgreSQL (`ohlc_history`, `policy_rate_history`), with post-New-York-close incremental sync (`IncrementalOhlcSyncService`) triggered via OIDC Pub/Sub push at `/internal/pubsub/ohlc-post-close-sync` and lazy read-through backfill.

### Event-Driven Alerts & GCP Pub/Sub Pipeline (`alerts`, `pubsub`, `V8`)
- User-scoped alert rules (`cross_above`, `cross_below`, `pct_move`, `ma_crossover`), personal alert inbox, and top-bar unread bell popover.
- **Coalesced hot-path evaluation (`LiveQuoteAlertListener`, `AlertEvaluationService`):** Accumulates all distinct changed pairs across the coalescing window (`MARKET_ALERT_EVAL_DELAY_MS=1000`), keeps only the highest-generation quote snapshot, caches monitoring/rule metadata for 5 seconds (`MARKET_ALERT_EVAL_CACHE_MS=5000`) with immediate event-driven invalidation on config/rule changes, and skips redundant `last_evaluated_rate` writes.
- **Dual delivery:** Persists triggered alerts first, pushes sanitized `{type: "alert", alert: ...}` notices strictly to the rule owner's open `/ws/live-rates` sockets (`UserAlertPush`), and publishes email/webhook notifications through OIDC-authenticated GCP Pub/Sub endpoints (`/internal/pubsub/monitoring-tick`, `/internal/pubsub/ohlc-post-close-sync`, `/internal/pubsub/alert-notify`, `/internal/pubsub/gcs-rag-sync`) with delivery cooldowns (`ALERT_COOLDOWN_SECONDS`).

### 5-Stage Quant Pipeline & Strategy Lab (`quant.pipeline`)
- Pure-Java, anti-leakage portfolio backtesting engine (`FxMasterPipelineRunner`):
  - **Stage 1 (`AlignedMarketDataRepository`):** Point-in-time `FxDailyBar` alignment with step-function central-bank rates (`PolicyRateResolver`).
  - **Stage 2 (`SignalEngine`):** Pluggable strategy profiles (`CarverAqrSignalEngine`, `DonchianBreakoutSignalEngine`, `DruckenmillerRateImpulseSignalEngine`).
  - **Stage 3 (`VolatilityTargetRiskSizer` + `RegimeRiskOverlay`):** Volatility-targeted sizing, rebalance inertia buffer, currency exposure bounds, and `DrawdownAndVolSpikeOverlay`.
  - **Stage 4 (`ExecutionAndCarrySimulator`):** Day `t+1` Open fills with spread/slippage and Wednesday `3x` swap carry rollover.
  - **Stage 5 (`PortfolioLedger`):** USD equity attribution explicitly decomposing Spot P&L, Carry P&L, and Friction Cost.
- Single-pair `RuleBacktestEngine` (`/api/backtest`), Master Arena (`/api/pipeline/backtest`), live target sheet (`/api/pipeline/targets/live`), and the `Strategy & AI Lab` workspace (`5-Stage Master Arena`, `Rule Backtest`, `Forecast`, `Deep Learning`).

### Paper Trade & Risk Journal (`trade`, `V11`)
- Owner-scoped paper-trade journal (`/api/trade/**`), live daily risk-budget summary (`/api/trade/summary`), and per-user daily risk limit preferences (`GET/PUT /api/trade/settings`).
- Enforces read-only protection for `VIEWER` accounts.

### Hybrid RAG Knowledge Base (`ai.rag`, `storage`, `V5–V7`)
- Curated `.md` and `.txt` guides, 1-page vetted strategy cards, and scenario SOPs stored in Google Cloud Storage (`STORAGE_PROVIDER=gcs`, strict prefix-boundary confinement) or local disk (`STORAGE_PROVIDER=local`).
- Indexed into PostgreSQL (`rag_documents`, `rag_chunks`) using local quantized multilingual ONNX embeddings (`paraphrase-multilingual-MiniLM-L12-v2`, 384-d via `spring-ai-transformers`) on a bounded platform thread pool with CJK-aware token chunking, monotonic generation + optimistic SQL guards against async write/delete races, hybrid `pgvector` HNSW + `pg_trgm` retrieval, startup sync (`RAG_SYNC_ON_STARTUP`), Pub/Sub sync, and the admin `Knowledge` workspace.

### AI Assistant — AskAI (`ai.chat`, `ai.springai`, `ai.tools`, `V2`, `V4`)
- DeepSeek (`deepseek-flash` / `deepseek-v4-pro`) and Gemini streaming SSE chat via Spring AI (`AI_ASSISTANT_ENABLED`), explicit temperatures (`AI_TEMPERATURE=0.2`, `AI_QUOTE_TEMPERATURE=0.0`), persisted owner-scoped conversations, reasoning & tool-activity timelines, DSML sanitization (`DsmlToolCallSanitizer`), `RetrievalIntentGate`, and per-user/global daily request, token, and USD cost limits.
- Exposes 11 built-in deterministic Java `@Tool`s (`SpringAiMarketTools` / `AssistantTools`):
  `get_live_rates`, `get_historical_series`, `compare_pairs`, `analyze_pair_technicals`, `calculate_position_size`, `get_settings`, `search_notes`, `list_my_alert_rules`, `get_my_alert_inbox`, `create_alert_rule`, `update_alert_rule_status`.

### Enterprise MCP Client Gateway (`ai.mcp.client`)
AskAI can optionally connect to external Model Context Protocol (MCP) servers over Streamable HTTP or SSE using `spring-ai-starter-mcp-client`, governed by a fail-closed gateway:

- **Fail-closed defaults:** Locally and in tests, Spring AI MCP discovery (`MCP_CLIENT_ENABLED`), the gateway (`APP_MCP_CLIENT_ENABLED`), and raw `spring.ai.mcp.client.toolcallback.enabled` default to `false` so unguarded remote tools never enter the LLM prompt.
- **Cloud Run CoinGecko setup:** A keyless, read-only connection for **CoinGecko MCP** (`https://mcp.api.coingecko.com/mcp`, allowlisted tools `search_docs` and `execute`) is pre-wired in `application.yml` with lazy initialization (`MCP_CLIENT_INITIALIZED=false`) so startup never depends on remote reachability, and is enabled on Cloud Run via `.github/workflows/deploy-cloud-run.yml` (`MCP_CLIENT_ENABLED`, `APP_MCP_CLIENT_ENABLED`, `APP_MCP_COINGECKO_ENABLED` act as kill switches).
- **Additional servers:** Register connections under `spring.ai.mcp.client.streamable-http.connections.<server>` and grant an explicit per-server policy under `app.ai.mcp.client.servers.<server>`:

```yaml
spring:
  ai:
    mcp:
      client:
        enabled: true
        streamable-http:
          connections:
            macro-feed:
              url: https://your-mcp-server.example.com
              endpoint: /mcp

app:
  ai:
    mcp:
      client:
        enabled: true
        servers:
          macro-feed:
            enabled: true
            allow-write-tools: false
            allowed-tools:
              - get_macro_calendar
              - get_fred_series
```

- **Guardrails:** Wildcards (`*`) in `allowed-tools` are ignored; tools are namespaced as `mcp_<server>__<tool>` to avoid shadowing built-in tools; tools without explicit `readOnlyHint: true` or with write-verb prefixes (`publish_note`, `createOrder`, `deleteAlert`, etc.) are blocked when `allow-write-tools: false`; descriptions (`1024` chars) and schemas (`4096` chars) are DSML-stripped and bounded; `listTools()` uses a `3s` timeout (`300s` cache / `30s` failure backoff); a semaphore bulkhead (`4` concurrent calls) and generation-guarded circuit breaker isolate faults; responses are capped (`4000` chars) and wrapped with `"untrusted": true`.
- **Admin inspection:** `ROLE_ADMIN` endpoints `GET /api/ai/mcp/servers` and `POST /api/ai/mcp/servers/refresh`.

### Auth, RBAC & Security (`auth`, `config`, `V9`)
- Persistent database-backed sessions (`CA_SESSION`), scoped CSRF protection (`X-XSRF-TOKEN`), same-origin WebSocket handshake enforcement, and login attempt rate limiting (`LoginAttemptLimiter`).
- `ADMIN`, `MEMBER`, and `VIEWER` roles, invite-code gated registration (`AUTH_REGISTRATION_ENABLED`), `RAG_ADMIN_USERS` allowlist, and PBKDF2-SHA256 (`600,000` iterations) password hashing.

## Quality, Security & Automated Verification

| Gate / Workflow | What It Verifies |
|---|---|
| **Java CI + SonarCloud (`.github/workflows/ci.yml`)** | Full Maven `verify` on Java 25, JaCoCo XML coverage upload, and SonarQube Cloud Quality Gate (`>= 80%` new-code coverage). |
| **Executable Invariants (`ArchitectureInvariantTests`)** | ArchUnit rules enforcing bounded thread pools for ONNX/RAG, scoped CSRF, DI uniqueness, Flyway H2/PostgreSQL migration separation, and UI locale hygiene. |
| **PostgreSQL Parity IT (`.github/workflows/postgres-it.yml`)** | Testcontainers `pgvector/pgvector:pg16` integration tests validating all Flyway migrations (`V1`–`V11`), `pgvector` HNSW + `pg_trgm` queries, and concurrency barriers. |
| **Diff Mutation Testing (`.github/workflows/mutation-diff.yml`)** | PITest mutation analysis on PR diffs (`75%` threshold) targeting `auth`, `trade`, `storage`, `alerts`, and `quant.pipeline`. |
| **Static & Security Analysis** | GitHub **CodeQL** (Java + JavaScript, `codeql.yml`), JetBrains **Qodana** (`qodana_code_quality.yml`), **AI Code Review** (`ai-code-review.yml`), and **PR Test Integrity Audit** (`test-integrity-check.yml`) guarding against silent assertion weakening. |
| **Nightly Regression (`.github/workflows/nightly-regression.yml`)** | Scheduled regression sweeps covering Quant golden/causal look-ahead checks and EN/CJK RAG evaluations. |

## Architecture & Package Map

| Layer | Details |
|---|---|
| **Runtime & Framework** | Java 25 (`maven-enforcer-plugin`), Spring Boot 4.1.2 (WebMVC + WebSocket + Security + JDBC + Actuator), Spring AI 2.0.2 |
| **Quant & Analytics** | `ta4j-core` 0.29.0, `hipparchus-stat` 4.0.3, Jackson 2.18.4, Caffeine |
| **Database & Migrations** | Portable Flyway migrations in `src/main/resources/db/migration/` (`V1`–`V5`, `V8`–`V11`); PostgreSQL-only `pgvector` / `pg_trgm` migrations in `src/main/resources/db/postgresql-migration/` (`V6`–`V7`) |
| **Java Packages (`com.currencyanalyzer`)** | `ai` (`chat`, `knowledge`, `mcp.client`, `provider`, `rag`, `springai`, `tools`), `alerts`, `auth`, `config`, `marketdata`, `pubsub`, `quant.pipeline`, `storage`, `trade`, `web` |
| **Frontend** | Static HTML/CSS/JS workspace shell in `src/main/resources/static` (WebSocket live-rate updates, Chart.js candlestick/line views, zero build-tool overhead) |

## Build and Test

Requires a **Java 25** JDK (`JAVA_HOME` pointing to JDK 25):

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-25'
.\mvnw.cmd verify
```

```bash
./mvnw verify
```

- Unit and WebMvc tests run against an in-memory **H2** database in PostgreSQL compatibility mode (`src/main/resources/db/postgresql-migration` is excluded during H2 tests).
- `PostgresMigrationAndRagIT` runs automatically when Docker is available (and in CI via `.github/workflows/postgres-it.yml`).
- `verify` writes JaCoCo coverage reports to `target/site/jacoco/jacoco.xml`.

## Run Locally with Docker Compose

`compose.yaml` starts `pgvector/pgvector:pg16` (host port `5434`) and builds/runs the Java app on `http://localhost:18081`:

```powershell
docker compose up --build
```

- For local development without Google Cloud Storage credentials, set `STORAGE_PROVIDER=local` (files are stored under `LOCAL_STORAGE_DIR`, defaulting to `~/.cache/currency-analyzer/uploads`).
- Health & metrics endpoints:
  - Readiness: `GET /actuator/health/readiness`
  - Prometheus metrics: `GET /actuator/prometheus` and `GET /metrics`

## Configuration Highlights

All configuration lives in `src/main/resources/application.yml`:

| Category | Key Environment Variables | Default (Local) |
|---|---|---|
| **Live Market & Tiingo** | `TIINGO_API_KEY`, `MARKET_TIINGO_STALE_TIMEOUT_MS`, `MARKET_YAHOO_POLL_ENABLED`, `MARKET_YAHOO_POLL_MS`, `MARKET_FX_BASELINE_REFRESH_MS`, `MARKET_PAIRS` | Empty (Yahoo fallback), `120000`, `true`, `60000`, `3600000`, 15 default pairs |
| **Alert Hot Path** | `MARKET_ALERT_EVAL_DELAY_MS`, `MARKET_ALERT_EVAL_CACHE_MS`, `ALERT_COOLDOWN_SECONDS` | `1000`, `5000`, `3600` |
| **Market OHLC Sync** | `MARKET_OHLC_BACKFILL_DAYS`, `MARKET_INCREMENTAL_SYNC_ENABLED` | `3650`, `true` |
| **AskAI & Models** | `AI_ASSISTANT_ENABLED`, `DEEPSEEK_API_KEY`, `DEEPSEEK_MODEL`, `DEEPSEEK_FLASH_MODEL`, `DEEPSEEK_PRO_MODEL`, `GEMINI_API_KEY`, `GEMINI_MODEL`, `AI_TEMPERATURE`, `AI_QUOTE_TEMPERATURE`, `AI_DAILY_REQUEST_LIMIT`, `AI_DAILY_TOKEN_LIMIT`, `AI_DAILY_GLOBAL_COST_LIMIT_USD` | `false`, empty, `deepseek-flash`, `deepseek-v4-pro`, `gemini-2.5-flash`, `0.2`, `0.0`, `0` (unlimited locally) |
| **RAG & Storage** | `RAG_ENABLED`, `STORAGE_PROVIDER`, `GCP_STORAGE_BUCKET`, `GCP_STORAGE_PREFIX`, `RAG_SYNC_ON_STARTUP`, `RAG_ADMIN_USERS`, `AI_KNOWLEDGE_RETRIEVAL` | `true`, `gcs`, `currency-analyze`, `knowledge`, `true`, empty, `vector` |
| **Embeddings Cache** | `AI_EMBEDDING_MODEL_URI`, `AI_EMBEDDING_TOKENIZER_URI`, `AI_EMBEDDING_CACHE` | HuggingFace MiniLM quantized ONNX -> `~/.cache/currency-analyzer/embeddings` |
| **MCP Client** | `MCP_CLIENT_ENABLED`, `MCP_CLIENT_INITIALIZED`, `APP_MCP_CLIENT_ENABLED`, `APP_MCP_COINGECKO_ENABLED` | `false`, `false`, `false`, `false` |
| **Pub/Sub & Delivery** | `PUBSUB_ENABLED`, `PUBSUB_PUSH_AUDIENCE`, `PUBSUB_PUSH_SERVICE_ACCOUNT`, `PUBSUB_ALERTS_TOPIC`, `RESEND_API_KEY`, `ALERT_WEBHOOK_URL` | `false`, empty |
| **Auth** | `AUTH_REGISTRATION_ENABLED`, `SESSION_COOKIE_SECURE` | `true`, `false` |

If the first MiniLM ONNX model download is unavailable offline, AskAI falls back to keyword search (`AI_KNOWLEDGE_RETRIEVAL=keyword` skips the download altogether).

## Cloud Run Production Deployment

- **Automated Release Please + Tag-Triggered Releases (`.github/workflows/release-please.yml`, `.github/workflows/deploy-cloud-run.yml`):**
  - Merging Conventional Commit PRs to `master` runs CI checks without deploying and automatically opens/updates a rolling **Release PR** (`release-please-config.json`) that bumps `pom.xml` and updates `CHANGELOG.md`.
  - Merging the Release PR automatically creates the semantic version tag (`vX.Y.Z`), publishes the GitHub Release, and invokes `.github/workflows/deploy-cloud-run.yml` via `workflow_call` to deploy to Cloud Run. Manual tag pushes (`git tag -a vX.Y.Z -m "Release vX.Y.Z" && git push origin vX.Y.Z`) and `workflow_dispatch` remain supported as fallbacks.
  - Verifies the release tag format and that the commit is an ancestor of `origin/master`, then runs `./mvnw verify`.
  - Builds and pushes versioned Artifact Registry images (`app:vX.Y.Z`, `app:<sha>`, `app:latest`) with the quantized MiniLM ONNX model pre-baked into `/app/models/embeddings`.
  - Deploys `currency-analyzer-java` to Cloud Run (`2 vCPU / 2 GiB`, `--timeout=3600`, `--min-instances=0`, `--max-instances=1`, `--cpu-throttling`, `APP_VERSION=vX.Y.Z`), connects via Cloud SQL PostgreSQL Socket Factory, mounts `DATABASE_PASSWORD`, `DEEPSEEK_API_KEY`, and `TIINGO_API_KEY` from GCP Secret Manager, enables AskAI quotas (`100` req/day, `200000` tokens/day, `$5.00` global daily cap) and CoinGecko MCP kill switches, and verifies `/actuator/health/readiness`.
- **Single-instance note:** Live quote events (`LiveQuotesUpdated`) and per-user WebSocket alert fan-out are delivered in-process (`--max-instances=1`). Scaling horizontally beyond 1 instance requires routing `LiveQuotesUpdated` and `UserAlertPush` through a cross-instance broker (e.g., Redis Pub/Sub).
- **SonarQube Cloud:** Configure the repository secret `SONAR_TOKEN` for project `cychengming_currency-analyzer-java` (`org: cychengming`) and keep SonarCloud **Automatic Analysis** off so `.github/workflows/ci.yml` uploads JaCoCo coverage and waits for the quality gate.

## Documentation

- [System architecture summary & decision log (ADR)](docs/SYSTEM_ARCHITECTURE_AND_DECISIONS.md)
- [AI-era regression testing strategy](docs/AI_ERA_REGRESSION_TESTING_STRATEGY.md)
- [5-Stage trading workstation roadmap](docs/TRADING_WORKSTATION_ROADMAP.md)
- [AI chat & RAG architecture review](docs/AI_RAG_ARCHITECTURE_REVIEW.md)
- [AI assistant design and estimate](docs/AI_ASSISTANT_MODULE.md)
- [GCS RAG implementation summary](docs/GCS_RAG_IMPLEMENTATION_SUMMARY.md)
- [GCS RAG pipeline plan](docs/GCS_RAG_PIPELINE_PLAN.md)
- [GCS + Pub/Sub RAG sync plan](docs/GCS_PUBSUB_RAG_SYNC_PLAN.md)
- [GCP Cloud Run deployment plan](docs/GCP_CLOUD_RUN_DEPLOYMENT_PLAN.md)
- [GCP Pub/Sub alert pipeline plan](docs/GCP_PUBSUB_ALERT_PIPELINE_PLAN.md)
- [User role & RBAC design](docs/USER_ROLE_RBAC_DESIGN.md)
- [Implementation status](docs/IMPLEMENTATION_STATUS.md)
