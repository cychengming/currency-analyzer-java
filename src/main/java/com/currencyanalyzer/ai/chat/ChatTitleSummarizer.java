package com.currencyanalyzer.ai.chat;

import java.util.Locale;
import java.util.Set;

/**
 * Builds a short sidebar title from the first user message without calling a model.
 * Keeps the full prompt as the message body. Uses the currency pair plus an intent
 * when both are present, otherwise the first clause, capped to sidebar width.
 * Chinese wording is used only when the user wrote Chinese.
 */
public final class ChatTitleSummarizer {

    static final int MAX_WIDTH = 36;

    private static final String FALLBACK = "New conversation";
    private static final Set<String> CURRENCIES = Set.of(
        "USD", "EUR", "GBP", "JPY", "CNY", "CNH", "AUD", "CAD", "CHF", "NZD",
        "HKD", "SGD", "KRW", "INR", "MXN", "BRL", "ZAR", "SEK", "NOK", "DKK",
        "TRY", "THB", "TWD", "PLN", "CZK", "HUF", "ILS", "SAR", "AED"
    );

    private ChatTitleSummarizer() {
    }

    public static String summarize(String content) {
        String normalized = collapse(content);
        if (normalized.isEmpty() || !hasWords(normalized)) {
            return FALLBACK;
        }
        boolean chinese = writtenInChinese(normalized);
        String pair = findPair(normalized);
        String intent = findIntent(normalized, chinese);
        if (pair != null && intent != null) {
            return cap(pair + " " + intent);
        }
        String clause = firstClause(stripParentheticals(normalized));
        if (!hasWords(clause)) {
            return pair == null ? FALLBACK : pair;
        }
        if (pair != null && displayWidth(clause) > MAX_WIDTH) {
            return pair;
        }
        return cap(clause);
    }

    private static String findIntent(String text, boolean chinese) {
        String lower = text.toLowerCase(Locale.ROOT);
        boolean alert = containsAny(lower, "alert", "alarm", "notify")
            || containsAny(text, "警报", "提醒", "预警", "关注");
        boolean levels = containsAny(lower, "key level", "levels", "support", "resistance")
            || containsAny(text, "价位", "支撑", "阻力", "关口");
        boolean comparison = containsAny(lower, "compar", "correlation", "versus", " vs ")
            || containsAny(text, "对比", "比较", "相关");
        boolean risk = containsAny(lower, "risk", "position size", "sizing", "kelly")
            || containsAny(text, "风险", "仓位");
        boolean history = containsAny(lower, "history", "historical", "price action")
            || containsAny(text, "走势", "历史", "行情");
        boolean analysis = containsAny(lower, "analy") || text.contains("分析");
        if (alert && levels) {
            return chinese ? "关键价位" : "alert levels";
        }
        if (alert) {
            return chinese ? "预警" : "alerts";
        }
        if (levels) {
            return chinese ? "关键价位" : "key levels";
        }
        if (comparison) {
            return chinese ? "对比" : "comparison";
        }
        if (risk) {
            return chinese ? "风险" : "risk";
        }
        if (history) {
            return chinese ? "价格走势" : "price history";
        }
        if (analysis) {
            return chinese ? "分析" : "analysis";
        }
        return null;
    }

    private static String findPair(String text) {
        String upper = text.toUpperCase(Locale.ROOT);
        for (int index = 0; index + 7 <= upper.length(); index++) {
            if (!boundaryBefore(upper, index)) {
                continue;
            }
            String base = upper.substring(index, index + 3);
            char separator = upper.charAt(index + 3);
            String quote = upper.substring(index + 4, index + 7);
            if ((separator == '/' || separator == '-')
                && CURRENCIES.contains(base)
                && CURRENCIES.contains(quote)
                && boundaryAfter(upper, index + 7)) {
                return base + "/" + quote;
            }
        }
        for (int index = 0; index + 6 <= upper.length(); index++) {
            if (!boundaryBefore(upper, index) || !boundaryAfter(upper, index + 6)) {
                continue;
            }
            String base = upper.substring(index, index + 3);
            String quote = upper.substring(index + 3, index + 6);
            if (CURRENCIES.contains(base) && CURRENCIES.contains(quote)) {
                return base + "/" + quote;
            }
        }
        return chinesePair(text);
    }

    private static String chinesePair(String text) {
        String[][] names = {
            {"人民币", "CNY"},
            {"美元", "USD"},
            {"欧元", "EUR"},
            {"英镑", "GBP"},
            {"日元", "JPY"},
            {"澳元", "AUD"},
            {"加元", "CAD"},
            {"瑞郎", "CHF"},
            {"港币", "HKD"},
            {"纽元", "NZD"}
        };
        for (String[] base : names) {
            int from = 0;
            while (from < text.length()) {
                int at = text.indexOf(base[0], from);
                if (at < 0) {
                    break;
                }
                int after = at + base[0].length();
                if (after < text.length() && (text.charAt(after) == '兑' || text.charAt(after) == '/')) {
                    String rest = text.substring(after + 1);
                    for (String[] quote : names) {
                        if (rest.startsWith(quote[0])) {
                            return base[1] + "/" + quote[1];
                        }
                    }
                }
                from = at + base[0].length();
            }
        }
        return null;
    }

