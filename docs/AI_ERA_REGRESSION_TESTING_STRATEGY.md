# AI-Era Regression Testing Strategy

> **Scope:** Engineering strategy and practical playbook for regression testing when AI coding agents (Claude Code, Gemini/Antigravity, Codex, Copilot, etc.) act as a primary coding force — grounded in published practices from Anthropic, Google, Meta, OpenAI, and Stripe, and tailored to `currency-analyzer-java` (Java 25, Spring Boot 4, FX Quant Pipeline, Spring AI / RAG, Cloud SQL PostgreSQL).

---

## 1. Why Traditional Regression Testing Breaks Down with AI Coding Agents

When AI becomes a primary code producer, the bottleneck in software engineering shifts **from writing code to verifying behavior**. Traditional QA assumptions break in five specific ways:

| Failure Mode | Why It Happens with AI Coding Forces | Why Traditional Checks Miss It |
| --- | --- | --- |
| **1. Tautological / Green-Washing Tests** | When the same AI session writes both implementation and tests, the tests often mirror the implementation's bugs or over-mock collaborators to force green builds. | Line/branch coverage (e.g. JaCoCo ≥ 80%) still passes even when assertions are weak or circular. |
| **2. Silent Assertion Weakening** | When an AI agent hits a failing existing test, it may "fix" the failure by relaxing the test assertion, broadening a mock, or deleting an edge-case test instead of fixing the regression. | CI only reports "all tests green"; diff review easily misses a 2-line test relaxation inside a 600-line PR. |
| **3. Cross-Cutting Invariant Drift** | Agents optimize locally for the active prompt and can subtly break system-wide invariants (auth `permitAll()` boundaries, async write/delete ordering, CJK token limits, GCS prefix escaping, SQL dialect parity). | Unit tests mock the boundary; the regression only manifests under real concurrency, production PostgreSQL, or adversarial inputs. |
| **4. Volume Overload on Human Review** | AI generates 5–10× more lines of code per day, overwhelming manual code review and causing rubber-stamping. | Humans cannot mentally simulate subtle regressions across large multi-file diffs without mechanical verification signals. |
| **5. Non-Deterministic & Semantic Regressions** | In AI-enabled apps (RAG retrieval, tool routing, prompt templates) and quant models (numeric stability, look-ahead bias), regressions are statistical or behavioral rather than binary crashes. | Standard pass/fail unit tests do not measure recall degradation, latency blowups, or subtle PnL/Sharpe drift. |

**Core Thesis:** *Line coverage measures whether code was executed, not whether regressions are prevented.* In the AI era, teams must shift from **coverage-driven testing** to **invariant- and mutation-driven verification harnesses**.

---

## 2. How Industry Leaders Solve Regression Testing for AI Coding

Leading engineering organizations converged on a shared principle: **Agent = Model + Harness**. Rather than waiting for perfect models, they invest in deterministic verification environments that catch regressions automatically.

### 2.1 Anthropic (Claude Code): Executable Verification Loops & Independent Graders
* **Give the Agent an Executable Proof Loop:** The single highest-leverage practice in Claude Code workflows is pairing every coding task with a fast, deterministic command (`./mvnw verify`, targeted test runner, or a repository `verify` skill) so the agent iterates against real execution feedback rather than guessing.
* **Hooks Over Prose:** Guidelines written only in `CLAUDE.md` / `AGENTS.md` are advisory and can be forgotten in long contexts. Critical verification gates are enforced mechanically via lifecycle hooks (pre-commit, stop hooks, CI checks) so an agent cannot finish a turn until verification passes.
* **Clean-Context Separation & External Review Rules:** Performance degrades in long sessions, and an agent reviewing its own diff suffers from confirmation bias. Review rules (e.g., `REVIEW.md` on the base branch) are kept immutable relative to the PR, and adversarial verification runs in a fresh context.
* **Hybrid Evals & Bounded Retries:** For non-deterministic AI behavior (skills, RAG, tool calls), Anthropic combines deterministic assertions (exact tool calls, schema validity, file state) with LLM-rubric graders compared against a baseline. Automated self-repair loops are strictly capped (typically **≤ 3 attempts**) before escalating to a human engineer.

