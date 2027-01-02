package com.currencyanalyzer.ai.mcp.client;

import com.currencyanalyzer.ai.chat.AiMetrics;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Clock;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SpringAiMcpServerEndpointTests {

    @Test
    void extractsLogicalNameMapsToolsAndExecutesCalls() {
        McpSyncClient client = mock(McpSyncClient.class);
        when(client.getClientInfo()).thenReturn(
            McpSchema.Implementation.builder("currency-analyzer-java - fred", "1.0.0").build()
        );
        when(client.getServerInfo()).thenReturn(
            McpSchema.Implementation.builder("fred-server", "2.1.0").build()
        );
        when(client.isInitialized()).thenReturn(false, false, true);

        McpSchema.Tool readTool = McpSchema.Tool.builder(
                "get_cpi",
                Map.of("type", "object", "properties", Map.of("country", Map.of("type", "string")))
            )
            .description("Fetch CPI")
            .annotations(new McpSchema.ToolAnnotations(null, true, false, true, false, false))
            .build();
        McpSchema.Tool nullAnnotationsTool = McpSchema.Tool.builder("publish_note", Map.of())
            .build();
        McpSchema.Tool nullHintTool = McpSchema.Tool.builder("unspecified_hint", Map.of())
            .description("No explicit readOnlyHint")
            .annotations(new McpSchema.ToolAnnotations(null, null, false, false, false, false))
            .build();
        McpSchema.Tool explicitFalseTool = McpSchema.Tool.builder("mutate_note", Map.of())
            .description("Mutate")
            .annotations(new McpSchema.ToolAnnotations(null, false, true, false, false, false))
            .build();
        when(client.listTools()).thenReturn(McpSchema.ListToolsResult.builder(
            Arrays.asList(readTool, nullAnnotationsTool, nullHintTool, explicitFalseTool, null)
        ).build());
        McpSchema.Content nonText = mock(McpSchema.Content.class);
        when(nonText.toString()).thenReturn("BinarySummary");
        when(client.callTool(any(McpSchema.CallToolRequest.class))).thenReturn(
            McpSchema.CallToolResult.builder(
                Arrays.asList(
                    McpSchema.TextContent.builder("Line 1").build(),
                    null,
                    McpSchema.TextContent.builder(" ").build(),
                    nonText
                )
            )
                .isError(false)
                .build()
        );

        SpringAiMcpServerEndpoint endpoint = new SpringAiMcpServerEndpoint(client);
        assertEquals("fred", endpoint.serverName());
        assertEquals("fred-server:2.1.0", endpoint.serverImplementation());

        List<McpServerEndpoint.DiscoveredTool> tools = endpoint.listTools();
        assertEquals(4, tools.size());
        assertEquals("get_cpi", tools.get(0).name());
        assertTrue(tools.get(0).readOnlyHint());
        assertTrue(tools.get(0).inputSchemaJson().contains("\"country\""));
        assertEquals("publish_note", tools.get(1).name());
        assertFalse(tools.get(1).readOnlyHint());
        assertEquals("", tools.get(1).description());
        assertEquals("{\"type\":\"object\",\"properties\":{}}", tools.get(1).inputSchemaJson());
        assertEquals("unspecified_hint", tools.get(2).name());
        assertFalse(tools.get(2).readOnlyHint());
        assertFalse(tools.get(3).readOnlyHint());

        McpServerEndpoint.ToolInvocationOutcome outcome = endpoint.callTool("get_cpi", Map.of("country", "US"));
        assertFalse(outcome.isError());
        assertEquals("Line 1\nBinarySummary", outcome.textContent());

        ArgumentCaptor<McpSchema.CallToolRequest> requestCaptor = ArgumentCaptor.forClass(McpSchema.CallToolRequest.class);
        verify(client).callTool(requestCaptor.capture());
        verify(client, times(1)).initialize();
        assertEquals("get_cpi", requestCaptor.getValue().name());
        assertEquals(Map.of("country", "US"), requestCaptor.getValue().arguments());
    }

    @Test
    void fallsBackCleanlyForMissingServerInfoNullResultsAndBlankNames() {
        McpSyncClient client = mock(McpSyncClient.class);
        when(client.getClientInfo()).thenReturn(null);
        when(client.getServerInfo()).thenReturn(new McpSchema.Implementation("Macro Feed Server", null, "", null, null, null));
        when(client.listTools()).thenReturn(null);
        when(client.callTool(any(McpSchema.CallToolRequest.class))).thenReturn(
            McpSchema.CallToolResult.builder(List.of())
                .isError(true)
                .structuredContent(Map.of("reason", "rate_limited"))
                .build()
        );

        SpringAiMcpServerEndpoint endpoint = new SpringAiMcpServerEndpoint(client);
        assertEquals("macro_feed_server", endpoint.serverName());
        assertEquals("Macro Feed Server", endpoint.serverImplementation());
        assertTrue(endpoint.listTools().isEmpty());

        McpServerEndpoint.ToolInvocationOutcome outcome = endpoint.callTool("ping", null);
        assertTrue(outcome.isError());
        assertTrue(outcome.textContent().contains("rate_limited"));

        McpSyncClient uninitializedClient = mock(McpSyncClient.class);
        when(uninitializedClient.getClientInfo()).thenThrow(new IllegalStateException("not ready"));
        when(uninitializedClient.getServerInfo()).thenThrow(new IllegalStateException("not ready"));
        when(uninitializedClient.listTools()).thenReturn(McpSchema.ListToolsResult.builder(List.of()).build());
        when(uninitializedClient.callTool(any(McpSchema.CallToolRequest.class))).thenReturn(null);

        SpringAiMcpServerEndpoint fallback = new SpringAiMcpServerEndpoint(uninitializedClient);
        assertEquals("external", fallback.serverName());
        assertEquals("", fallback.serverImplementation());
        assertTrue(fallback.listTools().isEmpty());
        assertEquals(new McpServerEndpoint.ToolInvocationOutcome(false, ""), fallback.callTool("noop", Map.of()));
    }

    @Test
    void clampsGatewayPropertiesAndBuildsGatewayFromConfiguration() {
        McpClientGatewayProperties props = new McpClientGatewayProperties();
        props.setDefaultTimeoutSeconds(999);
        props.setDefaultMaxConcurrentCalls(0);
        props.setDefaultMaxResultChars(10);
        props.setCircuitBreakerFailureThreshold(100);
        props.setCircuitBreakerOpenSeconds(1);
        props.setToolListCacheTtlSeconds(99999);

        assertEquals(60, props.getDefaultTimeoutSeconds());
        assertEquals(1, props.getDefaultMaxConcurrentCalls());
        assertEquals(256, props.getDefaultMaxResultChars());
        assertEquals(50, props.getCircuitBreakerFailureThreshold());
        assertEquals(5, props.getCircuitBreakerOpenSeconds());
        assertEquals(3600, props.getToolListCacheTtlSeconds());

        McpClientGatewayProperties.ServerPolicy policy = new McpClientGatewayProperties.ServerPolicy();
        policy.setTimeoutSeconds(120);
        policy.setMaxConcurrentCalls(64);
        policy.setMaxResultChars(20_000);
        policy.setAllowedTools(Arrays.asList(" read_one ", null, "*", "read_one"));
        assertEquals(60, policy.getTimeoutSeconds());
        assertEquals(32, policy.getMaxConcurrentCalls());
        assertEquals(16_000, policy.getMaxResultChars());
        assertEquals(List.of("read_one"), policy.getAllowedTools());

        McpClientGatewayProperties.ServerPolicy defaults = new McpClientGatewayProperties.ServerPolicy();
        assertNull(defaults.getTimeoutSeconds());
        assertNull(defaults.getMaxConcurrentCalls());
        assertNull(defaults.getMaxResultChars());
        assertEquals(15, defaults.effectiveTimeoutSeconds(15));
        assertEquals(3, defaults.effectiveMaxConcurrentCalls(3));
        assertEquals(2048, defaults.effectiveMaxResultChars(2048));

        Map<String, McpClientGatewayProperties.ServerPolicy> rawServers = new LinkedHashMap<>();
        rawServers.put("  FRED ", policy);
        rawServers.put(" ", defaults);
        rawServers.put("null_val", null);
        props.setServers(rawServers);
        assertEquals(1, props.getServers().size());
        assertTrue(props.policyFor("fred").isPresent());
        assertTrue(props.policyFor("").isEmpty());
        assertTrue(props.policyFor("missing").isEmpty());

        McpSyncClient client = mock(McpSyncClient.class);
        when(client.getClientInfo()).thenReturn(McpSchema.Implementation.builder("app - fred", "1.0").build());
        when(client.getServerInfo()).thenReturn(McpSchema.Implementation.builder("fred", "1.0").build());
        when(client.listTools()).thenReturn(McpSchema.ListToolsResult.builder(List.of()).build());

        @SuppressWarnings("unchecked")
        ObjectProvider<List<McpSyncClient>> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable(any())).thenReturn(Arrays.asList(client, null));

        McpClientGatewayConfiguration config = new McpClientGatewayConfiguration();
        props.setEnabled(true);
        policy.setEnabled(true);
        McpClientToolGateway gateway = config.mcpClientToolGateway(provider, props, AiMetrics.noop(), Clock.systemUTC());
        try {
            assertTrue(gateway.isEnabled());
            assertEquals(1, gateway.serverStatuses().size());
            assertEquals("fred", gateway.serverStatuses().getFirst().serverName());
        } finally {
            gateway.shutdown();
        }
    }
}
