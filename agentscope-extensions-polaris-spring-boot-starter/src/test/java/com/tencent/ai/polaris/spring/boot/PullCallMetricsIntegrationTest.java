/*
 * Tencent is pleased to support the open source community by making agentscope-extensions-polaris available.
 *
 * Copyright (C) 2026 Tencent. All rights reserved.
 *
 * Licensed under the BSD 3-Clause License (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://opensource.org/licenses/BSD-3-Clause
 *
 * Unless required by applicable law or agreed to in writing, software distributed
 * under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR
 * CONDITIONS OF ANY KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations under the License.
 */

package com.tencent.ai.polaris.spring.boot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tencent.ai.polaris.a2a.discovery.PolarisAgentCardResolver;
import com.tencent.ai.polaris.a2a.util.AgentCardCodec;
import com.tencent.ai.polaris.core.PolarisContextManager;
import com.tencent.ai.polaris.core.PolarisServerProperties;
import com.tencent.ai.polaris.core.PolarisServerProperties.CallReporting.Mode;
import com.tencent.ai.polaris.mcp.client.PolarisMcpClientBuilder;
import com.tencent.ai.polaris.mcp.discovery.PolarisMcpServerManager;
import com.tencent.polaris.api.core.ConsumerAPI;
import com.tencent.polaris.api.pojo.DefaultInstance;
import com.tencent.polaris.api.pojo.DefaultServiceInstances;
import com.tencent.polaris.api.pojo.ServiceKey;
import com.tencent.polaris.api.rpc.GetHealthyInstancesRequest;
import com.tencent.polaris.api.rpc.InstancesResponse;
import com.tencent.polaris.api.rpc.ServiceCallResult;
import io.a2a.spec.AgentCapabilities;
import io.a2a.spec.AgentCard;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PullCallMetricsIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String HOST = "127.0.0.1";
    private static final String NAMESPACE = "default";
    private static final String AGENT = "helper-agent";
    private static final String TOOLS = "document-tools";
    private static final String MCP_PATH = "/mcp";
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(10);

    @Test
    void scrapesMetricsFromRealA2aAndMcpHttpCalls() throws Exception {
        HttpServer remote = HttpServer.create(new InetSocketAddress(HOST, 0), 0);
        AtomicInteger agentCalls = new AtomicInteger();
        AtomicInteger toolCalls = new AtomicInteger();
        AtomicInteger pushes = new AtomicInteger();
        remote.createContext("/agent", exchange -> respondToAgent(exchange, agentCalls));
        remote.createContext(MCP_PATH, exchange -> respondToMcp(exchange, toolCalls));
        remote.createContext("/metrics/job", exchange -> {
            pushes.incrementAndGet();
            respond(exchange, 202, null);
        });
        remote.start();
        try {
            int remotePort = remote.getAddress().getPort();
            int pullPort = availablePort();
            var properties = new PolarisServerProperties(HOST + ":" + remotePort);
            var reporting = properties.getCallReporting();
            reporting.setEnabled(true);
            reporting.setMode(Mode.PULL);
            properties.getAdmin().setPort(pullPort);
            reporting.setPushGatewayAddress(HOST + ":" + remotePort);

            try (var sdk = new PolarisContextManager(properties)) {
                var discovery = stubDiscovery(sdk, remotePort);
                callAgent(discovery);
                callTools(discovery);
                assertThat(agentCalls.get()).isEqualTo(2);
                assertThat(toolCalls.get()).isEqualTo(3);

                String metrics = scrape(pullPort);
                assertCallMetrics(metrics, AGENT, remotePort, "a2a", "call", "success", 1);
                assertCallMetrics(metrics, AGENT, remotePort, "a2a", "call", "fail", 1);
                assertMcpMetrics(metrics, remotePort);
                assertThat(pushes.get()).isZero();
            }
        } finally {
            remote.stop(0);
        }
    }

    private static PolarisContextManager stubDiscovery(PolarisContextManager sdk, int port) {
        var card = new AgentCard.Builder().name(AGENT).description(AGENT).version("1.0.0")
                .url("http://" + HOST + ":" + port + "/agent")
                .capabilities(new AgentCapabilities(false, false, false, List.of()))
                .defaultInputModes(List.of("text")).defaultOutputModes(List.of("text")).skills(List.of())
                .build();
        var agent = instance(AGENT, port, "http", Map.of("ai-agent-card", AgentCardCodec.toJson(card)));
        var tools = instance(TOOLS, port, "mcp-streamable-http", Map.of("mcp-endpoint-path", MCP_PATH));
        ConsumerAPI consumer = mock(ConsumerAPI.class);
        when(consumer.getHealthyInstances(any())).thenAnswer(invocation -> {
            GetHealthyInstancesRequest request = invocation.getArgument(0);
            var instance = AGENT.equals(request.getService()) ? agent : tools;
            return new InstancesResponse(new DefaultServiceInstances(
                    new ServiceKey(request.getNamespace(), request.getService()), List.of(instance)), null, null);
        });
        doAnswer(invocation -> {
            sdk.consumerAPI().updateServiceCallResult(invocation.getArgument(0));
            return null;
        }).when(consumer).updateServiceCallResult(any());
        var context = mock(PolarisContextManager.class);
        when(context.consumerAPI()).thenReturn(consumer);
        when(context.getNamespace()).thenReturn(sdk.getNamespace());
        when(context.isCallReportingEnabled()).thenReturn(sdk.isCallReportingEnabled());
        return context;
    }

    private static DefaultInstance instance(String service, int port, String protocol, Map<String, String> metadata) {
        var instance = new DefaultInstance();
        instance.setId(service);
        instance.setHost(HOST);
        instance.setPort(port);
        instance.setProtocol(protocol);
        instance.setHealthy(true);
        instance.setWeight(100);
        instance.setMetadata(metadata);
        return instance;
    }

    private static void callAgent(PolarisContextManager discovery) {
        try (var resolver = new PolarisAgentCardResolver(discovery)) {
            var agent = resolver.agentBuilder(AGENT).build();
            var question = Msg.builder().role(MsgRole.USER).content(TextBlock.builder().text("question").build())
                    .build();
            assertThat(agent.call(List.of(question)).block(CALL_TIMEOUT).getTextContent()).isEqualTo("reply");
            assertThrows(RuntimeException.class, () -> agent.call(List.of(question)).block(CALL_TIMEOUT));
        }
    }

    private static void callTools(PolarisContextManager discovery) {
        try (var manager = new PolarisMcpServerManager(discovery);
                var client = PolarisMcpClientBuilder.create(TOOLS, manager).requestTimeout(CALL_TIMEOUT).build()) {
            assertThat(client.callTool("lookup", Map.of()).block(CALL_TIMEOUT).isError()).isFalse();
            assertThat(client.callTool("summarize", Map.of()).block(CALL_TIMEOUT).isError()).isFalse();
            assertThat(client.callTool("lookup", Map.of()).block(CALL_TIMEOUT).isError()).isTrue();
        }
    }

    private static void respondToAgent(HttpExchange exchange, AtomicInteger calls) throws IOException {
        var request = JSON.readTree(exchange.getRequestBody());
        var response = rpcResponse(request.get("id"));
        if (calls.incrementAndGet() == 1) {
            response.set("result", JSON.readTree("""
                    {"kind":"message","role":"agent","messageId":"reply-1",
                     "parts":[{"kind":"text","text":"reply"}]}
                    """));
            respond(exchange, 200, response);
        } else {
            response.putObject("error").put("code", -32603).put("message", "test failure");
            respond(exchange, 200, response);
        }
    }

    private static void respondToMcp(HttpExchange exchange, AtomicInteger calls) throws IOException {
        if (!"POST".equals(exchange.getRequestMethod())) {
            respond(exchange, 405, null);
            return;
        }
        var request = JSON.readTree(exchange.getRequestBody());
        if (!request.has("id")) {
            respond(exchange, 202, null);
            return;
        }
        var response = rpcResponse(request.get("id"));
        var result = response.putObject("result");
        switch (request.path("method").asText()) {
            case "initialize" -> {
                result.put("protocolVersion", request.path("params").path("protocolVersion").asText());
                result.putObject("capabilities").putObject("tools");
                result.putObject("serverInfo").put("name", TOOLS).put("version", "1.0.0");
            }
            case "tools/list" -> {
                var tools = result.putArray("tools");
                for (String name : List.of("lookup", "summarize")) {
                    tools.addObject().put("name", name).putObject("inputSchema").put("type", "object");
                }
            }
            case "tools/call" -> {
                result.put("isError", calls.incrementAndGet() == 3);
                result.putArray("content").addObject().put("type", "text").put("text", "tool reply");
            }
            default -> {
                response.remove("result");
                response.putObject("error").put("code", -32601).put("message", "unknown method");
            }
        }
        respond(exchange, 200, response);
    }

    private static ObjectNode rpcResponse(JsonNode id) {
        var response = JSON.createObjectNode().put("jsonrpc", "2.0");
        response.set("id", id);
        return response;
    }

    private static void respond(HttpExchange exchange, int status, ObjectNode body) throws IOException {
        try (exchange) {
            if (body == null) {
                exchange.sendResponseHeaders(status, -1);
            } else {
                byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, payload.length);
                exchange.getResponseBody().write(payload);
            }
        }
    }

    private static int availablePort() throws IOException {
        try (var socket = new ServerSocket(0, 1, InetAddress.getByName(HOST))) {
            return socket.getLocalPort();
        }
    }

    private static String scrape(int port) throws IOException, InterruptedException {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        var request = HttpRequest.newBuilder(URI.create("http://" + HOST + ":" + port + "/metrics"))
                .timeout(Duration.ofSeconds(2)).build();
        long deadline = System.nanoTime() + Duration.ofSeconds(40).toNanos();
        String metrics;
        do {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            metrics = response.body();
            if (metrics.contains("callee_service=\"" + AGENT + "\"")
                    && metrics.contains("callee_service=\"" + TOOLS + "\"")) {
                return metrics;
            }
            Thread.sleep(500);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("A2A and MCP metrics were not scraped:\n" + metrics);
    }

    private static void assertMcpMetrics(String metrics, int port) {
        boolean separateToolApi = Arrays.stream(ServiceCallResult.class.getMethods())
                .anyMatch(method -> method.getName().equals("setTool") && method.getParameterCount() == 1);
        if (separateToolApi) {
            assertCallMetrics(metrics, TOOLS, port, "mcp", MCP_PATH, "success", 2);
            assertCallMetrics(metrics, TOOLS, port, "mcp", MCP_PATH, "fail", 1);
        } else {
            assertCallMetrics(metrics, TOOLS, port, "mcp", "lookup", "success", 1);
            assertCallMetrics(metrics, TOOLS, port, "mcp", "summarize", "success", 1);
            assertCallMetrics(metrics, TOOLS, port, "mcp", "lookup", "fail", 1);
        }
        assertThat(metrics).doesNotContain("callee_tool=");
    }

    private static void assertCallMetrics(String metrics, String service, int port, String type, String method,
            String result, int count) {
        var samples = metrics.lines()
                .filter(line -> line.contains("callee_service=\"" + service + "\""))
                .filter(line -> line.contains("callee_namespace=\"" + NAMESPACE + "\""))
                .filter(line -> line.contains("callee_instance=\"" + HOST + ":" + port + "\""))
                .filter(line -> line.contains("callee_instance_type=\"" + type + "\""))
                .filter(line -> line.contains("callee_method=\"" + method + "\""))
                .filter(line -> line.contains("callee_result=\"" + result + "\""))
                .toList();
        assertThat(sample(samples, "upstream_rq_total", metrics)).isEqualTo(count);
        assertThat(sample(samples, "upstream_rq_success", metrics)).isEqualTo("success".equals(result) ? count : 0);
        double sum = sample(samples, "upstream_rq_timeout", metrics);
        double min = sample(samples, "upstream_rq_min_timeout", metrics);
        double max = sample(samples, "upstream_rq_max_timeout", metrics);
        assertThat(min).isBetween(0.0, max);
        assertThat(sum).isBetween(max, max * count);
        if (count == 1) {
            assertThat(sum).isEqualTo(min).isEqualTo(max);
        }
    }

    private static double sample(List<String> samples, String name, String metrics) {
        var matches = samples.stream().filter(line -> line.startsWith(name + "{")).toList();
        assertThat(matches).as("%s in scraped metrics:%n%s", name, metrics).hasSize(1);
        return Double.parseDouble(matches.get(0).split("} ", 2)[1]);
    }
}
