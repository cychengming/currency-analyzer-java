package com.currencyanalyzer.ai.rag;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RagIngestionServiceTests {

    private final Clock clock = Clock.fixed(Instant.parse("2026-11-22T12:00:00Z"), ZoneOffset.UTC);

    @Test
    void embedsChunksWithDocumentLeadContextWhenPgVectorIsAvailable() {
        RagDocumentRepository repository = mock(RagDocumentRepository.class);
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        TextDocumentParser parser = new TextDocumentParser(150, 20, 50);

        when(repository.isPgVectorAvailable()).thenReturn(true);
        when(repository.updateStatusIfMatches(any(), eq("sha-howard"), eq(RagDocument.STATUS_INDEXING), eq(0), eq(null), any()))
            .thenReturn(true);
        when(repository.replaceChunks(any(), eq("sha-howard"), any(), anyList(), any())).thenReturn(true);
        when(embeddingModel.embed(anyList())).thenAnswer(invocation -> {
            List<String> inputs = invocation.getArgument(0);
            return inputs.stream().map(text -> new float[] {0.1f, 0.2f}).toList();
        });

        RagIngestionService service = new RagIngestionService(repository, parser, embeddingModel, clock);
        UUID docId = UUID.randomUUID();
        String md = """
            # Howard Marks Notes

            ## Profile
            Howard Marks is the co-founder of Oaktree Capital and writes famous memos on risk and market cycles.

            ## Second Level Thinking
            To outperform the consensus you must think differently and more accurately than the crowd about future outcomes.
            """;

        service.ingestNow(docId, "sha-howard", "howard.md", null, md.getBytes(StandardCharsets.UTF_8));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<RagDocumentRepository.ChunkRecord>> captor = ArgumentCaptor.forClass(List.class);
        verify(repository).replaceChunks(eq(docId), eq("sha-howard"), eq("Howard Marks Notes"), captor.capture(), eq(clock.instant()));
        assertEquals(2, captor.getValue().size());
        assertNotNull(captor.getValue().getFirst().embedding());
        assertEquals(2, captor.getValue().getFirst().embedding().length);

        String cjkLead = RagIngestionService.extractDocumentLead(List.of(
            new DocumentParser.ParsedChunk(0, "简介", "霍华德马克斯是橡树资本联合创始人，长期撰写投资备忘录并强调周期与风险控制原则。")
        ));
        assertTrue(TextDocumentParser.weightedLength(cjkLead) <= 64);
        service.shutdown();
    }

    @Test
    void fallsBackToTextOnlyChunksWhenEmbeddingFailsAndSkipsStaleIngestion() {
        RagDocumentRepository repository = mock(RagDocumentRepository.class);
        EmbeddingModel brokenModel = mock(EmbeddingModel.class);
        TextDocumentParser parser = new TextDocumentParser(300, 50, 50);

        when(repository.isPgVectorAvailable()).thenReturn(true);
        when(repository.updateStatusIfMatches(any(), eq("sha-ok"), eq(RagDocument.STATUS_INDEXING), eq(0), eq(null), any()))
            .thenReturn(true);
        when(repository.updateStatusIfMatches(any(), eq("sha-bad"), eq(RagDocument.STATUS_INDEXING), eq(0), eq(null), any()))
            .thenReturn(true);
        when(repository.updateStatusIfMatches(any(), eq("sha-stale"), eq(RagDocument.STATUS_INDEXING), eq(0), eq(null), any()))
            .thenReturn(false);
        when(brokenModel.embed(anyList())).thenThrow(new IllegalStateException("download failed"));

        RagIngestionService service = new RagIngestionService(repository, parser, brokenModel, clock);
        UUID okId = UUID.randomUUID();
        service.ingestNow(okId, "sha-ok", "note.txt", "My Note", "Valid plain text note about FX volatility.".getBytes(StandardCharsets.UTF_8));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<RagDocumentRepository.ChunkRecord>> captor = ArgumentCaptor.forClass(List.class);
        verify(repository).replaceChunks(eq(okId), eq("sha-ok"), eq("My Note"), captor.capture(), eq(clock.instant()));
        assertNull(captor.getValue().getFirst().embedding());

        UUID badId = UUID.randomUUID();
        service.ingestNow(badId, "sha-bad", "bad.pdf", null, "not supported".getBytes(StandardCharsets.UTF_8));
        verify(repository).updateStatusIfMatches(eq(badId), eq("sha-bad"), eq(RagDocument.STATUS_FAILED), eq(0), any(String.class), eq(clock.instant()));

        UUID staleId = UUID.randomUUID();
        service.ingestNow(staleId, "sha-stale", "stale.md", null, "# Stale\nOld body".getBytes(StandardCharsets.UTF_8));
        verify(repository, never()).replaceChunks(eq(staleId), any(), any(), anyList(), any());
        service.shutdown();
    }

    @Test
    void formatsVectorLiteralsAndImplementsValueSemanticsOnChunkRecord() {
        assertEquals("[1.0,0.0,-0.5]", RagDocumentRepository.toVectorLiteral(new float[] {1.0f, Float.NaN, -0.5f}));

        RagDocumentRepository.ChunkRecord a = new RagDocumentRepository.ChunkRecord(0, "H", "body", new float[] {1f, 2f});
        RagDocumentRepository.ChunkRecord b = new RagDocumentRepository.ChunkRecord(0, "H", "body", new float[] {1f, 2f});
        RagDocumentRepository.ChunkRecord c = new RagDocumentRepository.ChunkRecord(0, "H", "body", new float[] {1f, 3f});

        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertNotEquals(a, c);
        assertTrue(a.toString().contains("embeddingDim=2"));
    }

    @Test
    void olderJobPausedMidParseCannotOverwriteNewerDocumentVersion() throws Exception {
        try (HikariDataSource dataSource = createMigratedH2DataSource("rag_race_overwrite")) {
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            RagDocumentRepository repository = new RagDocumentRepository(jdbcTemplate);
            UUID docId = insertPendingDocument(repository, "sha-v1", "guide.md", "Guide V1");

            CountDownLatch v1EnteredParse = new CountDownLatch(1);
            CountDownLatch releaseV1 = new CountDownLatch(1);
            TextDocumentParser delegate = new TextDocumentParser(300, 30, 50);
            DocumentParser barrierParser = barrierParser(
                delegate,
                text -> text.contains("OLD_VERSION_MARKER"),
                v1EnteredParse,
                releaseV1
            );

            RagIngestionService service = new RagIngestionService(repository, barrierParser, (EmbeddingModel) null, clock);
            try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
                Future<?> v1Future = workers.submit(() -> service.ingestNow(
                    docId,
                    "sha-v1",
                    "guide.md",
                    "Guide V1",
                    "# Guide V1\nOLD_VERSION_MARKER stale content that must not survive.".getBytes(StandardCharsets.UTF_8)
                ));

                assertTrue(v1EnteredParse.await(5, TimeUnit.SECONDS), "v1 worker should pause inside parser");

                repository.updateForReindex(
                    docId,
                    "guide.md",
                    "Guide V2",
                    "text/markdown",
                    64L,
                    "sha-v2",
                    "gen-2",
                    clock.instant().plusSeconds(10)
                );
                service.ingestNow(
                    docId,
                    "sha-v2",
                    "guide.md",
                    "Guide V2",
                    "# Guide V2\nNEW_VERSION_MARKER authoritative content.".getBytes(StandardCharsets.UTF_8)
                );

                releaseV1.countDown();
                v1Future.get(5, TimeUnit.SECONDS);

                RagDocument finalDoc = repository.findById(docId).orElseThrow();
                assertEquals("sha-v2", finalDoc.sha256());
                assertEquals("Guide V2", finalDoc.title());
                assertEquals(RagDocument.STATUS_READY, finalDoc.status());

                List<RagDocumentRepository.ReadyChunk> chunks = repository.findReadyChunksByDocumentIds(List.of(docId));
                assertEquals(1, chunks.size());
                assertTrue(chunks.getFirst().content().contains("NEW_VERSION_MARKER"));
            } finally {
                service.shutdown();
            }
        }
    }

    @Test
    void documentDeletedMidIngestionLeavesZeroOrphanChunks() throws Exception {
        try (HikariDataSource dataSource = createMigratedH2DataSource("rag_race_delete")) {
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            RagDocumentRepository repository = new RagDocumentRepository(jdbcTemplate);
            UUID docId = insertPendingDocument(repository, "sha-delete", "ephemeral.md", "Ephemeral");

            CountDownLatch enteredParse = new CountDownLatch(1);
            CountDownLatch releaseWorker = new CountDownLatch(1);
            TextDocumentParser delegate = new TextDocumentParser(300, 30, 50);
            DocumentParser barrierParser = barrierParser(delegate, ignored -> true, enteredParse, releaseWorker);

            RagIngestionService service = new RagIngestionService(repository, barrierParser, (EmbeddingModel) null, clock);
            try (ExecutorService workers = Executors.newSingleThreadExecutor()) {
                Future<?> ingestFuture = workers.submit(() -> service.ingestNow(
                    docId,
                    "sha-delete",
                    "ephemeral.md",
                    "Ephemeral",
                    "# Ephemeral\nContent that must not resurrect orphan chunks after delete.".getBytes(StandardCharsets.UTF_8)
                ));

                assertTrue(enteredParse.await(5, TimeUnit.SECONDS), "worker should claim INDEXING and pause inside parser");
                assertEquals(RagDocument.STATUS_INDEXING, repository.findById(docId).orElseThrow().status());

                // Delete directly from DB without calling cancelPending to simulate a concurrent delete on another replica
                assertTrue(repository.deleteById(docId));

                releaseWorker.countDown();
                ingestFuture.get(5, TimeUnit.SECONDS);

                assertTrue(repository.findById(docId).isEmpty(), "deleted document must stay absent");
                Integer orphanCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM rag_chunks WHERE document_id = ?",
                    Integer.class,
                    docId
                );
                assertEquals(0, orphanCount, "in-flight worker must leave zero orphan chunks after concurrent delete");
            } finally {
                service.shutdown();
            }
        }
    }

    @Test
    void staleReplicaBypassingInMemorySequenceGuardIsRejectedByOptimisticSqlGuard() throws Exception {
        try (HikariDataSource dataSource = createMigratedH2DataSource("rag_race_replicas")) {
            JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
            RagDocumentRepository repository = new RagDocumentRepository(jdbcTemplate);
            UUID docId = insertPendingDocument(repository, "sha-r1", "multi-replica.md", "Replica V1");

            CountDownLatch replicaAPaused = new CountDownLatch(1);
            CountDownLatch releaseReplicaA = new CountDownLatch(1);
            TextDocumentParser delegate = new TextDocumentParser(300, 30, 50);
            DocumentParser replicaAParser = barrierParser(delegate, ignored -> true, replicaAPaused, releaseReplicaA);

            // Two separate service instances model two Cloud Run replicas that do not share documentSequences
            RagIngestionService replicaA = new RagIngestionService(repository, replicaAParser, (EmbeddingModel) null, clock);
            RagIngestionService replicaB = new RagIngestionService(repository, delegate, (EmbeddingModel) null, clock);
            try (ExecutorService workers = Executors.newSingleThreadExecutor()) {
                Future<?> replicaAFuture = workers.submit(() -> replicaA.ingestNow(
                    docId,
                    "sha-r1",
                    "multi-replica.md",
                    "Replica V1",
                    "# Replica V1\nSTALE_REPLICA_A_PAYLOAD".getBytes(StandardCharsets.UTF_8)
                ));

                assertTrue(replicaAPaused.await(5, TimeUnit.SECONDS), "Replica A should pause before writing chunks");

                repository.updateForReindex(
                    docId,
                    "multi-replica.md",
                    "Replica V2",
                    "text/markdown",
                    64L,
                    "sha-r2",
                    "gen-2",
                    clock.instant().plusSeconds(5)
                );
                replicaB.ingestNow(
                    docId,
                    "sha-r2",
                    "multi-replica.md",
                    "Replica V2",
                    "# Replica V2\nFRESH_REPLICA_B_PAYLOAD".getBytes(StandardCharsets.UTF_8)
                );

                releaseReplicaA.countDown();
                replicaAFuture.get(5, TimeUnit.SECONDS);

                RagDocument finalDoc = repository.findById(docId).orElseThrow();
                assertEquals("sha-r2", finalDoc.sha256());
                assertEquals("Replica V2", finalDoc.title());
                assertEquals(RagDocument.STATUS_READY, finalDoc.status());

                List<RagDocumentRepository.ReadyChunk> chunks = repository.findReadyChunksByDocumentIds(List.of(docId));
                assertEquals(1, chunks.size());
                assertTrue(chunks.getFirst().content().contains("FRESH_REPLICA_B_PAYLOAD"));
            } finally {
                replicaA.shutdown();
                replicaB.shutdown();
            }
        }
    }

    private HikariDataSource createMigratedH2DataSource(String dbPrefix) {
        String dbName = dbPrefix + "_" + UUID.randomUUID().toString().replace("-", "");
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(
            "jdbc:h2:mem:" + dbName + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=KEY,VALUE;DB_CLOSE_DELAY=-1"
        );
        config.setUsername("sa");
        config.setPassword("");
        config.setMaximumPoolSize(4);
        HikariDataSource dataSource = new HikariDataSource(config);
        Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .load()
            .migrate();
        return dataSource;
    }

    private UUID insertPendingDocument(
        RagDocumentRepository repository,
        String sha256,
        String filename,
        String title
    ) {
        UUID docId = UUID.randomUUID();
        Instant now = clock.instant();
        RagDocument document = new RagDocument(
            docId,
            "upload",
            filename,
            title,
            "text/markdown",
            64L,
            sha256,
            "local",
            "local-bucket",
            "knowledge/" + filename,
            "gen-1",
            RagDocument.STATUS_PENDING,
            0,
            null,
            "admin",
            now,
            now
        );
        return repository.insert(document).id();
    }

    private static DocumentParser barrierParser(
        DocumentParser delegate,
        Predicate<String> pauseCondition,
        CountDownLatch entered,
        CountDownLatch release
    ) {
        return new DocumentParser() {
            @Override
            public boolean supports(String filename) {
                return delegate.supports(filename);
            }

            @Override
            public String inferContentType(String filename) {
                return delegate.inferContentType(filename);
            }

            @Override
            public ParsedDocument parse(String filename, byte[] rawBytes, String titleOverride) {
                String text = new String(rawBytes, StandardCharsets.UTF_8);
                if (pauseCondition.test(text)) {
                    entered.countDown();
                    awaitLatch(release);
                }
                return delegate.parse(filename, rawBytes, titleOverride);
            }
        };
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting on concurrency test barrier");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting on concurrency test barrier", interrupted);
        }
    }
}
