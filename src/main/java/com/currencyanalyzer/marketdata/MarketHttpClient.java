package com.currencyanalyzer.marketdata;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;

/**
 * Shared HTTP/JSON transport, proxy resolution, and rounding utilities for market data providers.
 */
final class MarketHttpClient {

    private static final Logger log = LoggerFactory.getLogger(MarketHttpClient.class);
    private static final String HTTP_USER_AGENT = "Mozilla/5.0 (compatible; CurrencyAnalyzer/1.0)";

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    MarketHttpClient(RestClient restClient) {
        this.restClient = restClient;
        this.objectMapper = new ObjectMapper();
    }

    static RestClient buildRestClient(RestClient.Builder restClientBuilder) {
        HttpClient.Builder httpClientBuilder = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL);
        InetSocketAddress proxyAddress = resolveProxyAddress();
        if (proxyAddress != null) {
            log.info("Configuring market data HTTP client with proxy {}", proxyAddress);
            httpClientBuilder.proxy(ProxySelector.of(proxyAddress));
        }
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClientBuilder.build());
        requestFactory.setReadTimeout(Duration.ofSeconds(12));
        return restClientBuilder.requestFactory(requestFactory).build();
    }

    static InetSocketAddress resolveProxyAddress() {
        for (String envName : List.of("HTTPS_PROXY", "https_proxy", "HTTP_PROXY", "http_proxy")) {
            InetSocketAddress parsed = parseProxyAddress(System.getenv(envName));
            if (parsed != null) {
                return parsed;
            }
        }
        return null;
    }

    static InetSocketAddress parseProxyAddress(String proxyUrl) {
        if (proxyUrl == null || proxyUrl.isBlank()) {
            return null;
        }
        String candidate = proxyUrl.trim();
        if (!candidate.contains("://")) {
            candidate = "http://" + candidate;
        }
        try {
            URI uri = URI.create(candidate);
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return null;
            }
            int port = uri.getPort();
            if (port <= 0) {
                port = "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
            }
            if (port > 65535) {
                return null;
            }
            return new InetSocketAddress(host, port);
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    JsonNode getJson(String uriTemplate, Object... variables) {
        String response = restClient.get()
            .uri(uriTemplate, variables)
            .header("User-Agent", HTTP_USER_AGENT)
            .retrieve()
            .body(String.class);
        if (response == null || response.isBlank()) {
            throw new IllegalStateException("Market provider returned an empty response");
        }
        try {
            return objectMapper.readTree(response);
        } catch (Exception exception) {
            throw new IllegalStateException("Market provider returned invalid JSON", exception);
        }
    }

    static String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }

    static double round4(double value) {
        return Math.round(value * 10_000.0) / 10_000.0;
    }

    static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
