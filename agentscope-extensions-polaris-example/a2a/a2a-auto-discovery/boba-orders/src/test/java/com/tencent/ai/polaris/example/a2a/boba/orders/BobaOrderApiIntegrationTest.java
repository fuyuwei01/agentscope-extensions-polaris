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

package com.tencent.ai.polaris.example.a2a.boba.orders;

import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.core.util.JsonUtils;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

@SpringBootTest(webEnvironment = RANDOM_PORT, properties = {
        "agentscope.agent.enabled=false", "agentscope.a2a.server.enabled=false", "agentscope.polaris.enabled=false"
})
class BobaOrderApiIntegrationTest {

    private static final String ORDERS = "/api/orders";
    private static final Pattern ORDER_ID = Pattern.compile("BOBA-\\d+");
    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private Toolkit toolkit;

    @Test
    void httpAndAgentToolsShareTheOrderLifecycle() throws Exception {
        var created = request("POST", ORDERS, """
                {"items":[{"drink":"云边茉莉","quantity":2},{"drink":"云谷燕麦","quantity":1}]}
                """);
        assertStatus(201, created);
        String location = created.headers().firstValue("Location").orElseThrow();
        String orderId = location.substring(ORDERS.length() + 1);
        assertTrue(created.body().contains("PLACED"));
        String lookup = tool("lookup_order", Map.of("order_id", orderId));
        assertTrue(lookup.contains("云边茉莉 × 2、云谷燕麦 × 1"), lookup);

        String updated = tool("update_order", Map.of("order_id", orderId, "items",
                List.of(Map.of("drink", "云桃乌龙", "quantity", 3))));
        assertTrue(updated.contains("修改成功"), updated);
        var updatedOrder = request("GET", location, null);
        assertStatus(200, updatedOrder);
        assertTrue(updatedOrder.body().contains("云桃乌龙"));
        assertFalse(updatedOrder.body().contains("云谷燕麦"));

        var replaced = request("PUT", location, """
                {"items":[{"drink":"桂花云露","quantity":2}]}
                """);
        assertStatus(200, replaced);
        assertTrue(request("GET", ORDERS, null).body().contains(orderId));
        assertTrue(tool("list_orders", Map.of()).contains("桂花云露 × 2"));
        assertStatus(204, request("DELETE", location, null));
        assertStatus(404, request("GET", location, null));
        assertTrue(tool("lookup_order", Map.of("order_id", orderId)).contains("没有找到"));

        String createdByAgent = tool("create_order", Map.of("items",
                List.of(Map.of("drink", "云谷燕麦", "quantity", 4))));
        var idMatcher = ORDER_ID.matcher(createdByAgent);
        assertTrue(createdByAgent.contains("创建成功") && idMatcher.find(), createdByAgent);
        String nextOrderId = idMatcher.group();
        var agentOrder = request("GET", ORDERS + "/" + nextOrderId, null);
        assertStatus(200, agentOrder);
        assertTrue(agentOrder.body().contains("\"quantity\":4"));
        assertTrue(tool("delete_order", Map.of("order_id", nextOrderId)).contains("已删除"));
        assertStatus(404, request("GET", ORDERS + "/" + nextOrderId, null));
    }

    @Test
    void validatesBadRequestsAndPublishesTheOpenApiDocument() throws Exception {
        assertStatus(400, request("POST", ORDERS, "{\"items\":[]}"));
        assertStatus(400, request("POST", ORDERS, """
                {"items":[{"drink":"云桃乌龙","quantity":1.5}]}
                """));
        assertStatus(404, request("DELETE", ORDERS + "/BOBA-9999", null));
        assertStatus(409, request("DELETE", ORDERS + "/BOBA-1001", null));
        assertStatus(409, request("PUT", ORDERS + "/BOBA-1003", """
                {"items":[{"drink":"云桃乌龙","quantity":1}]}
                """));
        var spec = request("GET", "/openapi.yaml", null);
        assertStatus(200, spec);
        assertTrue(spec.body().startsWith("openapi: 3.0.3"));
        assertTrue(spec.body().contains("operationId: deleteOrder"));
    }

    private String tool(String name, Map<String, Object> input) {
        var toolUse = ToolUseBlock.builder().id(UUID.randomUUID().toString()).name(name)
                .input(input).content(JsonUtils.getJsonCodec().toJson(input)).build();
        var result = toolkit.callTool(ToolCallParam.builder().toolUseBlock(toolUse).build())
                .block(Duration.ofSeconds(5));
        return ((TextBlock) result.getOutput().get(0)).getText();
    }

    private HttpResponse<String> request(String method, String path, String body) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(5));
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        return client.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void assertStatus(int status, HttpResponse<String> response) {
        assertEquals(status, response.statusCode(), response.body());
    }
}
