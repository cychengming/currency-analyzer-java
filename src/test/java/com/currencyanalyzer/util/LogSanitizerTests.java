package com.currencyanalyzer.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LogSanitizerTests {

    @Test
    void normalizesNullControlAndLineBreakCharactersWithoutAlteringSafeValues() {
        assertEquals("", LogSanitizer.sanitize(null));
        assertEquals("EUR/USD", LogSanitizer.sanitize("EUR/USD"));
        assertEquals("/api/trade/summary_User:admin", LogSanitizer.sanitize("/api/trade/summary\nUser:admin"));
        assertEquals("bad_input__forged entry", LogSanitizer.sanitize("bad\rinput\r\nforged\tentry"));
    }
}