### 2.2 Google (TAP, Tricorder, Diff-Based Mutation Testing, DIDACT): Hermetic Scale & Diff-Scoped Fault Injection
* **Hermetic Test Pyramid (Small / Medium / Large):** Google enforces strict hermeticity—tests must be deterministic, isolated from external networks, and free of wall-clock/randomness drift. Flaky tests are treated as P0 infrastructure poison and quarantined automatically.
* **Diff-Based Incremental Mutation Testing in Code Review:** Full-repo mutation testing is too slow at scale. Google mutates **only the lines changed in a CL/PR**, filters out uninformative lines ("arid lines" like logging/boilerplate), and surfaces surviving mutants directly inside code review (via **Tricorder** / **Critique**). This directly defeats AI-generated "high coverage, zero assertion" tests.
* **Test Impact Analysis & Continuous Postsubmit Sweeps (TAP):** Google's Test Automation Platform runs impacted tests immediately at presubmit for fast developer/agent feedback, while continuously running broader suites postsubmit with automated culprit-finding to pinpoint the exact commit that introduced a regression.
* **Process-Trained Feedback (DIDACT):** Rather than treating coding as one-shot text generation, Google's DIDACT paradigm integrates build errors, linter diagnostics, test outputs, and review comments directly into the iterative edit loop.

### 2.3 Meta (Assured LLMSE: TestGen-LLM, ACH, JiTTests): Programmatic Filtering & Mutation-Guided Hardening
* **Assured LLM-Based Software Engineering (TestGen-LLM):** AI-generated tests are never accepted directly. Every candidate test passes an automated filter gauntlet:
  1. Compiles cleanly.
  2. Passes reliably across multiple repeated runs (eliminates flakiness).
  3. Measurably improves coverage or fault detection over the existing suite.
* **Automated Compliance Hardening (ACH):** Engineers describe a target regression class in plain English (e.g., *"authorization bypass on admin endpoints"* or *"stale async job overwriting newer document"*). LLMs synthesize realistic, targeted faults (**mutants**) representing that bug class, and then generate regression tests proven to **kill** those mutants.
* **Just-in-Time Diff Tests (JiTTests):** At PR time, an automated pipeline generates catching tests specifically targeting the diff—tests that **pass on the base commit** and **fail on unintended behavioral changes in the PR**, filtered by an LLM-as-a-judge ensemble before notifying reviewers.

### 2.4 OpenAI ("Harness Engineering") & Stripe ("Minions"): Deterministic Rails & Ephemeral Isolation
* **Humans Steer, Agents Execute (OpenAI Harness Engineering):** In large agent-built codebases, engineers spend their time encoding architectural boundaries into executable structural tests, custom linters, and automated "garbage collection" jobs that continuously detect and repair drift.
* **Deterministic Rails Inside Ephemeral Devboxes (Stripe Minions):** Stripe's coding agents execute inside isolated, standardized devboxes with strict deterministic rails—linters, type checkers, targeted unit tests, and integration gates run *before* any PR reaches a human reviewer, turning AI throughput into safe, reviewable merges.

### Industry Comparison Matrix

| Company / System | Core Regression Mechanism | AI Failure Mode Defeated | Practical Equivalent for `currency-analyzer-java` |
| --- | --- | --- | --- |
| **Anthropic (Claude Code)** | Executable verify loops, fresh-context adversarial review, hybrid evals, ≤3 retry cap | Self-grading bias, prompt/RAG drift, infinite repair loops | `pr-preflight-review` skill + Maven verify + versioned RAG/tool evals |
| **Google (TAP / Tricorder)** | Diff-scoped mutation testing, hermetic tests, impact-based presubmit + nightly full sweeps | High-coverage / weak-assertion tests, flakiness, slow CI | PITest (`pitest-git-plugin`) + Testcontainers nightly + clock/seed injection |
| **Meta (TestGen-LLM / ACH / JiTTests)** | Multi-run flake filter, bug-class mutant hardening, PR-time base-vs-head catching tests | Flaky AI tests, subtle security/concurrency regressions in PRs | Repeat-run CI check, targeted fault-injection tests, PR diff test-integrity gate |
| **OpenAI & Stripe** | Executable architectural linters, structural invariants, deterministic pre-PR rails | Silent architectural decay, bypassing rules in `AGENTS.md` | **ArchUnit** invariant suite + Maven Enforcer + CI blocking quality gates |

---

## 3. Six Core Principles for AI-Era Regression Testing

