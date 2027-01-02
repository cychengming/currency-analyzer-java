# Changelog

## [1.1.1](https://github.com/cychengming/currency-analyzer-java/compare/v1.1.0...v1.1.1) (2027-01-02)


### Bug Fixes

* **security:** close open CodeQL alerts, remove dead JS stubs, and clear deprecation warnings ([9b12c1f](https://github.com/cychengming/currency-analyzer-java/commit/9b12c1f306367a46583116f8ad6d7e7aff971e72))
* **security:** close open CodeQL alerts, remove dead JS stubs, and clear deprecation warnings ([6cb93e6](https://github.com/cychengming/currency-analyzer-java/commit/6cb93e6080a57ce7e8a888b8f63abcfbd5392ad2))


### Code Refactoring

* **domain:** promote trade and alert models with typed enums ([#66](https://github.com/cychengming/currency-analyzer-java/issues/66)) ([076b635](https://github.com/cychengming/currency-analyzer-java/commit/076b6357c742908739bf1611d0bfe5ef2550f9c7))
* **marketdata:** extract MarketHttpClient, YahooFinanceClient, and FrankfurterFxClient from MarketDataService ([#65](https://github.com/cychengming/currency-analyzer-java/issues/65)) ([df45055](https://github.com/cychengming/currency-analyzer-java/commit/df450555c58e74e12afb1bfe8838c8606b1bf790))

## [1.1.0](https://github.com/cychengming/currency-analyzer-java/compare/v1.0.0...v1.1.0) (2026-12-31)


### Features

* **ha:** harden alert delivery atomicity, RAG recovery staleness, Yahoo 429 cooldown, and WS jitter ([f464124](https://github.com/cychengming/currency-analyzer-java/commit/f464124176a6730794078699ee6d5081a8bfff05))
* **ha:** harden alert delivery atomicity, RAG recovery staleness, Yahoo 429 cooldown, and WS jitter ([cf5f81c](https://github.com/cychengming/currency-analyzer-java/commit/cf5f81c29b731171d0fff85a824b4b11110edd0b))
* **market:** stream metals, pipette precision, and live WS status in Markets panel ([a5eda31](https://github.com/cychengming/currency-analyzer-java/commit/a5eda31fdf87b54cb8f52a289116ec186cb4face))
* **market:** stream metals, pipette precision, and live WS status in Markets panel ([2ae4706](https://github.com/cychengming/currency-analyzer-java/commit/2ae470691c87d160091f6c32b17188f658f57906))


### Bug Fixes

* **security:** keep live targets GET read-only, sanitize sync logs, and add Chart.js SRI ([8461518](https://github.com/cychengming/currency-analyzer-java/commit/84615183724ed6d976832972e9b6689052583f26))


### Performance Improvements

* enable HTTP compression, pg_trgm index scans, JDBC batching, and parallel RAG ([cb2b500](https://github.com/cychengming/currency-analyzer-java/commit/cb2b5003e231d94399ac1fed6fd4a6ac21d9197d))
* Tier 1 hot-path performance optimizations and architecture audit ([2e12808](https://github.com/cychengming/currency-analyzer-java/commit/2e12808e72878733c3f1f9a8c734fbc5e782658f))

## 1.0.0 (2026-12-22)


### Features

* add DeepSeek AI assistant chat ([aa6f578](https://github.com/cychengming/currency-analyzer-java/commit/aa6f578fabebbaf66908f05a2d8005d078a549f3))
* **ai-ui:** add Gemini-style live activity header, tool-call timeline, and persisted tool history ([bb9a227](https://github.com/cychengming/currency-analyzer-java/commit/bb9a2270b70a56478989e9095b418352d94272b2))
* **ai:** add enterprise MCP client gateway and architecture docs ([abc584a](https://github.com/cychengming/currency-analyzer-java/commit/abc584a03851b033320f4a9102a52bcab76dec13))
* **ai:** add enterprise MCP client gateway with allowlist, circuit breaker, and docs ([cdf5eff](https://github.com/cychengming/currency-analyzer-java/commit/cdf5effb0f8956dfbbd0a01496eb39d97f998031))
* **ai:** add P1-P3 context compaction, FinOps limits, audit metadata, and Prometheus metrics ([9565d97](https://github.com/cychengming/currency-analyzer-java/commit/9565d97829c7f3c82c364a51aad390975e5a77e6))
* **ai:** add ta4j/hipparchus quant tools, position sizing, and retire legacy tools ([9c54d13](https://github.com/cychengming/currency-analyzer-java/commit/9c54d13b4c6280005c8804ce5344729fd9e0a318))
* **ai:** add ta4j/hipparchus quant tools, position sizing, and retire legacy tools ([c9052e8](https://github.com/cychengming/currency-analyzer-java/commit/c9052e85e06679d53872def9894ef66ce466da0c))
* **ai:** enterprise hardening P1-P3 (compaction, FinOps limits, audit, metrics) ([60cb03a](https://github.com/cychengming/currency-analyzer-java/commit/60cb03a57b99c4348d166bc6d82458ee226e7c24))
* **ai:** log the sampling temperature chosen for each turn ([e87afc7](https://github.com/cychengming/currency-analyzer-java/commit/e87afc72023203a269855f4cbc174e9df0272d94))
* **ai:** recover leaked DeepSeek DSML tool calls and add user-scoped Alerts 2.0 tools ([e927dce](https://github.com/cychengming/currency-analyzer-java/commit/e927dceef2d7320789acbd4218688fb7f15db41f))
* **ai:** recover leaked DeepSeek DSML tool calls and add user-scoped Alerts 2.0 tools ([9bd466d](https://github.com/cychengming/currency-analyzer-java/commit/9bd466de13664900c30f9b24c35ac6584bd1df89))
* **ai:** redesign assistant drawer with conversation delete, rename, and history panel ([9a0ba9c](https://github.com/cychengming/currency-analyzer-java/commit/9a0ba9c3f07bc53395f815caec28cc4efac01393))
* **ai:** redesign assistant drawer with conversation delete, rename, and history panel ([7f70a86](https://github.com/cychengming/currency-analyzer-java/commit/7f70a8643555135f8b52d47aeef4a208f2849ac3))
* **ai:** set explicit temperature for quote and explanation turns ([9637d2e](https://github.com/cychengming/currency-analyzer-java/commit/9637d2ec6833159d760b1f4b8bdb333d117c8f1f))
* **ai:** shorten new chat titles and add a model picker ([8b21669](https://github.com/cychengming/currency-analyzer-java/commit/8b21669b8359d9c842fa28f7bc7de516be8a1dae))
* **ai:** wire lazy CoinGecko Streamable HTTP MCP for Cloud Run and polish chat UI ([8c10cd4](https://github.com/cychengming/currency-analyzer-java/commit/8c10cd48213341ea7859979a6a50d71cfaacd104))
* **alerts:** add per-user multi-rule alerts v2 engine and API ([e600761](https://github.com/cychengming/currency-analyzer-java/commit/e60076199bddfc2ca17b68ffe4f1385e1145daa2))
* **alerts:** add per-user multi-rule alerts v2 engine and API ([7f0b1ba](https://github.com/cychengming/currency-analyzer-java/commit/7f0b1baae51756e75d2266fd6da8fb5e88a8cd74))
* answer with Spring AI tools and meaning search ([0ee9106](https://github.com/cychengming/currency-analyzer-java/commit/0ee91069d0947ff3045f6c0b41f9011903a5b1ef))
* **auth:** 3-tier RBAC, admin user management & single-use invite codes ([304f0f7](https://github.com/cychengming/currency-analyzer-java/commit/304f0f7491d30c30a86f8833bfb6c1c9a7a57789))
* **auth:** add 3-tier RBAC, admin user management, and single-use invite codes ([cba846e](https://github.com/cychengming/currency-analyzer-java/commit/cba846e35ce4d72b3ad3ee8f91bfea5e43c8bd2d))
* cache live rates in-process with Caffeine ([cf4cef3](https://github.com/cychengming/currency-analyzer-java/commit/cf4cef30b359a9a8849fa5907f38769f87b58fe7))
* **deploy:** prepare Cloud Run, Cloud SQL socket factory, multi-stage Dockerfile, and GitHub Actions CD ([b1d6b1a](https://github.com/cychengming/currency-analyzer-java/commit/b1d6b1a19af1bfb0a6c80948b7c9857a81939f8a))
* **deploy:** prepare Cloud Run, Cloud SQL socket factory, multi-stage Dockerfile, and GitHub Actions CD ([7bdc9b6](https://github.com/cychengming/currency-analyzer-java/commit/7bdc9b6af686327e2b7fdc914408bcb3ea796f77))
* ground the assistant in the investment notes ([461d98c](https://github.com/cychengming/currency-analyzer-java/commit/461d98c325cba0acff5340600f450e89d4f3848a))
* initialize Java Spring Boot migration foundation ([18b817c](https://github.com/cychengming/currency-analyzer-java/commit/18b817c5e1e5a9cb473da998836b0d00bb9434bf))
* let the assistant panel be resized ([ec84747](https://github.com/cychengming/currency-analyzer-java/commit/ec84747e456b9fba1dedc8d348afee52444a4a8a))
* let the assistant read rates, history, alerts, and forecasts ([4bcf558](https://github.com/cychengming/currency-analyzer-java/commit/4bcf5587cb0580f4321ccd95c3f04400fdd34169))
* **marketdata:** use Yahoo intraday regularMarketPrice for live rates with Frankfurter fallback and proxy support ([7512a20](https://github.com/cychengming/currency-analyzer-java/commit/7512a207364fdea52e44f0c8923dcadccb49a199))
* **marketdata:** use Yahoo primary for FX history with TreeMap dedup and Caffeine cache ([aa6acc5](https://github.com/cychengming/currency-analyzer-java/commit/aa6acc5ecb4bd89e52394bbbae18bea8ff5b643c))
* **market:** push live rates over an authenticated WebSocket ([635eab4](https://github.com/cychengming/currency-analyzer-java/commit/635eab4cd8bbfe89501efe4d2d81a94fc796a7ea))
* **market:** stream FX from Tiingo and push user alerts ([e85ed26](https://github.com/cychengming/currency-analyzer-java/commit/e85ed26d4e8425e3ff31081644228363bf776eaf))
* **pubsub,alerts:** add OIDC-secured Pub/Sub monitoring tick and alert notification pipeline ([e3194d4](https://github.com/cychengming/currency-analyzer-java/commit/e3194d4585fa8c6d9da73fab86e8f54b85a3e98e))
* **pubsub,alerts:** add OIDC-secured Pub/Sub monitoring tick and alert notification pipeline ([cf5d021](https://github.com/cychengming/currency-analyzer-java/commit/cf5d0213099a9877557da5a3d2e4f67e6fac70a8))
* **quant,rag:** implement Milestone 1 5-stage master pipeline, incremental OHLC sync, and Desk Scenario SOPs ([796a96f](https://github.com/cychengming/currency-analyzer-java/commit/796a96f68d05be642f70936ad894b2578d973e60))
* **quant,rag:** Milestone 1 — 5-stage master pipeline, post-close incremental OHLC sync & Desk Scenario SOPs ([f4356b6](https://github.com/cychengming/currency-analyzer-java/commit/f4356b6e5cb39ca84a473e163fc3bde295705388))
* **rag,pubsub:** add GCS Pub/Sub event-driven RAG document sync ([13066c1](https://github.com/cychengming/currency-analyzer-java/commit/13066c1af8dd34fcbffa75da3fdfa070306eb478))
* **rag,pubsub:** add GCS Pub/Sub event-driven RAG document sync ([056fca6](https://github.com/cychengming/currency-analyzer-java/commit/056fca6df3197020702d2ecb671e055e50c62820))
* **rag:** add GCS document storage and persistent pgvector RAG pipeline ([46269af](https://github.com/cychengming/currency-analyzer-java/commit/46269af8a4d371bcc391c24c12c6e2cbc9af8778))
* **rag:** add GCS document storage and persistent pgvector RAG pipeline ([f01825b](https://github.com/cychengming/currency-analyzer-java/commit/f01825bc32af20391c036836057c37125c66d2ac))
* **rag:** add pg_trgm SQL lexical search, targeted sibling lookup, RRF fusion, and golden eval set ([ab35d52](https://github.com/cychengming/currency-analyzer-java/commit/ab35d523c85fd4378664e9a3569efe368aca5cce))
* **rag:** record 2026-11-26 AI/RAG audit and implement Phase 1 hardening ([458d97a](https://github.com/cychengming/currency-analyzer-java/commit/458d97a9fa2dc85a4a6267b892604ba3624909ac))
* **rag:** record 2026-11-26 AI/RAG audit and implement Phase 1 hardening ([7b75b53](https://github.com/cychengming/currency-analyzer-java/commit/7b75b5346897dd243bc80340d1c2dd7c34697f5b))
* **security:** disable public registration on Cloud Run, add login rate limiter, and fix ONNX pre-bake flag ([675d111](https://github.com/cychengming/currency-analyzer-java/commit/675d111381ccd600b358024712e68b8bc920a817))
* **security:** disable public registration on Cloud Run, add login rate limiter, and fix ONNX pre-bake flag ([e217de7](https://github.com/cychengming/currency-analyzer-java/commit/e217de7d8321a11b77af06360237b789063d1a1a))
* show the model thought process in chat ([4ce3ec4](https://github.com/cychengming/currency-analyzer-java/commit/4ce3ec441f79227022bdbf26a9b923fba3da374f))
* **ui:** add Binance-style universal app shell and Alerts 2.0 workspace ([6758f84](https://github.com/cychengming/currency-analyzer-java/commit/6758f84b67645df6283353df9c97a35d261dd91a))
* **ui:** add Binance-style universal app shell and Alerts 2.0 workspace ([02084c6](https://github.com/cychengming/currency-analyzer-java/commit/02084c6046c4dd1cfc0c743047c9bd3ad2669e1a))
* **ui:** display live WebSocket price and 24h price change on Markets view ([cba110f](https://github.com/cychengming/currency-analyzer-java/commit/cba110f483375b8b78e75f30642777362b10035f))
* **ui:** display live WebSocket price and 24h price change on Markets view ([7f3e986](https://github.com/cychengming/currency-analyzer-java/commit/7f3e9866398a0d1d2611b6081ec8f9e24a106491))
* **workstation:** deliver Milestone 2 Strategy Lab 5-stage arena, paper trade journal, and live Master target sheet ([1faea42](https://github.com/cychengming/currency-analyzer-java/commit/1faea4210e02c8d7d3260fe6719b137aeadaf2f2))
* **workstation:** Milestone 2 Strategy Lab 5-Stage Arena, Paper Trade & Live Master Target Sheet ([025282e](https://github.com/cychengming/currency-analyzer-java/commit/025282ecb870f52133bd682ac3b346fa30ef4a11))


### Bug Fixes

* **ai:** clear Sonar reliability findings on the new usage path ([75dc1d3](https://github.com/cychengming/currency-analyzer-java/commit/75dc1d3d652480f6f2ef9fdeeeeeef4e1bcd1a9b))
* **ai:** DeepSeek Pro model ID, Phase 1 RAG/chat fixes, and alert UI confirmation ([1cd2d1e](https://github.com/cychengming/currency-analyzer-java/commit/1cd2d1e991450a47d23235c4b32455eae284fb3d))
* **ai:** harden MCP client write guard, schema caps, discovery timeout, and circuit breaker ([6871914](https://github.com/cychengming/currency-analyzer-java/commit/6871914032233dfa889da7eb360d4ecc31d1b3a3))
* **ai:** resolve DeepSeek Pro model ID, Phase 1 RAG/chat fixes, and UI alert confirmation ([98007e9](https://github.com/cychengming/currency-analyzer-java/commit/98007e90b655531360cee9cda605d60dd205040f))
* **ai:** separate retrieved context, rewrite follow-ups, and meter usage ([bdec540](https://github.com/cychengming/currency-analyzer-java/commit/bdec540e9f0275ab21d95c4a02472c86c2507bc7))
* **alerts:** use OffsetDateTime.ofInstant directly in insertUserAlert (Sonar S2259) ([44ea142](https://github.com/cychengming/currency-analyzer-java/commit/44ea1423e927c212de3e09ab3a40a375dff78467))
* **auth,build:** return 409/401 in AuthController catch blocks and configure Mockito byte-buddy agent ([358535e](https://github.com/cychengming/currency-analyzer-java/commit/358535e0f65585a84b14ec28e78e80f5938b0d3a))
* **auth,deploy:** add HMAC persistent session cookie and bound 1 GiB Cloud Run memory ([8524473](https://github.com/cychengming/currency-analyzer-java/commit/85244738fcccf210ff03836c2459a0f285ee0c68))
* **auth,deploy:** persistent HMAC session cookie & 1 GiB Cloud Run cold-start tuning ([6a291ed](https://github.com/cychengming/currency-analyzer-java/commit/6a291ed6c29a296b4f255c8be563e4b06feadb55))
* **auth:** remove redundant null check flagged by Sonar S2583 ([611dfbf](https://github.com/cychengming/currency-analyzer-java/commit/611dfbffdf39e579c23193547c5baa6b508f8c5e))
* **ci:** fall through when the Maven wrapper wget fails ([ca0119e](https://github.com/cychengming/currency-analyzer-java/commit/ca0119e0b58cdc1fe899c3152ef7d86165041072))
* **ci:** make Maven wrapper executable ([e2ab43b](https://github.com/cychengming/currency-analyzer-java/commit/e2ab43b4eb5e7c577479aa9fc2bf3c8f5116cab8))
* **ci:** pin third-party GitHub Actions to full commit SHAs (Sonar S7637) ([b44c1db](https://github.com/cychengming/currency-analyzer-java/commit/b44c1dba2053cd3dd80235eb9e76b5d80c536d28))
* clear the five Qodana warnings on the pull request ([85ec106](https://github.com/cychengming/currency-analyzer-java/commit/85ec1062ba6ee365ad33f99ddb88ca3b1851fdc9))
* **db:** baseline existing schema before migrations ([87f2f6b](https://github.com/cychengming/currency-analyzer-java/commit/87f2f6ba9d09448e239c1d2a9c0153181593d113))
* **deploy,security:** restore Cloud Run 2 vCPU / 2 GiB and allow SSE async dispatches ([5937cf0](https://github.com/cychengming/currency-analyzer-java/commit/5937cf00a7238e711109ca973c5022d80224b7b0))
* **deploy,security:** restore Cloud Run 2 vCPU / 2 GiB and allow SSE async dispatches ([4be0cbd](https://github.com/cychengming/currency-analyzer-java/commit/4be0cbd12554a25bf4c623bc73c1171cfc8cc1da))
* **deploy:** pin Cloud Run to 1 vCPU and 1 GiB ([30bb057](https://github.com/cychengming/currency-analyzer-java/commit/30bb0574666f77fb8981f5e88b47bcad676f3cb5))
* drop backtracking regexes Sonar flagged ([5f86aa8](https://github.com/cychengming/currency-analyzer-java/commit/5f86aa8ff830beaffead77f3d3c1056673ef291f))
* **flyway:** rename user alert rules migration from V6 to V8 ([02345e6](https://github.com/cychengming/currency-analyzer-java/commit/02345e625ab3ef3e5aaa17b9e0583e0f9a98b38e))
* **flyway:** rename user alert rules migration from V6 to V8 ([b102930](https://github.com/cychengming/currency-analyzer-java/commit/b102930a51c51d581f79eacd6e99759616d367b4))
* give the Maven Sonar scan its Cloud organization ([6e5b1f6](https://github.com/cychengming/currency-analyzer-java/commit/6e5b1f687245ac4305c14035c3121e4a4aeee4e4))
* keep verify green when Sonar automatic analysis is already on ([cfabc93](https://github.com/cychengming/currency-analyzer-java/commit/cfabc93f7b9c0e54910efa9d6454775594668e11))
* let a chat answer finish when the output budget runs out ([e9e0e56](https://github.com/cychengming/currency-analyzer-java/commit/e9e0e56dc0bd3d3de573fb5596b5df02a37f3877))
* make forecast migration compatible with legacy tables ([9760231](https://github.com/cychengming/currency-analyzer-java/commit/97602316071fbf632602c562f7bc85dd7445dcf3))
* mark the knowledge library constructor Spring should use ([04c6d8a](https://github.com/cychengming/currency-analyzer-java/commit/04c6d8a1a398a9ecfa7059f4f766257ba65698b5))
* **market,alerts:** harden Tiingo stream liveness, alert coalescing, and WebSocket push ([8185e6d](https://github.com/cychengming/currency-analyzer-java/commit/8185e6d16f2e9be9b8c8bfd3719893c128bfcdb3))
* **market:** keep the Yahoo poll while post-close sync stays off @Scheduled ([1e72b87](https://github.com/cychengming/currency-analyzer-java/commit/1e72b87f810b603305e181fb1d73aa9f6e4e1bde))
* **market:** make Tiingo reconnects atomic and cover the session loop ([b6a130d](https://github.com/cychengming/currency-analyzer-java/commit/b6a130d5655db4476343145b093ba5e79462345f))
* **market:** mark the live-rate broadcaster constructor for Spring ([d4617ff](https://github.com/cychengming/currency-analyzer-java/commit/d4617ffc7fbfe16966649e5e0dd09f0d1e1ae40e))
* **market:** trigger post-close OHLC sync from OIDC Pub/Sub push ([7115352](https://github.com/cychengming/currency-analyzer-java/commit/7115352ea3f9fe9f8a4cd5e0deea294e50158cb2))
* **quant:** resolve SonarCloud S8696 DayOfWeek and S1845 identifier issues ([4503311](https://github.com/cychengming/currency-analyzer-java/commit/4503311ab6d9c903572075f1aeb7eab87a0e72cf))
* **rag:** address PR [#7](https://github.com/cychengming/currency-analyzer-java/issues/7) review blockers (race guard, prefix scope, admin auth, CJK budget, pruning, startup sync) ([7446c3e](https://github.com/cychengming/currency-analyzer-java/commit/7446c3ee20e31e541c90034d3bf678431935b30b))
* **rag:** close remaining PR [#7](https://github.com/cychengming/currency-analyzer-java/issues/7) review gaps ([c180a0f](https://github.com/cychengming/currency-analyzer-java/commit/c180a0f819df4b0fd7d32a78617b723ab8c3b21e))
* **rag:** resolve SonarCloud reliability issues and raise new-code coverage above 80% ([1184e27](https://github.com/cychengming/currency-analyzer-java/commit/1184e273edf5ecb1ebe652b7346c1815ddd2e6c3))
* **rag:** stop logging the request prefix during prune ([5371489](https://github.com/cychengming/currency-analyzer-java/commit/537148960e13a1f45b9705157588cafa94178b5e))
* **rag:** use static SQL constants for pg_trgm lexical and sibling queries (Sonar S2077) ([b4f553c](https://github.com/cychengming/currency-analyzer-java/commit/b4f553c7ede3f0450c99febdc47c31957075e271))
* restore market data and dashboard chart loading ([d76f73a](https://github.com/cychengming/currency-analyzer-java/commit/d76f73ae1bfaf8426e2210b773717584d7e36ec2))
* retry when DeepSeek spends the answer budget on reasoning ([d60a0aa](https://github.com/cychengming/currency-analyzer-java/commit/d60a0aa4950b3af35d369a1321bd976d3f1b5602))
* **security:** document stateless OIDC CSRF exemption for Sonar S4502 ([4aba42b](https://github.com/cychengming/currency-analyzer-java/commit/4aba42b8318659449be0ef8cb635e2c8e2276265))
* **security:** scope Pub/Sub CSRF exemption to /internal/pubsub/** (Sonar S4502) ([5331799](https://github.com/cychengming/currency-analyzer-java/commit/53317992bfa57760455af8ceb41fe62d0f501b7a))
* **storage:** confine object list prefixes to one directory ([a28cab4](https://github.com/cychengming/currency-analyzer-java/commit/a28cab49fb7627b34be9febb4088587ddfaa0217))
* **ui,marketdata,alerts:** hide duplicate login tab, fix Yahoo daily change, and add alerts/monitoring APIs ([4ad4d6f](https://github.com/cychengming/currency-analyzer-java/commit/4ad4d6fe5675f115ae0678439ea24639516a0eff))
* **ui,marketdata,alerts:** hide duplicate login tab, fix Yahoo daily change, and add alerts/monitoring APIs ([ceb8055](https://github.com/cychengming/currency-analyzer-java/commit/ceb805513adf50498bda062e6656cf5b2ffa7ea7))
* **ui:** stop using socket text as a quote property name ([b987ecd](https://github.com/cychengming/currency-analyzer-java/commit/b987ecdd1c50789637a02e08d2879dc70c2c4036))
