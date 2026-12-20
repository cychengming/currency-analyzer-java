# Implementation Status

**Last Updated:** 2026-11-30  
**Current Status:** Milestones 1 & 2 merged to `master`; Enterprise MCP Client Gateway ([PR #28](https://github.com/cychengming/currency-analyzer-java/pull/28)) implemented on `feat/enterprise-mcp-client-gateway`.

---

## Completed

### Platform, Auth & RBAC (`V1`, `V9`)
- Built the Java 25 and Spring Boot 4.1.2 Maven application with JaCoCo coverage and SonarQube Cloud / Qodana quality gates.
- Configured Flyway schema management across `src/main/resources/db/migration/` (`V1`–`V5`, `V8`–`V11`) and PostgreSQL-only `pgvector` / `pg_trgm` migrations in `src/main/resources/db/postgresql-migration/` (`V6`–`V7`).
- Implemented persistent database-backed HTTP sessions, CSRF protection (`X-XSRF-TOKEN`), and login attempt rate limiting (`LoginAttemptLimiter`).
- Added `ADMIN`, `MEMBER`, and `VIEWER` roles, invite-code gated registration (`AUTH_REGISTRATION_ENABLED`), `RAG_ADMIN_USERS` allowlist, and Flask PBKDF2 password verification with upgrade-on-login.
- Implemented transactional read-only SQLite import (`LegacySqliteImporter`) preserving legacy timestamps as UTC.

### Markets & Market Data (`V10`)
- Added cached live spot quotes alongside PostgreSQL daily OHLC (`ohlc_history`) and central-bank policy-rate (`policy_rate_history`) tables with a bundled `2007–2026` G10 + metals seed (`policy-rates.csv`).
- Implemented post-New-York-close incremental delta synchronization (`IncrementalOhlcSyncService`) triggered by OIDC Pub/Sub push (`/internal/pubsub/ohlc-post-close-sync`) with lazy read-through backfill (`MARKET_OHLC_BACKFILL_DAYS=3650`).
- Shipped the interactive `Markets` workspace (`src/main/resources/static`) with pair search and financial charting.

### 5-Stage Quant Pipeline & Strategy Lab
- Implemented the pure-Java anti-leakage `FxMasterPipelineRunner` (`ta4j-core 0.29.0`, `hipparchus-stat 4.0.3`):
  - `CarverAqrSignalEngine`, `DonchianBreakoutSignalEngine`, and `DruckenmillerRateImpulseSignalEngine`.
  - `VolatilityTargetRiskSizer` with rebalance inertia, currency exposure bounds, and `DrawdownAndVolSpikeOverlay`.
  - `ExecutionAndCarrySimulator` (`t+1` Open fills with spread/slippage and Wednesday `3x` carry rollover).
  - `PortfolioLedger` decomposing USD equity attribution into Spot P&L, Carry P&L, and Friction Cost.
- Added single-pair `RuleBacktestEngine` (`/api/backtest`), Master Arena (`/api/pipeline/backtest`), live target sheet (`/api/pipeline/targets/live`), and the `Strategy & AI Lab` workspace.

### Paper Trade & Risk Journal (`V11`)
- Implemented owner-scoped paper-trade diary APIs (`/api/trade/**`), live daily risk-budget summary (`/api/trade/summary`), and per-user `daily_risk_limit_pct` settings (`GET/PUT /api/trade/settings`), enforcing read-only access for `VIEWER` accounts.

### Alerts & GCP Pub/Sub (`V8`)
- Implemented user-scoped alert rules (`cross_above`, `cross_below`, `pct_move`, `ma_crossover`), personal alert inbox, and top-bar unread bell popover.
- Added OIDC-authenticated Pub/Sub push endpoints (`/internal/pubsub/monitoring-tick`, `/internal/pubsub/ohlc-post-close-sync`, `/internal/pubsub/alert-notify`, `/internal/pubsub/gcs-rag-sync`) and Resend email / webhook delivery with cooldowns (`ALERT_COOLDOWN_SECONDS`).

### Hybrid RAG Knowledge Base (`V5–V7`)
- Implemented `.md`/`.txt` guide, 1-page strategy card, and scenario SOP storage backed by GCS (`STORAGE_PROVIDER=gcs`) or local disk (`STORAGE_PROVIDER=local`).
- Added chunking and local quantized multilingual ONNX embedding (`paraphrase-multilingual-MiniLM-L12-v2`, `384-d`) indexed with PostgreSQL `pgvector` HNSW + `pg_trgm` hybrid retrieval, startup and Pub/Sub sync, and the admin `Knowledge` workspace.

### AI Assistant (AskAI) & Enterprise MCP Client Gateway (`V2`, `V4`)
- Implemented DeepSeek streaming SSE chat via Spring AI `2.0.2` (`AI_ASSISTANT_ENABLED`), persisted conversations, reasoning and tool-call timelines, DSML sanitization, `RetrievalIntentGate`, and daily request, token, and USD cost limits.
- Exposed 11 built-in deterministic Java `@Tool`s (`get_live_rates`, `get_historical_series`, `compare_pairs`, `analyze_pair_technicals`, `calculate_position_size`, `get_settings`, `search_notes`, `list_my_alert_rules`, `get_my_alert_inbox`, `create_alert_rule`, `update_alert_rule_status`).
- Added the fail-closed `com.currencyanalyzer.ai.mcp.client` gateway:
  - Off by default locally (`MCP_CLIENT_ENABLED=false`, `APP_MCP_CLIENT_ENABLED=false`, `toolcallback.enabled=false`), with lazy read-only CoinGecko Streamable HTTP MCP pre-wired for Cloud Run (`MCP_CLIENT_INITIALIZED=false`).
  - Explicit `allowed-tools` allowlist (ignoring `*`), `mcp_<server>__<tool>` namespacing, fail-closed `readOnlyHint` + write-verb guard, bounded description (`1024` chars) and schema (`4096` chars) sanitization, `3s` discovery timeout (`300s` cache / `30s` failure backoff), semaphore bulkhead, generation-guarded circuit breaker, OWASP LLM01 `"untrusted": true` response envelope, and `ROLE_ADMIN` endpoints (`GET /api/ai/mcp/servers`, `POST /api/ai/mcp/servers/refresh`).

### Deployment & Quality Gates
- Configured Google Cloud Run (`2 vCPU / 2 GiB`, `--min-instances=0`, `--max-instances=1`), Cloud SQL PostgreSQL Socket Factory, Secret Manager secrets (`DATABASE_PASSWORD`, `DEEPSEEK_API_KEY`), and pre-baked MiniLM ONNX model in `Dockerfile`.
- Configured GitHub Actions `Java CI` (`verify` + `SonarQube Cloud` + JaCoCo) and `Qodana` workflows.

---

## Next / Planned

- **AI Assistant PR 2 (`V12`):** Parent-Child ("Small-to-Big") RAG chunking, local ONNX cross-encoder reranker (`Xenova/bge-reranker-base`), structured `[1]..[n]` citations, and moving `/internal/pubsub/gcs-rag-sync` ONNX embedding onto a bounded platform thread pool.
- **AI Assistant PR 3 & Milestone 3 (`V13`):** Token-budgeted context assembly, async rolling conversation summaries, human-in-the-loop action confirmations (`A5`), and in-app desk skills (`/pre-trade-check`, `/morning-brief`, `/journal-review`).
- **AI Assistant PR 4 & Milestone 4 (`V14`):** Spring AI MCP Server (`/mcp`) with SHA-256 scoped `user_api_tokens` Bearer security chain and `Settings` token management UI.

---

## Operational & Compatibility Notes

- Default Spring Boot server port is `5000` (`PORT=8080` in `Dockerfile` and Cloud Run; `18081` host mapping via `compose.yaml`).
- Readiness probe uses `/actuator/health/readiness`; Prometheus scrapes `/actuator/prometheus` or `/metrics`.
- Static frontend assets remain served under `/static/...`.
- Protected state-changing browser requests require CSRF verification via `X-XSRF-TOKEN`.