    private static String stripParentheticals(String text) {
        StringBuilder out = new StringBuilder(text.length());
        int depth = 0;
        for (int index = 0; index < text.length(); ) {
            int codePoint = text.codePointAt(index);
            if (codePoint == '(' || codePoint == '（') {
                depth++;
            } else if ((codePoint == ')' || codePoint == '）') && depth > 0) {
                depth--;
            } else if (depth == 0) {
                out.appendCodePoint(codePoint);
            }
            index += Character.charCount(codePoint);
        }
        return collapse(out.toString());
    }

    private static String firstClause(String text) {
        for (int index = 0; index < text.length(); ) {
            int codePoint = text.codePointAt(index);
            if (codePoint == '?' || codePoint == '!' || codePoint == '。' || codePoint == '？'
                || codePoint == '！' || codePoint == '\n') {
                return text.substring(0, index).trim();
            }
            if (codePoint == '.') {
                int previous = index == 0 ? -1 : text.codePointBefore(index);
                int nextIndex = index + 1;
                int next = nextIndex >= text.length() ? -1 : text.codePointAt(nextIndex);
                boolean decimal = isDigit(previous) && isDigit(next);
                if (!decimal && (next < 0 || Character.isWhitespace(next))) {
                    return text.substring(0, index).trim();
                }
            }
            index += Character.charCount(codePoint);
        }
        return text.trim();
    }

    private static String cap(String title) {
        String trimmed = collapse(title);
        if (!hasWords(trimmed)) {
            return FALLBACK;
        }
        if (displayWidth(trimmed) <= MAX_WIDTH) {
            return trimmed;
        }
        String limited = takeWidth(trimmed, MAX_WIDTH - 3);
        int space = limited.lastIndexOf(' ');
        if (space >= 8) {
            limited = limited.substring(0, space);
        }
        return limited.stripTrailing() + "...";
    }

    private static String takeWidth(String text, int maxWidth) {
        int width = 0;
        int end = 0;
        while (end < text.length()) {
            int codePoint = text.codePointAt(end);
            int next = width + widthOf(codePoint);
            if (next > maxWidth) {
                break;
            }
            width = next;
            end += Character.charCount(codePoint);
        }
        return text.substring(0, end);
    }

    private static int displayWidth(String text) {
        int width = 0;
        for (int index = 0; index < text.length(); ) {
            int codePoint = text.codePointAt(index);
            width += widthOf(codePoint);
            index += Character.charCount(codePoint);
        }
        return width;
    }

    private static int widthOf(int codePoint) {
        if (isCjk(codePoint) || (codePoint >= 0xFF00 && codePoint <= 0xFF60)) {
            return 2;
        }
        return 1;
    }

    private static boolean writtenInChinese(String text) {
        int count = 0;
        for (int index = 0; index < text.length(); ) {
            int codePoint = text.codePointAt(index);
            if (isCjk(codePoint)) {
                count++;
                if (count >= 2) {
                    return true;
                }
            }
            index += Character.charCount(codePoint);
        }
        return false;
    }

    private static boolean isCjk(int codePoint) {
        Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
        return script == Character.UnicodeScript.HAN
            || script == Character.UnicodeScript.HIRAGANA
            || script == Character.UnicodeScript.KATAKANA
            || script == Character.UnicodeScript.HANGUL;
    }

    private static boolean hasWords(String text) {
        for (int index = 0; index < text.length(); ) {
            int codePoint = text.codePointAt(index);
            if (Character.isLetterOrDigit(codePoint) || isCjk(codePoint)) {
                return true;
            }
            index += Character.charCount(codePoint);
        }
        return false;
    }

    private static boolean containsAny(String text, String... needles) {
        for (String needle : needles) {
            if (text.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static boolean boundaryBefore(String text, int index) {
        return index == 0 || !Character.isLetter(text.charAt(index - 1));
    }

    private static boolean boundaryAfter(String text, int index) {
        return index >= text.length() || !Character.isLetter(text.charAt(index));
    }

    private static boolean isDigit(int codePoint) {
        return codePoint >= '0' && codePoint <= '9';
    }

    private static String collapse(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length());
        boolean pendingSpace = false;
        for (int index = 0; index < value.length(); ) {
            int codePoint = value.codePointAt(index);
            if (Character.isWhitespace(codePoint)) {
                pendingSpace = out.length() > 0;
            } else {
                if (pendingSpace) {
                    out.append(' ');
                    pendingSpace = false;
                }
                out.appendCodePoint(codePoint);
            }
            index += Character.charCount(codePoint);
        }
        return out.toString();
    }
}
