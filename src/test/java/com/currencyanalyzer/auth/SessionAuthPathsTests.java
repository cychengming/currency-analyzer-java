package com.currencyanalyzer.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SessionAuthPathsTests {

    @Test
    void liveRateSocketUsesTheSameSessionChecksAsTheLiveRateApi() {
        assertFalse(SessionAuthPaths.skipsSessionAuthentication(
            new MockHttpServletRequest("GET", "/ws/live-rates")));
        assertFalse(SessionAuthPaths.skipsSessionAuthentication(
            new MockHttpServletRequest("GET", "/api/live-rates")));
        assertTrue(SessionAuthPaths.skipsSessionAuthentication(
            new MockHttpServletRequest("POST", "/api/auth/login")));
        assertTrue(SessionAuthPaths.skipsSessionAuthentication(
            new MockHttpServletRequest("POST", "/api/auth/register")));
        assertTrue(SessionAuthPaths.skipsSessionAuthentication(
            new MockHttpServletRequest("GET", "/api/auth/csrf")));
        assertTrue(SessionAuthPaths.skipsSessionAuthentication(
            new MockHttpServletRequest("GET", "/static/dashboard.js")));
        assertTrue(SessionAuthPaths.skipsSessionAuthentication(
            new MockHttpServletRequest("GET", "/ws/live-rates/../admin")));
        assertTrue(SessionAuthPaths.skipsSessionAuthentication(null));

        HttpServletRequest missingUri = mock(HttpServletRequest.class);
        when(missingUri.getRequestURI()).thenReturn(null);
        assertTrue(SessionAuthPaths.skipsSessionAuthentication(missingUri));
    }
}
