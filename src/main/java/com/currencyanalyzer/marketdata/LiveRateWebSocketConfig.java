package com.currencyanalyzer.marketdata;

import com.currencyanalyzer.auth.SessionAuthPaths;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * Registers {@code /ws/live-rates}. Allowed origins stay at Spring's default
 * (same-origin only). The path is not permitAll; {@code WebSecurityConfig}
 * requires authentication, matching {@code GET /api/live-rates}.
 */
@Configuration
@EnableWebSocket
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class LiveRateWebSocketConfig implements WebSocketConfigurer {

    private final LiveRateWebSocketHandler handler;

    public LiveRateWebSocketConfig(LiveRateWebSocketHandler handler) {
        this.handler = handler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, SessionAuthPaths.LIVE_RATES_SOCKET);
    }
}
