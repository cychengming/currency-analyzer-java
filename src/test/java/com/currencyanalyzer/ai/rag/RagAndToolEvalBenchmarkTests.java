package com.currencyanalyzer.ai.rag;

import com.currencyanalyzer.ai.knowledge.RetrievalIntentGate;
import com.currencyanalyzer.ai.springai.DsmlToolCallSanitizer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Versioned EN + CJK (Simplified & Traditional) RAG retrieval, embedding token-budget,
 * intent-gate precision/recall, and DSML tool-call sanitizer regression benchmark.
 */
class RagAndToolEvalBenchmarkTests {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String EVAL_RESOURCE = "/evals/rag-golden-eval.json";

    private static JsonNode evalSuite;

    @BeforeAll
    static void loadEvalSuite() throws IOException {
        try (InputStream stream = RagAndToolEvalBenchmarkTests.class.getResourceAsStream(EVAL_RESOURCE)) {
            assertNotNull(stream, "Missing versioned RAG eval dataset: " + EVAL_RESOURCE);
            evalSuite = OBJECT_MAPPER.readTree(stream);
        }
    }

    @Test
    void enforcesCjkAndEnglishEmbeddingTokenWindowBudgetOnAllCorpusDocuments() {
        int maxAllowedTokens = evalSuite.path("thresholds").path("maxEmbeddingWeightedTokens").asInt(256);
        TextDocumentParser parser = new TextDocumentParser(155, 28, 500);

        int checkedChunks = 0;
        for (JsonNode doc : evalSuite.path("documents")) {
            String filename = doc.get("filename").asText();
            String title = doc.get("title").asText();
            String content = doc.get("content").asText();

            DocumentParser.ParsedDocument parsed = parser.parse(
                filename,
                content.getBytes(StandardCharsets.UTF_8),
                title
            );
            assertFalse(parsed.chunks().isEmpty(), "Expected parsed chunks for " + filename);

            String lead = RagIngestionService.extractDocumentLead(parsed.chunks());
            for (DocumentParser.ParsedChunk chunk : parsed.chunks()) {
                String embeddingInput = RagIngestionService.embeddingInput(parsed.title(), lead, chunk);
                int estimatedTokens = TextDocumentParser.estimateTokens(embeddingInput);
                assertTrue(
                    estimatedTokens <= maxAllowedTokens,
                    () -> String.format(
                        "Chunk %d of %s exceeded %d embedding token window: %d",
                        chunk.index(), filename, maxAllowedTokens, estimatedTokens
                    )
                );
                checkedChunks++;
            }
        }
        assertTrue(checkedChunks >= 5, "Expected corpus to produce multiple chunks across EN and CJK documents");
    }

    @Test
    void meetsVersionedBilingualRecallAt5AndMrrFloors() {
        double minRecallAt5 = evalSuite.path("thresholds").path("minRecallAt5").asDouble();
        double minMrr = evalSuite.path("thresholds").path("minMrr").asDouble();

        try (HikariDataSource dataSource = createMigratedH2DataSource()) {
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            RagDocumentRepository repository = new RagDocumentRepository(jdbcTemplate);
            TextDocumentParser parser = new TextDocumentParser(155, 28, 500);

            for (JsonNode doc : evalSuite.path("documents")) {
                seedDocument(
                    repository,
                    parser,
                    doc.get("filename").asText(),
                    doc.get("title").asText(),
                    doc.get("content").asText()
                );
            }

            RagChunkRetriever retriever = new RagChunkRetriever(repository, (EmbeddingModel) null, 0.45);
            JsonNode cases = evalSuite.path("retrievalCases");
            int total = cases.size();
            assertTrue(total >= 10, "Expected at least 10 versioned retrieval eval cases");

            int recallHits = 0;
            double reciprocalRankSum = 0.0;
            for (JsonNode testCase : cases) {
                String query = testCase.get("query").asText();
                String expectedFilename = testCase.get("expectedFilename").asText();

                List<RagChunk.RagSearchHit> hits = retriever.search(query, 5);
                int rank = 0;
                for (int i = 0; i < hits.size(); i++) {
                    if (expectedFilename.equals(hits.get(i).filename())) {
                        rank = i + 1;
                        break;
                    }
                }
                if (rank > 0) {
                    recallHits++;
                    reciprocalRankSum += 1.0 / rank;
                }
            }

            double recallAt5 = (double) recallHits / total;
            double mrr = reciprocalRankSum / total;

            assertTrue(
                recallAt5 >= minRecallAt5,
                () -> String.format("Versioned eval Recall@5 %.3f fell below floor %.2f", recallAt5, minRecallAt5)
            );
            assertTrue(
                mrr >= minMrr,
                () -> String.format("Versioned eval MRR %.3f fell below floor %.2f", mrr, minMrr)
            );
        }
    }