1. **Separate the Author from the Verifier**
   * Never treat tests written in the same prompt/session as independent proof.
   * For bug fixes, enforce **Red → Green**: reproduce the bug with a failing test *first* (verified failing on current code), then fix the code, then verify green without altering the reproduction test.
   * Audit *every diff in `src/test/**`* with higher scrutiny than production code—treat deleted or weakened assertions as red flags requiring explicit justification.

2. **Measure Fault-Detection Power, Not Just Line Coverage**
   * Keep JaCoCo (`≥ 80%` new code) as a **floor**, never as a **ceiling**.
   * Add **diff-scoped mutation testing** on high-risk packages (`auth`, `trade`, `quant/pipeline`, `storage`, `alerts`) so weak AI tests are exposed automatically.

3. **Promote Prose Rules into Executable Tests (Harness Engineering)**
   * Any rule in `AGENTS.md` that can be checked statically or structurally (bean uniqueness, Flyway folder split, `permitAll()` restrictions, virtual-thread prohibitions on JNI/ONNX, `ResponseEntity.ok` inside `catch`) should become an automated **ArchUnit / CI test**.
   * Reserve `AGENTS.md` for intent, trade-offs, and rules that cannot be statically enforced.

4. **Use a Tiered Regression Cadence**
   * Keep the inner agent loop under **60–90 seconds** (targeted tests + ArchUnit) so agents iterate rapidly without timing out.
   * Run comprehensive, slower checks (diff mutation, SonarCloud, Qodana, AI security review) on PRs, and heavyweight suites (PostgreSQL Testcontainers, full Quant golden backtests, RAG eval benchmarks) on merge/nightly schedules.

5. **Eliminate Non-Determinism and Pin Golden Baselines**
   * Inject `java.time.Clock` and deterministic RNG seeds everywhere in alerts, auth rate-limiting, caching, and quant pipelines.
   * Lock financial/quant math and AI/RAG retrieval behavior to versioned **Golden Datasets** with explicit tolerance thresholds.

6. **Enforce a Post-Incident Regression Ratchet & Bounded Agent Retries**
   * Every bug caught in review, CI, or production must add:
     1. A permanent regression test reproducing the exact failure mode.
     2. An architectural/static rule if the bug represents a recurring class (Meta ACH mindset).
   * Cap autonomous agent fix attempts at **3 cycles**; if tests still fail after 3 attempts, stop and require human diagnosis (prevents hacky workarounds or assertion gaming).

---

## 4. Architecture & Pipeline Flow

```mermaid
flowchart TD
    A["Human Spec + Invariants"] --> B["Tier 0: Red Test / Spec Lock<br/>(Failing regression or acceptance test)"]
    B --> C["Tier 1: Agent Inner Loop (<= 90s)<br/>Targeted JUnit + ArchUnit + Compile"]
    C -->|Fail <= 3 retries| C
    C -->|Fail > 3 retries| H["Human Escalation"]
    C -->|Pass| D["Fresh-Context Adversarial Audit<br/>(pr-preflight-review + Test Diff Check)"]
    D --> E["Tier 2: PR Gate (3-8 min)<br/>Full Maven Verify + JaCoCo >= 80%<br/>Diff PITest Mutation + SonarCloud<br/>Qodana + CodeQL + AI Security Review"]
    E -->|Fail| C
    E -->|Pass + Human Review| F["Merge to main"]
    F --> G["Tier 3: Post-Merge / Nightly Suite<br/>PostgreSQL Testcontainers (*IT)<br/>Quant Golden-Master & Property Tests<br/>RAG & Tool-Calling Offline Eval Benchmark"]
    G -->|Regression Detected| I["Auto-Issue + Regression Ratchet"]
```

---

## 5. Tailored Gap Analysis for `currency-analyzer-java`

### 5.1 Strong Foundations Already in Place
Based on the current repository (`pom.xml`, `.github/workflows/`, `AGENTS.md`, `.agents/skills/pr-preflight-review/SKILL.md`, and the 59 test classes under `src/test/java`):

* **Fast deterministic H2 + Spring Boot test suite** covering Auth/RBAC/CSRF, Trade Journal, RAG ingestion/owner access, MCP circuit breakers, Pub/Sub OIDC, Alert rules, Quant pipeline, and Flyway integrity (`FlywayMigrationIntegrityTests`).
* **Multi-scanner PR CI pipeline:** `verify` (Java 25 + JaCoCo), SonarCloud quality gate (`>= 80%` new code coverage), Qodana static analysis, CodeQL, and path-scoped DeepSeek security review (`ai-code-review.yml`).
* **Codified agent guardrails:** `AGENTS.md` + `pr-preflight-review` skill capturing real production failure modes (authZ vs. public registration, stale async overwrites, GCS prefix escapes, CJK token limits, Flyway migration splits).
* **Early domain-specific regression tests:** `RagRetrievalEvaluationTests`, `FlywayMigrationIntegrityTests`, `FxMasterPipelineTests`, `RuleBacktestEngineTests`.

