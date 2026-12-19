# currency-analyzer-java

Quant-assisted discretionary FX and metals trading workstation built with **Java 25**, **Spring Boot 4.1.2**, **Spring AI 2.0.2**, **ta4j-core 0.29.0**, **hipparchus-stat 4.0.3**, and **PostgreSQL** (`pgvector` + `pg_trgm`), targeting Google Cloud Run, Cloud SQL, Cloud Storage, and Pub/Sub while retaining legacy Flask PBKDF2 password compatibility and SQLite migration support.

## Implemented Workspaces & Capabilities

### Markets & Market Data (`marketdata`, `V10`)
- Cached live spot quotes and up to 10 years (`MARKET_OHLC_BACKFILL_DAYS=3650`) of daily OHLC history alongside central-bank policy rates in PostgreSQL (`ohlc_history`, `policy_rate_history`).
- Post-New-York-close incremental delta synchronization (`IncrementalOhlcSyncService`) triggered by OIDC Pub/Sub push at `/internal/pubsub/ohlc-post-close-sync`, with lazy read-through backfill. Cloud Scheduler at 17:15 `America/New_York` on weekdays is created outside this repository.
- Interactive `Markets` workspace in the static UI (`src/main/resources/static`) with pair search, financial candlestick/line charts, and quick jump into pair detail.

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

### Alerts & GCP Pub/Sub Pipeline (`alerts`, `pubsub`, `V8`)
- User-scoped alert rules (`cross_above`, `cross_below`, `pct_move`, `ma_crossover`), personal alert inbox, and top-bar unread bell popover.
- OIDC-authenticated GCP Pub/Sub push endpoints (`/internal/pubsub/monitoring-tick`, `/internal/pubsub/ohlc-post-close-sync`, `/internal/pubsub/alert-notify`, `/internal/pubsub/gcs-rag-sync`) with delivery cooldowns (`ALERT_COOLDOWN_SECONDS`) via Resend email or webhook.

### Hybrid RAG Knowledge Base (`ai.rag`, `storage`, `V5–V7`)
- Curated `.md` and `.txt` guides, 1-page vetted strategy cards, and scenario SOPs stored in Google Cloud Storage (`STORAGE_PROVIDER=gcs`) or local disk (`STORAGE_PROVIDER=local`).
- Indexed into PostgreSQL (`rag_documents`, `rag_chunks`) using local quantized multilingual ONNX embeddings (`paraphrase-multilingual-MiniLM-L12-v2`, 384-d via `spring-ai-transformers`) with hybrid `pgvector` HNSW + `pg_trgm` retrieval, startup sync (`RAG_SYNC_ON_STARTUP`), Pub/Sub sync, and the admin `Knowledge` workspace.

### AI Assistant — AskAI (`ai.chat`, `ai.springai`, `ai.tools`, `V2`, `V4`)
- DeepSeek streaming SSE chat via Spring AI (`AI_ASSISTANT_ENABLED`), persisted owner-scoped conversations, reasoning & tool-activity timelines, DSML sanitization (`DsmlToolCallSanitizer`), `RetrievalIntentGate`, and per-user/global daily request, token, and USD cost limits.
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
- Persistent database-backed sessions, CSRF protection (`X-XSRF-TOKEN`), and login attempt rate limiting (`LoginAttemptLimiter`).
- `ADMIN`, `MEMBER`, and `VIEWER` roles, invite-code gated registration (`AUTH_REGISTRATION_ENABLED`), `RAG_ADMIN_USERS` allowlist, and automatic Flask PBKDF2 password verification and upgrade-on-login.

## Architecture & Package Map

| Layer | Details |
|---|---|
| **Runtime & Framework** | Java 25 (`maven-enforcer-plugin`), Spring Boot 4.1.2, Spring AI 2.0.2 |
| **Quant & Analytics** | `ta4j-core` 0.29.0, `hipparchus-stat` 4.0.3, Jackson 2.18.4, Caffeine |
| **Database & Migrations** | Portable Flyway migrations in `src/main/resources/db/migration/` (`V1`–`V5`, `V8`–`V11`); PostgreSQL-only `pgvector` / `pg_trgm` migrations in `src/main/resources/db/postgresql-migration/` (`V6`–`V7`) |
| **Java Packages (`com.currencyanalyzer`)** | `ai` (`chat`, `knowledge`, `mcp.client`, `provider`, `rag`, `springai`, `tools`), `alerts`, `auth`, `config`, `marketdata`, `migration`, `pubsub`, `quant.pipeline`, `storage`, `trade`, `web` |
| **Frontend** | Static HTML/CSS/JS workspace shell in `src/main/resources/static` |

## Build and Test