    @Test
    void meetsIntentGateRecallAndFalsePositiveFloorsOnEnAndCjkQueries() {
        double minRecall = evalSuite.path("thresholds").path("minIntentGateRecall").asDouble();
        double maxFpr = evalSuite.path("thresholds").path("maxIntentGateFalsePositiveRate").asDouble();

        int truePositives = 0;
        int totalPositives = 0;
        int falsePositives = 0;
        int totalNegatives = 0;

        for (JsonNode item : evalSuite.path("intentGateCases")) {
            String message = item.get("userMessage").asText();
            String rewritten = item.get("rewrittenQuery").asText();
            boolean expected = item.get("expectedPreRetrieve").asBoolean();
            boolean actual = RetrievalIntentGate.shouldPreRetrieve(message, rewritten);

            if (expected) {
                totalPositives++;
                if (actual) {
                    truePositives++;
                }
            } else {
                totalNegatives++;
                if (actual) {
                    falsePositives++;
                }
            }
        }

        assertTrue(totalPositives > 0 && totalNegatives > 0);
        double recall = (double) truePositives / totalPositives;
        double fpr = (double) falsePositives / totalNegatives;

        assertTrue(
            recall >= minRecall,
            () -> String.format("IntentGate recall %.3f fell below %.2f", recall, minRecall)
        );
        assertTrue(
            fpr <= maxFpr,
            () -> String.format("IntentGate false-positive rate %.3f exceeded %.2f", fpr, maxFpr)
        );
    }

    @Test
    void sanitizesAndExtractsAllVersionedDsmlFuzzCasesConsistentlyAcrossBatchAndStreaming() {
        for (JsonNode fuzz : evalSuite.path("dsmlFuzzCases")) {
            String name = fuzz.get("name").asText();
            String input = fuzz.get("input").asText();
            String expectedStripped = fuzz.get("expectedStripped").asText();

            Set<String> allowedTools = new HashSet<>();
            for (JsonNode tool : fuzz.path("allowedTools")) {
                allowedTools.add(tool.asText());
            }
            List<String> expectedTools = new java.util.ArrayList<>();
            for (JsonNode tool : fuzz.path("expectedToolNames")) {
                expectedTools.add(tool.asText());
            }

            // Batch strip check
            String stripped = DsmlToolCallSanitizer.stripDsml(input);
            assertEquals(expectedStripped, stripped, "Batch stripDsml mismatch for case: " + name);
            assertFalse(DsmlToolCallSanitizer.containsDsml(stripped), "Leaked DSML survived batch strip: " + name);

            // Streaming 3-char chunk check
            DsmlToolCallSanitizer.StreamFilter streamFilter = new DsmlToolCallSanitizer.StreamFilter();
            StringBuilder streamed = new StringBuilder();
            for (int i = 0; i < input.length(); i += 3) {
                String slice = input.substring(i, Math.min(input.length(), i + 3));
                streamFilter.accept(slice, streamed::append);
            }
            streamFilter.finish(streamed::append);
            assertEquals(expectedStripped, streamed.toString().trim(), "StreamFilter mismatch for case: " + name);
            assertFalse(DsmlToolCallSanitizer.containsDsml(streamed.toString()), "Leaked DSML in stream: " + name);

            // Tool extraction allowlist check
            List<String> extractedNames = DsmlToolCallSanitizer.extractToolCalls(input, allowedTools).stream()
                .map(AssistantMessage.ToolCall::name)
                .toList();
            assertEquals(expectedTools, extractedNames, "Extracted tool allowlist mismatch for case: " + name);
        }
    }

    private static HikariDataSource createMigratedH2DataSource() {
        String dbName = "rag_eval_v1_" + UUID.randomUUID().toString().replace("-", "");
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(
            "jdbc:h2:mem:" + dbName + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=KEY,VALUE;DB_CLOSE_DELAY=-1"
        );
        config.setUsername("sa");
        config.setPassword("");
        config.setMaximumPoolSize(2);
        HikariDataSource dataSource = new HikariDataSource(config);
        Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .load()
            .migrate();
        return dataSource;
    }

    private static void seedDocument(
        RagDocumentRepository repository,
        TextDocumentParser parser,
        String filename,
        String title,
        String content
    ) {
        UUID docId = UUID.randomUUID();
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        String sha = RagDocumentService.sha256Hex(bytes);
        Instant now = Instant.parse("2026-12-05T00:00:00Z");
        DocumentParser.ParsedDocument parsed = parser.parse(filename, bytes, title);
        repository.insert(new RagDocument(
            docId,
            RagDocument.SOURCE_UPLOAD,
            filename,
            parsed.title(),
            "text/markdown",
            bytes.length,
            sha,
            "local",
            "eval",
            "knowledge/" + filename,
            "1",
            RagDocument.STATUS_PENDING,
            0,
            null,
            "eval",
            now,
            now
        ));
        List<RagDocumentRepository.ChunkRecord> records = parsed.chunks().stream()
            .map(chunk -> new RagDocumentRepository.ChunkRecord(chunk.index(), chunk.heading(), chunk.content(), null))
            .toList();
        repository.replaceChunks(docId, sha, parsed.title(), records, now);
    }
}
