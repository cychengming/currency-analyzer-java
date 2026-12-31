package com.currencyanalyzer.ai.rag;

import com.currencyanalyzer.ai.chat.AiMetrics;
import com.currencyanalyzer.ai.knowledge.KnowledgeNote;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RagChunkRetrieverTests {

    @Test
    void fusesVectorAndLexicalHitsWithRrfExpandsSiblingsByIdAndDownRanksStubsAndChangelogs() {
        RagDocumentRepository repository = mock(RagDocumentRepository.class);
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);

        UUID howardId = UUID.randomUUID();
        UUID stubId = UUID.randomUUID();
        UUID changelogId = UUID.randomUUID();

        RagDocumentRepository.ReadyChunk howardIntro = new RagDocumentRepository.ReadyChunk(
            howardId,
            "霍华德·马克斯",
            "howard.md",
            "upload",
            0,
            "基本信息",
            "Howard Marks 是 Oaktree 创始人，从1990年起撰写投资备忘录，专注周期与风险控制。"
        );
        RagDocumentRepository.ReadyChunk howardSecondLevel = new RagDocumentRepository.ReadyChunk(
            howardId,
            "霍华德·马克斯",
            "howard.md",
            "upload",
            1,
            "第二层次思维",
            "第二层次思维要求比市场共识想得更深，不仅判断公司是否优秀，还要评估价格是否已充分反映共识，从而在偏离时寻找不对称机会。"
        );

        when(repository.isPgVectorAvailable()).thenReturn(true);
        when(embeddingModel.embed("Howard Marks")).thenReturn(new float[] {1f, 0f});
        when(repository.searchByVector(any(float[].class), anyDouble(), anyInt())).thenReturn(List.of(
            new RagChunk.RagSearchHit(stubId, "沃伦·巴菲特", "buffett.md", "upload", 0, "沃伦·巴菲特", "> 来源：[[哲学]]", 0.52),
            new RagChunk.RagSearchHit(howardId, "霍华德·马克斯", "howard.md", "upload", 0, "基本信息", "Howard Marks 是 Oaktree 创始人，专注周期与风险控制。", 0.60),
            new RagChunk.RagSearchHit(changelogId, "更新日志", "changelog.md", "upload", 0, "2026-05-16", "新增 howard-marks 备忘录索引与归档说明内容。", 0.55)
        ));
        when(repository.searchLexicalCandidates(anyString(), anyList(), anyInt())).thenReturn(List.of(howardIntro));
        when(repository.findReadyChunksByDocumentIds(any(Collection.class))).thenReturn(List.of(
            howardIntro,
            howardSecondLevel
        ));

        RagChunkRetriever retriever = new RagChunkRetriever(repository, embeddingModel, 0.45);
        List<RagChunk.RagSearchHit> hits = retriever.search("Howard Marks", 4);

        assertFalse(hits.isEmpty());
        assertEquals(howardId, hits.getFirst().documentId());
        assertTrue(hits.stream().anyMatch(hit -> "第二层次思维".equals(hit.heading())));
        assertTrue(hits.stream().noneMatch(hit -> stubId.equals(hit.documentId())));
        verify(repository, never()).findAllReadyChunks();
        verify(repository).findReadyChunksByDocumentIds(any(Collection.class));

        List<KnowledgeNote> notes = retriever.retrieveAsNotes("Howard Marks", 2);
        assertEquals(2, notes.size());
        assertTrue(notes.getFirst().title().contains("霍华德·马克斯"));
    }

    @Test
    void fallsBackToLexicalSearchWhenEmbeddingModelThrowsAndHandlesBlankQueries() {
        RagDocumentRepository repository = mock(RagDocumentRepository.class);
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        UUID docId = UUID.randomUUID();

        when(repository.isPgVectorAvailable()).thenReturn(true);
        when(embeddingModel.embed(any(String.class))).thenThrow(new IllegalStateException("onnx failed"));
        when(repository.searchLexicalCandidates(anyString(), anyList(), anyInt())).thenReturn(List.of(
            new RagDocumentRepository.ReadyChunk(docId, "Kelly Sizing", "kelly.md", "upload", 0, "Kelly Sizing", "Kelly criterion optimizes position sizing under known edge.")
        ));

        RagChunkRetriever retriever = new RagChunkRetriever(repository, embeddingModel, 0.45);

        assertTrue(retriever.search(null, 3).isEmpty());
        assertTrue(retriever.search("   ", 3).isEmpty());
        assertTrue(retriever.search("kelly", 0).isEmpty());

        List<RagChunk.RagSearchHit> hits = retriever.search("kelly sizing", 3);
        assertEquals(1, hits.size());
        assertEquals("Kelly Sizing", hits.getFirst().displayTitle());
    }

    @Test
    void returnsVectorOnlyResultsWhenLexicalProducesNoMatches() {
        RagDocumentRepository repository = mock(RagDocumentRepository.class);
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        UUID docId = UUID.randomUUID();

        when(repository.isPgVectorAvailable()).thenReturn(true);
        when(embeddingModel.embed("risk per trade")).thenReturn(new float[] {0.5f, 0.5f});
        when(repository.searchByVector(any(float[].class), anyDouble(), anyInt())).thenReturn(List.of(
            new RagChunk.RagSearchHit(docId, "仓位管理", "pos.md", "upload", 0, "核心原则", "单笔风险占账户总资金的比例不应超过百分之一，并结合历史波动率与ATR指标动态调整止损距离，避免连续回撤对本金造成不可逆伤害。", 0.66)
        ));
        when(repository.searchLexicalCandidates(anyString(), anyList(), anyInt())).thenReturn(List.of());

        RagChunkRetriever retriever = new RagChunkRetriever(repository, embeddingModel, 0.45);
        List<RagChunk.RagSearchHit> hits = retriever.search("risk per trade", 3);

        assertEquals(1, hits.size());
        assertEquals("仓位管理 — 核心原则", hits.getFirst().displayTitle());
    }

    @Test
    void rrfPromotesDualRankerOverlapRegardlessOfRawScores() {
        UUID dualId = UUID.randomUUID();
        UUID vectorOnlyId = UUID.randomUUID();
        UUID lexicalOnlyId = UUID.randomUUID();

        RagChunk.RagSearchHit vectorTop = new RagChunk.RagSearchHit(
            vectorOnlyId, "Vector Only", "v.md", "upload", 0, "Section",
            "Substantive vector-only chunk discussing foreign exchange volatility regimes in detail.", 0.99
        );
        RagChunk.RagSearchHit dualHitVector = new RagChunk.RagSearchHit(
            dualId, "Dual Match", "d.md", "upload", 0, "Section",
            "Substantive dual-match chunk covering Kelly criterion and position sizing rules.", 0.51
        );
        RagChunk.RagSearchHit dualHitLexical = new RagChunk.RagSearchHit(
            dualId, "Dual Match", "d.md", "upload", 0, "Section",
            "Substantive dual-match chunk covering Kelly criterion and position sizing rules.", 0.55
        );
        RagChunk.RagSearchHit lexicalSecond = new RagChunk.RagSearchHit(
            lexicalOnlyId, "Lexical Only", "l.md", "upload", 0, "Section",
            "Substantive lexical-only chunk mentioning Kelly formula without broader context.", 0.95
        );

        List<RagChunk.RagSearchHit> fused = RagChunkRetriever.fuseWithRrf(
            List.of(vectorTop, dualHitVector),
            List.of(dualHitLexical, lexicalSecond)
        );

        assertEquals(3, fused.size());
        assertEquals(dualId, fused.getFirst().documentId());
        assertTrue(fused.getFirst().score() > 0.95);
        assertTrue(fused.get(1).score() <= 0.51);
    }

    @Test
    void retainsHighScoringSingleSourceVectorHitPastRankSevenAndExpandsStrongVectorDoc() {
        RagDocumentRepository repository = mock(RagDocumentRepository.class);
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);

        UUID topDocId = UUID.randomUUID();
        UUID rank9Id = UUID.randomUUID();
        java.util.ArrayList<RagChunk.RagSearchHit> vectorHits = new java.util.ArrayList<>();
        vectorHits.add(new RagChunk.RagSearchHit(
            topDocId, "Primary FX Guide", "primary.md", "upload", 0, "Intro",
            "Primary guide explaining central bank rate differentials and FX carry regimes in detail.", 0.84
        ));
        for (int i = 1; i <= 7; i++) {
            vectorHits.add(new RagChunk.RagSearchHit(
                UUID.randomUUID(), "Doc " + i, "d" + i + ".md", "upload", 0, "Section",
                "Substantive macroeconomic commentary about currency markets and central banks number " + i + ".", 0.75 - i * 0.01
            ));
        }
        vectorHits.add(new RagChunk.RagSearchHit(
            rank9Id, "Carry Rollover Rules", "carry.md", "upload", 0, "Wednesday 3x",
            "Wednesday triple swap rollover settles three calendar days of interest rate differential carry.", 0.68
        ));

        RagDocumentRepository.ReadyChunk lexicalOnly = new RagDocumentRepository.ReadyChunk(
            UUID.randomUUID(), "Unrelated Lexical", "lex.md", "upload", 0, "Note",
            "Short mention of carry rollover without vector overlap but matching lexical terms."
        );
        RagDocumentRepository.ReadyChunk siblingChunk = new RagDocumentRepository.ReadyChunk(
            topDocId, "Primary FX Guide", "primary.md", "upload", 1, "Risk Rules",
            "Cap total portfolio volatility target and enforce currency exposure bounds during shocks."
        );

        when(repository.isPgVectorAvailable()).thenReturn(true);
        when(embeddingModel.embed("carry rollover")).thenReturn(new float[] {0.9f, 0.1f});
        when(repository.searchByVector(any(float[].class), anyDouble(), anyInt())).thenReturn(vectorHits);
        when(repository.searchLexicalCandidates(anyString(), anyList(), anyInt())).thenReturn(List.of(lexicalOnly));
        when(repository.findReadyChunksByDocumentIds(any(Collection.class))).thenReturn(List.of(siblingChunk));

        RagChunkRetriever retriever = new RagChunkRetriever(repository, embeddingModel, 0.45);
        try {
            List<RagChunk.RagSearchHit> hits = retriever.search("carry rollover", 12);

            assertEquals(topDocId, hits.getFirst().documentId(), "Matched parent chunk must rank ahead of its expanded sibling");
            assertTrue(
                hits.stream().anyMatch(hit -> rank9Id.equals(hit.documentId())),
                "Rank-9 vector-only hit with 0.68 cosine similarity must not be dropped by RRF normalization"
            );
            assertTrue(
                hits.stream().anyMatch(hit -> "Risk Rules".equals(hit.heading())),
                "Strong vector-only doc (0.84 raw similarity) must still trigger sibling chunk expansion"
            );
        } finally {
            retriever.shutdown();
        }
    }

    @Test
    void cachesQueryEmbeddingsOffloadsOntoBoundedPlatformPoolAndRecordsRagMetrics() {
        RagDocumentRepository repository = mock(RagDocumentRepository.class);
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        AiMetrics metrics = new AiMetrics(meterRegistry);
        AtomicReference<String> threadName = new AtomicReference<>();
        AtomicReference<Boolean> wasVirtual = new AtomicReference<>();
        UUID docId = UUID.randomUUID();

        when(repository.isPgVectorAvailable()).thenReturn(true);
        when(embeddingModel.embed("Howard Marks")).thenAnswer(invocation -> {
            threadName.set(Thread.currentThread().getName());
            wasVirtual.set(Thread.currentThread().isVirtual());
            return new float[] {0.8f, 0.2f};
        });
        when(repository.searchByVector(any(float[].class), anyDouble(), anyInt())).thenReturn(List.of(
            new RagChunk.RagSearchHit(
                docId, "霍华德·马克斯", "howard.md", "upload", 0, "周期",
                "Howard Marks 强调市场情绪像钟摆一样在极度贪婪与极度恐惧之间摆动，控制下行风险远比追逐牛市收益更加重要。", 0.72
            )
        ));
        when(repository.searchLexicalCandidates(anyString(), anyList(), anyInt())).thenReturn(List.of());

        RagChunkRetriever retriever = new RagChunkRetriever(repository, embeddingModel, 0.45, metrics);
        try {
            List<RagChunk.RagSearchHit> first = retriever.search("Howard Marks", 3);
            List<RagChunk.RagSearchHit> second = retriever.search("  howard   marks  ", 3);

            assertEquals(1, first.size());
            assertEquals(1, second.size());
            verify(embeddingModel, times(1)).embed(anyString());
            assertNotNull(threadName.get());
            assertTrue(threadName.get().startsWith("rag-query-embed"));
            assertFalse(Boolean.TRUE.equals(wasVirtual.get()));

            assertEquals(1.0, meterRegistry.get("currency_analyzer_rag_embedding_total").tag("outcome", "miss").counter().count());
            assertEquals(1.0, meterRegistry.get("currency_analyzer_rag_embedding_total").tag("outcome", "hit").counter().count());
            assertEquals(2L, meterRegistry.get("currency_analyzer_rag_retrieval_seconds").tag("mode", "vector").timer().count());
            assertEquals(2.0, meterRegistry.get("currency_analyzer_rag_hits").tag("mode", "vector").summary().totalAmount());

            // Empty search triggers empty metric
            when(embeddingModel.embed("no-match")).thenThrow(new IllegalStateException("onnx failed"));
            assertTrue(retriever.search("no-match", 3).isEmpty());
            assertEquals(1.0, meterRegistry.get("currency_analyzer_rag_embedding_total").tag("outcome", "error").counter().count());
            assertEquals(1.0, meterRegistry.get("currency_analyzer_rag_empty_total").tag("mode", "empty").counter().count());
        } finally {
            retriever.shutdown();
        }
    }

    @Test
    void runsVectorAndLexicalSearchesConcurrentlyAndDegradesGracefullyOnLexicalFailure() {
        RagDocumentRepository repository = mock(RagDocumentRepository.class);
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        UUID docId = UUID.randomUUID();
        CountDownLatch bothStarted = new CountDownLatch(2);

        when(repository.isPgVectorAvailable()).thenReturn(true);
        when(embeddingModel.embed("carry strategy")).thenAnswer(invocation -> {
            bothStarted.countDown();
            assertTrue(
                bothStarted.await(3, TimeUnit.SECONDS),
                "vector and lexical search must execute concurrently without waiting on each other"
            );
            return new float[] {0.9f, 0.1f};
        });
        when(repository.searchByVector(any(float[].class), anyDouble(), anyInt())).thenReturn(List.of(
            new RagChunk.RagSearchHit(
                docId, "FX Carry", "carry.md", "upload", 0, "Rules",
                "Long high-yielding G10 currencies against low-yielding funding currencies with volatility targeting.", 0.78
            )
        ));
        when(repository.searchLexicalCandidates(anyString(), anyList(), anyInt())).thenAnswer(invocation -> {
            bothStarted.countDown();
            assertTrue(
                bothStarted.await(3, TimeUnit.SECONDS),
                "lexical search must run concurrently alongside embedding/vector search"
            );
            throw new IllegalStateException("transient lexical timeout");
        });

        RagChunkRetriever retriever = new RagChunkRetriever(repository, embeddingModel, 0.45);
        try {
            List<RagChunk.RagSearchHit> hits = retriever.search("carry strategy", 3);
            assertEquals(1, hits.size());
            assertEquals(docId, hits.getFirst().documentId());
        } finally {
            retriever.shutdown();
        }
    }
}