Requires a **Java 25** JDK (`JAVA_HOME` pointing to JDK 25):

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-25'
.\mvnw.cmd verify
```

```bash
./mvnw verify
```

- Tests run against an in-memory **H2** database in PostgreSQL compatibility mode (`src/main/resources/db/postgresql-migration` is excluded during H2 tests).
- `verify` writes JaCoCo coverage reports to `target/site/jacoco/jacoco.xml`.
- GitHub Actions runs Java CI (`verify` + SonarQube Cloud) via `.github/workflows/ci.yml` and Qodana analysis via `.github/workflows/qodana_code_quality.yml`.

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
| **AskAI & DeepSeek** | `AI_ASSISTANT_ENABLED`, `DEEPSEEK_API_KEY`, `DEEPSEEK_MODEL`, `AI_DAILY_REQUEST_LIMIT`, `AI_DAILY_TOKEN_LIMIT`, `AI_DAILY_GLOBAL_COST_LIMIT_USD` | `false`, empty, `deepseek-flash`, `0` (unlimited locally) |
| **AskAI models** | `DEEPSEEK_FLASH_MODEL`, `DEEPSEEK_PRO_MODEL`, `GEMINI_API_KEY`, `GEMINI_MODEL` | Flash follows `DEEPSEEK_MODEL` (`deepseek-flash`), `deepseek-v4-pro`, empty, `gemini-2.5-flash`. The chat picker stores the choice on each conversation. |
| **RAG & Storage** | `RAG_ENABLED`, `STORAGE_PROVIDER`, `GCP_STORAGE_BUCKET`, `GCP_STORAGE_PREFIX`, `RAG_SYNC_ON_STARTUP`, `RAG_ADMIN_USERS`, `AI_KNOWLEDGE_RETRIEVAL` | `true`, `gcs`, `currency-analyze`, `knowledge`, `true`, empty, `vector` |
| **Embeddings Cache** | `AI_EMBEDDING_MODEL_URI`, `AI_EMBEDDING_TOKENIZER_URI`, `AI_EMBEDDING_CACHE` | HuggingFace MiniLM quantized ONNX -> `~/.cache/currency-analyzer/embeddings` |
| **MCP Client** | `MCP_CLIENT_ENABLED`, `MCP_CLIENT_INITIALIZED`, `APP_MCP_CLIENT_ENABLED`, `APP_MCP_COINGECKO_ENABLED` | `false`, `false`, `false`, `false` |
| **Market Sync** | `MARKET_OHLC_BACKFILL_DAYS`, `MARKET_INCREMENTAL_SYNC_ENABLED` | `3650`, `true` |
| **Pub/Sub & Alerts** | `PUBSUB_ENABLED`, `PUBSUB_PUSH_AUDIENCE`, `PUBSUB_PUSH_SERVICE_ACCOUNT`, `PUBSUB_ALERTS_TOPIC`, `RESEND_API_KEY`, `ALERT_WEBHOOK_URL` | `false`, empty |
| **Auth** | `AUTH_REGISTRATION_ENABLED`, `SESSION_COOKIE_SECURE` | `true`, `false` |

If the first MiniLM ONNX model download is unavailable offline, AskAI falls back to keyword search (`AI_KNOWLEDGE_RETRIEVAL=keyword` skips the download altogether).

## Cloud Run Deployment & SonarQube Cloud

- **Cloud Run (`.github/workflows/deploy-cloud-run.yml`):** Builds the Docker image (`Dockerfile`) with the quantized MiniLM ONNX model pre-baked into `/app/models/embeddings`, deploys `currency-analyzer-java` to Cloud Run (`2 vCPU / 2 GiB`, `--min-instances=0`, `--max-instances=1`), connects via Cloud SQL PostgreSQL Socket Factory, injects `DATABASE_PASSWORD` and `DEEPSEEK_API_KEY` from Secret Manager, enables AskAI quotas (`100` req/day, `200000` tokens/day, `$5.00` global daily cap) and CoinGecko MCP (`vars.MCP_CLIENT_ENABLED`, `vars.APP_MCP_CLIENT_ENABLED`, `vars.APP_MCP_COINGECKO_ENABLED`), and polls `/actuator/health/readiness`.
- **SonarQube Cloud:** Set the repository secret `SONAR_TOKEN` for project `cychengming_currency-analyzer-java` (`org: cychengming`) and keep SonarCloud **Automatic Analysis** off so `.github/workflows/ci.yml` uploads JaCoCo coverage and waits for the quality gate.

## Import Legacy SQLite Data

Stop writes to the Flask application before taking the final snapshot, then run `LegacySqliteImporter` in CLI mode:

```powershell
java -jar target\currency-analyzer-java-0.1.0-SNAPSHOT.jar `
  --spring.main.web-application-type=none `
  --app.legacy-import.enabled=true `
  --source=C:\path\to\currency_monitor.db
```

The importer opens SQLite read-only, copies application tables in one transaction, skips existing keys on retry, and resets PostgreSQL identity sequences (treating naive legacy timestamps as UTC).

## Documentation

- [System architecture summary & decision log (ADR)](docs/SYSTEM_ARCHITECTURE_AND_DECISIONS.md)
- [5-Stage trading workstation roadmap](docs/TRADING_WORKSTATION_ROADMAP.md)
- [AI chat & RAG architecture review](docs/AI_RAG_ARCHITECTURE_REVIEW.md)
- [AI assistant design and estimate](docs/AI_ASSISTANT_MODULE.md)
- [GCS RAG implementation summary](docs/GCS_RAG_IMPLEMENTATION_SUMMARY.md)
- [GCS RAG pipeline plan](docs/GCS_RAG_PIPELINE_PLAN.md)
- [GCS + Pub/Sub RAG sync plan](docs/GCS_PUBSUB_RAG_SYNC_PLAN.md)
- [GCP Cloud Run deployment plan](docs/GCP_CLOUD_RUN_DEPLOYMENT_PLAN.md)
- [GCP Pub/Sub alert pipeline plan](docs/GCP_PUBSUB_ALERT_PIPELINE_PLAN.md)
- [User role & RBAC design](docs/USER_ROLE_RBAC_DESIGN.md)
- [Java migration plan](docs/JAVA_REFACTOR_PLAN.md)
- [Implementation status](docs/IMPLEMENTATION_STATUS.md)
