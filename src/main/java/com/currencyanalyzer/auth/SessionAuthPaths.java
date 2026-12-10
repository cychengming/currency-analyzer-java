package com.currencyanalyzer.auth;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Session rehydration and account checks apply to the interactive API and to the
 * live-rate socket. {@code /ws/live-rates} uses the same authenticated session as
 * {@code GET /api/live-rates} and is not anonymous.
 */
public final class SessionAuthPaths {

    public static final String LIVE_RATES_SOCKET = "/ws/live-rates";

    private SessionAuthPaths() {
    }

    static boolean skipsSessionAuthentication(HttpServletRequest request) {
        if (request == null) {
            return true;
        }
        String path = request.getRequestURI();
        if (path == null) {
            return true;
        }
        if (LIVE_RATES_SOCKET.equals(path)) {
            return false;
        }
        if (!path.startsWith("/api/")) {
            return true;
        }
        return "/api/auth/login".equals(path)
            || "/api/auth/register".equals(path)
            || "/api/auth/csrf".equals(path);
    }
}