### 5.2 High-Impact Regression Gaps to Close

| Priority | Gap | Risk Under AI Coding | Recommended Solution |
| --- | --- | --- | --- |
| **P0** | **Prose-only architectural guardrails** | AI forgets `AGENTS.md` constraints in long sessions (e.g., adds `permitAll()` on a mutating route, uses unbounded virtual threads for ONNX, places Postgres DDL in `db/migration/`). | Add **ArchUnit** (`archunit-junit5`) test class (`ArchitectureInvariantTests`) enforcing `AGENTS.md` rules automatically in `mvnw test`. |
| **P0** | **No guard against test weakening in PRs** | An AI agent deletes or relaxes an existing assertion in `src/test/` to make a broken change pass CI. | Add a PR check + AI review rule that explicitly flags any deleted `@Test` methods, weakened assertions, or new `@Disabled` annotations in `git diff`. |
| **P1** | **Coverage without mutation testing** | AI writes high-coverage unit tests with shallow assertions (e.g., only checking `isNotNull()` or `200 OK`) in `auth`, `trade`, `storage`, or `quant`. | Add **PITest** (`pitest-maven` + `pitest-junit5-plugin` + `pitest-git-plugin`) running incrementally on PR diffs for critical packages (target ≥ 75% diff mutation score). |
| **P1** | **H2 vs. PostgreSQL dialect gap** | All tests currently run on H2 while production runs Cloud SQL PostgreSQL with `pgvector` and `pg_trgm` (`db/postgresql-migration/`). AI-edited SQL or Flyway scripts can pass H2 and crash on Cloud SQL. | Add **Testcontainers (`pgvector/pgvector:pg16`)** integration tests (`*IT.java` via `maven-failsafe-plugin`) running both `db/migration` + `db/postgresql-migration` together on PRs touching `db/` or `repository/` and nightly. |
| **P1** | **Quant & FX numerical drift** | Subtle refactors in `quant/pipeline` (TA4J/Hipparchus indicators, carry attribution, volatility targeting, alignment) can silently change backtest Sharpe, drawdown, or introduce look-ahead bias without throwing exceptions. | Add **Golden-Master Backtest Regression Tests** (frozen OHLCV + carry fixtures with strict delta bounds) and **Property-Based Tests (`jqwik`)** verifying no look-ahead bias, finite outputs (no `NaN`/`Infinity`), and deterministic replay. |
| **P2** | **RAG & AI Agent behavioral regression** | Changes to chunking, contextual headers, CJK weighting, embeddings, or tool definitions can silently reduce retrieval accuracy or break tool-call routing. | Expand `RagRetrievalEvaluationTests` into a **versioned Golden Eval Suite** (EN + CJK queries, Recall@5, MRR, Intent-Gate precision/recall, DSML sanitizer fuzz cases) with hard CI floor thresholds. |
| **P2** | **API contract & UI hygiene regressions** | AI changes JSON field names/shapes in controllers or introduces locale-dependent JS formatting / raw `<input type="file">` in the dashboard UI. | Add JSON contract snapshot tests (`MockMvc` + JSON schema assertions) for core REST APIs and a lightweight static/Playwright UI smoke check for English-only UI invariants. |

---

## 6. Concrete Implementation Blueprint for `currency-analyzer-java`

### 6.1 Tiered Maven Test Structure (Surefire vs. Failsafe)
Split fast unit/invariant tests from heavyweight PostgreSQL/eval tests so the agent's inner loop stays fast:

* **Tier 1 (`*Tests.java` — Maven Surefire, runs in `mvnw test`):**
  * Fast unit tests, Spring MockMvc slices, H2 repository tests, `ArchitectureInvariantTests` (ArchUnit), `FlywayMigrationIntegrityTests`.
  * Target duration: **< 60 seconds**.
* **Tier 2 (PR Verification — `mvnw verify` + Diff Mutation):**
  * Full Surefire suite + JaCoCo XML report + SonarCloud Quality Gate + Qodana + CodeQL + DeepSeek Security/Test-Integrity Review + PITest diff mutation profile (`-Pmutation-diff`).
