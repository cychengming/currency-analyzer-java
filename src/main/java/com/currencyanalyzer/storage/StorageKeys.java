package com.currencyanalyzer.storage;

/**
 * Normalizes object-storage listing prefixes so a prefix cannot escape its directory.
 * {@code knowledge} is treated as {@code knowledge/} and therefore does not match
 * {@code knowledge-other}. A caller-supplied trailing slash is preserved. Blank means
 * the whole configured bucket. {@code ..} and control characters are rejected.
 */
final class StorageKeys {

    private static final int FIRST_PRINTABLE = 0x20;
    private static final int DELETE = 0x7F;

    private StorageKeys() {
    }

    static String normalizeListPrefix(String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return "";
        }
        String cleaned = prefix.replace('\\', '/').trim();
        while (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.isEmpty()) {
            return "";
        }
        if (cleaned.contains("..") || containsControl(cleaned)) {
            throw new IllegalArgumentException("Invalid storage prefix");
        }
        if (!cleaned.endsWith("/")) {
            return cleaned + "/";
        }
        return cleaned;
    }

    private static boolean containsControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < FIRST_PRINTABLE || c == DELETE) {
                return true;
            }
        }
        return false;
    }
}
