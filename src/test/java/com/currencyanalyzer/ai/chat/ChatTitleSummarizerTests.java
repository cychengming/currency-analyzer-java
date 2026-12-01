package com.currencyanalyzer.ai.chat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatTitleSummarizerTests {

    @Test
    void summarizesPairAndIntentInsteadOfTheRawPrompt() {
        String prompt = "Analyze USD/CNY (live spot 6.6604, 24h +0.09%) using recent price history "
            + "and any relevant notes in our knowledge base. What key levels should I watch for alerts?";

        String title = ChatTitleSummarizer.summarize(prompt);

        assertEquals("USD/CNY alert levels", title);
        assertFalse(title.contains("6.6604"));
        assertTrue(title.length() <= ChatTitleSummarizer.MAX_WIDTH);
    }

    @Test
    void usesAShortChineseTitleWhenTheUserWroteChinese() {
        String title = ChatTitleSummarizer.summarize(
            "分析美元兑人民币最近走势，该关注哪些关键价位？"
        );

        assertEquals("USD/CNY 关键价位", title);
    }

    @Test
    void keepsAShortEnglishClauseAndCapsALongOne() {
        assertEquals("What is the carry trade", ChatTitleSummarizer.summarize("What is the carry trade?"));
        assertEquals("Spot 6.6604 is firm", ChatTitleSummarizer.summarize("Spot 6.6604 is firm. What next?"));
        assertEquals("EUR/USD comparison", ChatTitleSummarizer.summarize(
            "Compare EUR/USD and GBP/USD correlation this week."
        ));
        assertEquals("USD/CNY key levels", ChatTitleSummarizer.summarize("USDCNY levels please"));
        assertEquals("USD/JPY price history", ChatTitleSummarizer.summarize("Show USD/JPY price history"));

        String longTitle = ChatTitleSummarizer.summarize(
            "Please explain the difference between spot trend alpha and interest-rate carry in much more detail"
        );
        assertTrue(longTitle.endsWith("..."));
        assertTrue(longTitle.length() <= ChatTitleSummarizer.MAX_WIDTH);
        assertFalse(longTitle.contains("  "));
    }

    @Test
    void coversIntentLabelsPairsAndSidebarTruncation() {
        assertEquals("EUR/USD alerts", ChatTitleSummarizer.summarize("Notify me about EUR/USD"));
        assertEquals("EUR/USD 预警", ChatTitleSummarizer.summarize("关注欧元/美元"));
        assertEquals("EUR/USD 对比", ChatTitleSummarizer.summarize("对比欧元/美元"));
        assertEquals("EUR/USD 风险", ChatTitleSummarizer.summarize("欧元/美元仓位"));
        assertEquals("GBP/JPY 价格走势", ChatTitleSummarizer.summarize("英镑兑日元走势"));
        assertEquals("GBP/JPY 分析", ChatTitleSummarizer.summarize("分析英镑兑日元"));
        assertEquals("EUR/USD", ChatTitleSummarizer.summarize(
            "EUR-USD please describe the weather in great detail for the entire coming week and the weekend too"
        ));
        assertEquals("New conversation", ChatTitleSummarizer.summarize("(hello)"));
        assertEquals("Watch this", ChatTitleSummarizer.summarize("Watch this!\nthen more"));
        assertTrue(ChatTitleSummarizer.summarize("这是一段没有空格的很长中文标题用来测试侧边栏截断").endsWith("..."));
        assertEquals("USD/CNY 关键价位", ChatTitleSummarizer.summarize("USD/CNY（现货）key levels"));
    }

    @Test
    void usesAFallbackWhenTheMessageHasNoWords() {
        assertEquals("New conversation", ChatTitleSummarizer.summarize(null));
        assertEquals("New conversation", ChatTitleSummarizer.summarize("   \n  "));
        assertEquals("New conversation", ChatTitleSummarizer.summarize("???"));
    }
}