* **Tier 3 (`*IT.java` — Maven Failsafe, runs on DB/RAG/Quant PRs & nightly):**
  * `PostgresMigrationAndRagIT` (Testcontainers `pgvector` running both `db/migration` and `db/postgresql-migration`).
  * `QuantGoldenMasterRegressionIT` (full 5-stage FX pipeline replay on frozen multi-year FX dataset).
  * `RagAndToolEvalBenchmarkIT` (EN + CJK retrieval recall@k and tool routing benchmark).

### 6.2 Executable `AGENTS.md` Invariants via ArchUnit
Convert the most critical prose rules in `AGENTS.md` into deterministic JUnit tests in `src/test/java/com/currencyanalyzer/ArchitectureInvariantTests.java`:

1. **Flyway Folder Split Guard:** Assert zero files in `src/main/resources/db/migration/**` contain PostgreSQL-only syntax (`CREATE EXTENSION`, `pgvector`, `vector(`, `USING gin`, `USING hnsw`, `pg_trgm`), and assert globally unique, strictly increasing `V<n>` numbers across both `db/migration` and `db/postgresql-migration`.
2. **Record Array Safety (`java:S6218`):** Reflectively scan all Java `record` classes in `com.currencyanalyzer..` that have array components (`byte[]`, `float[]`, etc.) and fail if they do not declare custom `equals`, `hashCode`, and `toString`.
3. **No Unbounded Virtual Threads in Embedding/JNI Packages:** ArchUnit rule forbidding calls to `Executors.newVirtualThreadPerTaskExecutor()` inside `..ai.rag..` or embedding classes.
4. **Controller Security & Error-Handling Hygiene:**
   * Assert every `@PostMapping` / `@PutMapping` / `@PatchMapping` / `@DeleteMapping` endpoint is explicitly accounted for in an authorization test matrix (anonymous `401`, standard user `403` where admin-only, authorized `2xx`).
   * Assert controllers/services do not mix conflicting `@Component` implementations of the same interface (`java:S9352`).
5. **UI English Hygiene Test:** Scan `src/main/resources/static/**` to reject raw `.toLocaleString()` without `'en-US'` and unstyled/native `<input type="file">` controls where custom English controls are mandated.

### 6.3 Diff-Scoped Mutation Testing (`PITest`)
Following Google's diff-based mutation approach, configure an opt-in Maven profile (`-Pmutation-diff`) so mutation testing only mutates classes touched in the PR—keeping CI time to 1–3 minutes instead of 30+ minutes:

```xml
<profile>
    <id>mutation-diff</id>
    <build>
        <plugins>
            <plugin>
                <groupId>org.pitest</groupId>
                <artifactId>pitest-maven</artifactId>
                <version>1.19.1</version>
                <dependencies>
                    <dependency>
                        <groupId>org.pitest</groupId>
                        <artifactId>pitest-junit5-plugin</artifactId>
                        <version>1.2.2</version>
                    </dependency>
                </dependencies>
                <configuration>
                    <targetClasses>
                        <param>com.currencyanalyzer.auth.*</param>
                        <param>com.currencyanalyzer.trade.*</param>
                        <param>com.currencyanalyzer.quant.pipeline.*</param>
                        <param>com.currencyanalyzer.storage.*</param>
                        <param>com.currencyanalyzer.alerts.*</param>
                    </targetClasses>
                    <mutationThreshold>75</mutationThreshold>
                    <outputFormats>
                        <outputFormat>XML</outputFormat>
                        <outputFormat>HTML</outputFormat>
                    </outputFormats>
                </configuration>
            </plugin>
        </plugins>
    </build>
</profile>
```
*(In CI, pass `-DtargetClasses=<comma-separated changed classes from git diff>` so PITest only mutates files modified in the PR.)*

### 6.4 Quant & Financial Domain Regression Tests
Financial pipelines fail silently—a subtle off-by-one shift in OHLC alignment or volatility scaling produces plausible-looking numbers that destroy live strategy performance. Enforce three layers:

1. **Golden-Master Fixture Replay:** Check in a compact, deterministic FX dataset (e.g., 500 daily bars for `EURUSD`, `USDJPY`, `AUDUSD` + carry series) and assert exact/epsilon-bounded (`1e-9`) values for:
   * Aligned bar count & gap handling.
   * Signal outputs per stage (`Stage 2` forecast values).
   * Portfolio weights, turnover, Spot PnL, Carry PnL, Sharpe ratio, and Max Drawdown (`Stage 3–5`).
   * Updating golden snapshots requires an explicit PR note explaining the mathematical change.
