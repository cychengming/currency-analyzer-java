package com.currencyanalyzer.util;

/**
 * Normalizes untrusted values before writing them to structured/text logs to prevent log injection.
 */
public final class LogSanitizer {

    private LogSanitizer() {
    }

    public static String sanitize(String value) {
        if (value == null) {
            return "";
        }
        return value.replace('\r', '_').replace('\n', '_').replace('\t', ' ');
    }
}
