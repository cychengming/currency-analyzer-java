package com.currencyanalyzer.migration;

import com.currencyanalyzer.ai.rag.RagChunk;
import com.currencyanalyzer.ai.rag.RagDocument;
import com.currencyanalyzer.ai.rag.RagDocumentRepository;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL + pgvector + pg_trgm integration tests validating production Flyway parity
 * and PostgreSQL-only RAG queries that cannot execute on H2.
 */
@Testcontainers(disabledWithoutDocker = true)
class PostgresMigrationAndRagIT {

    private static final int EMBEDDING_DIM = 384;

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
        DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres")
    )
        .withDatabaseName("currency_analyzer_it")
        .withUsername("test")
        .withPassword("test");

    private static JdbcTemplate jdbcTemplate;
    private static TransactionTemplate transactionTemplate;
    private static MigrateResult migrateResult;

    @BeforeAll
    static void applyProductionMigrations() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(),
            POSTGRES.getUsername(),
            POSTGRES.getPassword()
        );
        migrateResult = Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration", "classpath:db/postgresql-migration")
            .load()
            .migrate();
        jdbcTemplate = new JdbcTemplate(dataSource);
        transactionTemplate = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        transactionTemplate.setReadOnly(true);
    }

    @Test
    void appliesAllBaseAndPostgreSqlMigrationsWithExtensionsAndIndexes() {
        assertTrue(migrateResult.migrationsExecuted >= 12, "Expected all base and PostgreSQL migrations to apply");

        Integer extensionCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM pg_extension WHERE extname IN ('vector', 'pg_trgm')",
            Integer.class
        );
        assertEquals(2, extensionCount, "Expected both vector and pg_trgm extensions to be installed");

        List<String> indexes = jdbcTemplate.queryForList(
            """
            SELECT indexname
            FROM pg_indexes
            WHERE schemaname = 'public'
              AND indexname IN (
                  'idx_rag_chunks_embedding_hnsw',
                  'idx_rag_chunks_content_trgm',
                  'idx_rag_chunks_heading_trgm',
                  'idx_rag_documents_title_trgm',
                  'idx_alerts_user_unread'
              )
            """,
            String.class
        );
        assertEquals(5, indexes.size(), () -> "Expected HNSW, GIN trigram, and unread alerts partial indexes, found: " + indexes);
    }

    @Test
    void executesPgVectorCosineSearchPgTrgmLexicalSearchAndOptimisticShaGuard() {
        RagDocumentRepository repository = new RagDocumentRepository(jdbcTemplate);
        assertTrue(repository.isPgVectorAvailable(), "pgvector must be detected on PostgreSQL");
        assertTrue(repository.isPgTrgmAvailable(), "pg_trgm must be detected on PostgreSQL");

        UUID docId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-01T12:00:00Z");
        repository.insert(new RagDocument(
            docId,
            "upload",
            "kelly-risk.md",
            "Kelly Criterion Position Sizing",
            "text/markdown",
            256L,
            "sha-pg-v1",
            "gcs",
            "fx-knowledge",
            "knowledge/kelly-risk.md",
            "gen-1",
            RagDocument.STATUS_PENDING,
            0,
            null,
            "admin",
            now,
            now
        ));

        float[] kellyEmbedding = basisVector(0);
        float[] carryEmbedding = basisVector(1);
        assertTrue(repository.replaceChunks(
            docId,
            "sha-pg-v1",
            "Kelly Criterion Position Sizing",
            List.of(
                new RagDocumentRepository.ChunkRecord(
                    0,
                    "Half-Kelly Risk Cap",
                    "Use fractional Kelly sizing with volatility targeting for FX carry portfolios.",
                    kellyEmbedding
                ),
                new RagDocumentRepository.ChunkRecord(
                    1,
                    "Carry Attribution",
                    "Separate spot return from interest-rate differential carry when auditing Sharpe.",
                    carryEmbedding
                )
            ),
            now.plusSeconds(1)
        ));

        // Optimistic SHA guard rejects stale writes on real PostgreSQL
        assertFalse(repository.replaceChunks(
            docId,
            "sha-stale-writer",
            "Stale Title",
            List.of(new RagDocumentRepository.ChunkRecord(0, "Stale", "Should never persist", kellyEmbedding)),
            now.plusSeconds(2)
        ));
        assertEquals("Kelly Criterion Position Sizing", repository.findById(docId).orElseThrow().title());

        // Real pgvector cosine similarity search
        List<RagChunk.RagSearchHit> vectorHits = repository.searchByVector(kellyEmbedding, 0.5, 5);
        assertFalse(vectorHits.isEmpty(), "Expected pgvector cosine search to return top match");
        assertEquals(docId, vectorHits.getFirst().documentId());
        assertEquals(0, vectorHits.getFirst().chunkIndex());
        assertTrue(vectorHits.getFirst().score() > 0.99, () -> "Expected ~1.0 cosine similarity, got " + vectorHits.getFirst().score());

        // Real pg_trgm word_similarity + ILIKE ANY(ARRAY[...]::text[]) lexical search
        List<RagDocumentRepository.ReadyChunk> lexicalHits = repository.searchLexicalCandidates(
            "kelly sizing",
            List.of("kelly", "sizing"),
            10
        );
        assertFalse(lexicalHits.isEmpty(), "Expected pg_trgm lexical search to match Kelly chunk");
        assertEquals(docId, lexicalHits.getFirst().documentId());

        // Deleting document cascades cleanly to rag_chunks
        assertTrue(repository.deleteById(docId));
        Integer remainingChunks = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM rag_chunks WHERE document_id = ?",
            Integer.class,
            docId
        );
        assertEquals(0, remainingChunks, "ON DELETE CASCADE must remove all chunks for deleted document");
    }

    @Test
    void lexicalTrigramQueryUsesGinBitmapIndexScanOnPostgres() {
        RagDocumentRepository repository = new RagDocumentRepository(jdbcTemplate);
        UUID fillerDocId = UUID.randomUUID();
        UUID targetDocId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-02T12:00:00Z");

        repository.insert(new RagDocument(
            fillerDocId, "upload", "macro-noise.md", "General Macroeconomic Archive", "text/markdown",
            65536L, "sha-noise-1", "gcs", "fx-knowledge", "knowledge/macro-noise.md", "gen-1",
            RagDocument.STATUS_PENDING, 0, null, "admin", now, now
        ));
        java.util.List<RagDocumentRepository.ChunkRecord> noiseChunks = new java.util.ArrayList<>(400);
        String fillerBody = "Central bank liquidity operations, bond auctions, and sovereign yield curve "
            + "discussions across G10 sovereign issuers require careful duration accounting and settlement tracking ";
        for (int i = 0; i < 400; i++) {
            noiseChunks.add(new RagDocumentRepository.ChunkRecord(
                i,
                "Archive Section " + i,
                fillerBody + "observation index " + i + " without position sizing terminology.",
                null
            ));
        }
        assertTrue(repository.replaceChunks(fillerDocId, "sha-noise-1", "General Macroeconomic Archive", noiseChunks, now));

        repository.insert(new RagDocument(
            targetDocId, "upload", "kelly-target.md", "Kelly Criterion Sizing Guide", "text/markdown",
            512L, "sha-target-1", "gcs", "fx-knowledge", "knowledge/kelly-target.md", "gen-1",
            RagDocument.STATUS_PENDING, 0, null, "admin", now, now
        ));
        assertTrue(repository.replaceChunks(
            targetDocId,
            "sha-target-1",
            "Kelly Criterion Sizing Guide",
            List.of(new RagDocumentRepository.ChunkRecord(
                0, "Half-Kelly", "Apply fractional kelly sizing with volatility caps.", null
            )),
            now
        ));

        jdbcTemplate.execute("ANALYZE rag_chunks");
        jdbcTemplate.execute("ANALYZE rag_documents");

        List<String> patterns = RagDocumentRepository.collectLexicalPatterns("kelly sizing", List.of("kelly", "sizing"));
        String sql = RagDocumentRepository.buildPgTrgmLexicalSql(patterns.size());
        Object[] params = RagDocumentRepository.buildPgTrgmLexicalParams("kelly sizing", patterns, 10);

        String explainPlan = transactionTemplate.execute(status -> {
            jdbcTemplate.execute("SET LOCAL pg_trgm.word_similarity_threshold = 0.15");
            List<String> lines = jdbcTemplate.queryForList("EXPLAIN (FORMAT TEXT) " + sql, String.class, params);
            return String.join("\n", lines);
        });

        assertTrue(
            explainPlan != null && explainPlan.contains("Bitmap Index Scan"),
            () -> "Expected PostgreSQL query planner to use Bitmap Index Scan with GIN trgm indexes, got:\n" + explainPlan
        );
        assertTrue(
            explainPlan.contains("idx_rag_chunks_content_trgm")
                || explainPlan.contains("idx_rag_chunks_heading_trgm")
                || explainPlan.contains("idx_rag_documents_title_trgm"),
            () -> "Expected trigram GIN index name in EXPLAIN output, got:\n" + explainPlan
        );

        repository.deleteById(fillerDocId);
        repository.deleteById(targetDocId);
    }

    private static float[] basisVector(int activeIndex) {
        float[] vector = new float[EMBEDDING_DIM];
        vector[activeIndex] = 1.0f;
        return vector;
    }
}