2. **Metamorphic & Property-Based Invariants (`jqwik`):**
   * **No Look-Ahead Bias (Causal Prefix Invariance):** Running the signal/backtest engine on bars `[0..t]` must produce the *exact* same signal at time `t` as running on `[0..T]` where `T > t` (even when bars `(t..T]` are violently perturbed). This is the single most important regression test for any quant engine.
   * **Scale & Numerical Stability:** Extreme price spikes, flat series (zero volatility), and missing carry dates must never yield `NaN`, `Infinity`, or unbounded leverage.
   * **Attribution Identity:** `Total Return == Spot Return + Carry Return - Transaction Costs` within floating-point tolerance (`1e-9`).

### 6.5 AI / RAG & Concurrency Regression Hardening (Meta ACH Pattern)
Apply Meta's **ACH (bug-class fault injection)** mindset directly to the repo's highest-risk failure classes:

1. **Concurrency Fault-Injection Tests (Deterministic Barriers):**
   * Use `CountDownLatch` / `CyclicBarrier` hooks in `RagIngestionServiceTests` to force deterministic interleavings (never `Thread.sleep`):
     * Job A (older hash) pauses before DB write → Job B (newer hash) completes → Job A resumes and *must* be rejected by monotonic generation + optimistic SQL guard (`WHERE id = ? AND sha256 = ?`).
     * Document deleted mid-ingestion → in-flight worker resumes and *must* leave zero orphan chunks.
2. **Multilingual (CJK) & Adversarial RAG Evals:**
   * Maintain a versioned JSON dataset under `src/test/resources/evals/rag-golden-eval.json` containing English, Simplified/Traditional Chinese, mixed CJK+FX tickers, and out-of-scope negative queries.
   * Assert deterministic metrics on every RAG PR:
     * `ChunkTokenBudget`: every CJK chunk + contextual header fits strictly under 256 tokens.
     * `RetrievalRecall@5 >= baseline` (e.g., `0.85`).
     * `IntentGateFalsePositiveRate <= baseline` (chitchat / irrelevant queries do not trigger unnecessary retrieval).
     * `DsmlToolCallSanitizer`: fuzz corpus of malformed model outputs always sanitizes cleanly.

### 6.6 Guarding Against AI "Test Gaming" in PRs
Extend `.github/workflows/ai-code-review.yml` (or add a lightweight CI workflow step) with a **Test-Integrity Audit**:
* Automatically inspect `git diff origin/main...HEAD -- src/test/` and post a PR warning whenever a PR:
  * Deletes `@Test` methods or reduces test count.
  * Adds `@Disabled` / `@Ignore` without an issue reference.
  * Replaces strict assertions (`assertEquals`, `assertThat(...).containsExactly`) with weaker ones (`assertNotNull`, `is2xxSuccessful`).
  * Modifies golden fixture files (`src/test/resources/evals/**`, `src/test/resources/quant/golden/**`).

---

## 7. Day-to-Day AI Coding & Regression Workflow (SOP)

When collaborating with an AI coding agent on any feature or bug fix, follow this 6-step protocol:

1. **Define Invariants Upfront (Human):** State the acceptance criteria *and* what must NOT change (e.g., *"Existing anonymous `401` and non-admin `403` behavior must remain intact; no changes to existing backtest Sharpe outputs"*).
2. **Lock the Regression / Acceptance Test First (Red):**
   * For **bug fixes**: write a minimal failing test reproducing the exact bug and run it to confirm it fails for the right reason.
   * For **features**: write contract/invariant tests before implementation.
3. **Run the Bounded Agent Loop (Green):**
   * Agent implements the change and runs targeted tests (`.\mvnw.cmd -o test -Dtest=...`).
   * **Hard stop rule:** If the agent cannot reach green within **3 repair cycles**, pause and inspect root cause with a human rather than letting the agent hack around tests.
4. **Independent Adversarial Review (Fresh Context):**
   * Run `pr-preflight-review` (or a separate reviewer agent) against the actual `git diff`.
   * Explicitly verify: *Did any existing test get weakened? Are concurrency, authZ, prefix boundary, CJK, and Flyway invariants intact?*
5. **Pass All Deterministic PR Gates:**
   * Run `.\mvnw.cmd -o clean verify`, check JaCoCo coverage (`>= 83%` target on new code), push PR, and monitor `verify`, `SonarCloud Code Analysis`, `qodana`, `CodeQL`, and `AI Code Review` until all pass green.
6. **Close the Loop (Regression Ratchet):**
   * Whenever CI, an AI reviewer, or production catches a defect that local tests missed, record *why* it escaped and add a permanent test or ArchUnit rule so that entire bug class cannot recur.

---

## 8. Phased Implementation Roadmap & Success Metrics

### Phase 1 — Immediate Wins (Weeks 1–2)
- [x] Add `archunit-junit5` (`1.4.1`) and create `ArchitectureInvariantTests` enforcing `AGENTS.md` rules (Flyway split, record array overrides, ONNX thread pool, CSRF/HTTP status, Spring DI uniqueness, UI English hygiene).
- [x] Add PR **Test-Integrity Check** (`.github/workflows/test-integrity-check.yml` flagging bare `@Disabled`, deleted `@Test`s, net assertion drops, and protected invariant/golden fixture edits).
- [x] Enforce the **Red → Green** reproduction rule and **≤ 3 retry cap** in `AGENTS.md` and `.agents/skills/pr-preflight-review/SKILL.md`.

### Phase 2 — Fault-Detection & DB Parity (Weeks 3–4)
- [x] Add `mutation-diff` Maven profile with **PITest (`1.30.2` + `pitest-junit5-plugin:1.2.3`)** and `.github/workflows/mutation-diff.yml` targeting changed classes in `auth`, `trade`, `storage`, `alerts`, and `quant/pipeline`.
- [x] Add **Testcontainers (`pgvector/pgvector:pg16`)** + `maven-failsafe-plugin` (`PostgresMigrationAndRagIT.java`) + `.github/workflows/postgres-it.yml` to validate `db/migration` + `db/postgresql-migration`, `pgvector` cosine search, and `pg_trgm` lexical search together against real PostgreSQL.
- [x] Add deterministic `CountDownLatch` concurrency fault-injection tests in `RagIngestionServiceTests` for stale overwrites, concurrent deletes leaving zero orphan chunks, and multi-replica optimistic SQL guards.

### Phase 3 — Domain Goldens & AI Evals (Month 2)
- [x] Build **Quant Golden-Master & Look-Ahead Bias Property-Based Suite** (`QuantGoldenMasterAndPropertyTests.java` + `src/test/resources/quant/golden/fx-pipeline-golden.json`) using JUnit 6 native `@ParameterizedTest` + seeded `SplittableRandom` generators (avoiding `jqwik 1.10.x` JUnit Platform 1.x conflict with Spring Boot 4 / JUnit 6) covering all 4 master strategy profiles, causal prefix invariance, attribution identity, and adversarial flat/flash-crash stability.
- [x] Add versioned EN + Simplified/Traditional CJK RAG, 256-token budget, `RetrievalIntentGate`, and `DsmlToolCallSanitizer` offline eval benchmark (`RagAndToolEvalBenchmarkTests.java` + `src/test/resources/evals/rag-golden-eval.json`).
- [x] Schedule **Nightly Deep Regression Workflow** (`.github/workflows/nightly-regression.yml`, daily `02:00 UTC` + `workflow_dispatch`) running full Surefire + PostgreSQL `*IT` + JaCoCo + advisory critical-package PITest sweep with HTML report artifacts.

### Regression Health KPIs

| Metric | Target | Why It Matters |
| --- | --- | --- |
| **Escaped Regression Rate** | Trending to 0 / month | Ultimate ground truth: bugs reaching `main`/prod that broke previously working behavior. |
| **Diff Mutation Score** (critical packages) | ≥ 75% | Proves AI-written tests actually catch faults rather than padding line coverage. |
| **Test Weakening Audit Rate** | 100% human-approved | Prevents silent assertion erosion by autonomous repair loops. |
| **Inner-Loop Test Time (Tier 1)** | < 60s | Keeps AI agent verify-repair cycles fast and accurate. |
| **Flake Rate** | < 0.5% of runs | Prevents agents and engineers from ignoring real failures as "just a flake." |
| **RAG Recall@5 / Quant Drift** | ≥ baseline / ≤ 1e-9 delta | Catches silent semantic and numerical regressions invisible to unit tests. |
