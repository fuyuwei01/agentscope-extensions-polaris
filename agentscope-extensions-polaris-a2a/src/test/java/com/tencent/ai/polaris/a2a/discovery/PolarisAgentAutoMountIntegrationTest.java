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

package com.tencent.ai.polaris.a2a.discovery;

import com.sun.net.httpserver.HttpServer;
import com.tencent.ai.polaris.a2a.constant.PolarisA2aConstants;
import com.tencent.ai.polaris.a2a.util.AgentCardCodec;
import com.tencent.ai.polaris.core.PolarisContextManager;
import com.tencent.polaris.api.pojo.ServiceKey;
import com.tencent.polaris.api.rpc.InstanceRegisterRequest;
import com.tencent.polaris.specification.api.v1.service.manage.ServiceProto;
import com.tencent.polaris.test.mock.discovery.NamingServer;
import com.tencent.polaris.test.mock.discovery.NamingService;
import io.a2a.spec.AgentCapabilities;
import io.a2a.spec.AgentCard;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.ToolCallParam;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import shade.polaris.com.google.protobuf.StringValue;

import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PolarisAgentAutoMountIntegrationTest {

    @Test
    void mountsThroughThePolarisSdkAndCallsTheEndpointAdvertisedInTheCard() throws Exception {
        Method addService = serviceMethod("addService", ServiceProto.Service.class);
        Method removeService = serviceMethod("removeService", ServiceKey.class);
        assumeTrue(addService != null && removeService != null, "Build with the typed-discovery Polaris SDK for this test");
        NamingServer naming = NamingServer.startNamingServer(-1);
        HttpServer remote = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> request = new AtomicReference<>();
        remote.createContext("/a2a", exchange -> {
            request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = """
                    {"jsonrpc":"2.0","id":1,"result":{"kind":"message","role":"agent",
                    "messageId":"reply-1","parts":[{"kind":"text","text":"remote reply"}]}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        remote.start();
        String serviceName = "auto-mount-worker";
        try (var context = PolarisContextManager.fromAddress("127.0.0.1:" + naming.getPort())) {
            var registration = new InstanceRegisterRequest();
            registration.setNamespace(context.getNamespace());
            registration.setService(serviceName);
            registration.setHost("127.0.0.1");
            registration.setPort(1);
            AgentCard card = new AgentCard.Builder().name(serviceName).description("remote worker")
                    .version("1.0.0").url("http://127.0.0.1:" + remote.getAddress().getPort() + "/a2a")
                    .capabilities(new AgentCapabilities(false, false, false, List.of()))
                    .defaultInputModes(List.of("text")).defaultOutputModes(List.of("text")).skills(List.of()).build();
            registration.setMetadata(Map.of(PolarisA2aConstants.META_AGENT_CARD, AgentCardCodec.toJson(card)));
            context.providerAPI().registerInstance(registration);
            ServiceProto.Service service = ServiceProto.Service.newBuilder().setName(StringValue.of(serviceName))
                    .setNamespace(StringValue.of(context.getNamespace()))
                    .setServiceType(ServiceProto.ServiceType.SERVICE_TYPE_AI_AGENT)
                    .putMetadata(PolarisA2aConstants.META_AGENT_CAPABILITIES, "{\"description\":\"Manage orders\"}")
                    .build();
            addService.invoke(naming.getNamingService(), service);
            try (var catalog = PolarisAgentCatalog.open(context)) {
                String toolName = "remote_agent_" + serviceName;
                AtomicBoolean delegate = new AtomicBoolean(true);
                AtomicReference<String> resultSeenByModel = new AtomicReference<>();
                Model model = mock(Model.class);
                when(model.getModelName()).thenReturn("test-model");
                when(model.stream(anyList(), anyList(), any())).thenAnswer(invocation -> {
                    if (delegate.getAndSet(false)) {
                        List<ToolSchema> schemas = invocation.getArgument(1);
                        assertTrue(schemas.stream().anyMatch(schema -> toolName.equals(schema.getName())
                                && schema.getDescription().contains("Manage orders")));
                        return Flux.just(ChatResponse.builder().content(List.of(ToolUseBlock.builder()
                                .id("delegate").name(toolName).content("{\"message\":\"ping\"}").build())).build());
                    }
                    List<Msg> messages = invocation.getArgument(0);
                    messages.stream().flatMap(message -> message.getContentBlocks(ToolResultBlock.class).stream())
                            .filter(result -> toolName.equals(result.getName()))
                            .findFirst().ifPresent(result -> resultSeenByModel.set(
                                    assertInstanceOf(TextBlock.class, result.getOutput().get(0)).getText()));
                    return Flux.just(ChatResponse.builder().content(List.of(TextBlock.builder().text("ok").build())).build());
                });
                ReActAgent parent = ReActAgent.builder().name("parent").model(model).hook(catalog.newHook(20, 2)).build();
                Duration timeout = Duration.ofSeconds(10);
                parent.call(user(1)).block(timeout);
                var tool = parent.getToolkit().getTool(toolName);
                assertNotNull(tool);
                assertNotNull(resultSeenByModel.get());
                assertTrue(resultSeenByModel.get().contains("remote reply"), resultSeenByModel::get);
                assertTrue(request.get().contains("\"polaris-a2a-hop\":2"));

                parent.call(user(2)).block(timeout);
                request.set(null);
                ToolCallParam call = ToolCallParam.builder().agent(parent).input(Map.of("message", "ping")).build();
                ToolResultBlock exhausted = tool.callAsync(call).block(timeout);
                assertTrue(assertInstanceOf(TextBlock.class, exhausted.getOutput().get(0)).getText().contains("hop limit"));
                assertNull(request.get());
                assertThrows(RuntimeException.class, () -> parent.call(user(3)).block(timeout));

                addService.invoke(naming.getNamingService(), service.toBuilder()
                        .putMetadata(PolarisA2aConstants.META_AGENT_CAPABILITIES, "{\"description\":\"Manage quotes\"}")
                        .build());
                long metadataDeadline = System.nanoTime() + timeout.toNanos();
                while (catalog.snapshot().stream().noneMatch(candidate -> candidate.description().contains("Manage quotes"))
                        && System.nanoTime() < metadataDeadline) {
                    Thread.sleep(20);
                }
                parent.call(user(0)).block(timeout);
                assertTrue(parent.getToolkit().getTool(toolName).getDescription().contains("Manage quotes"));

                removeService.invoke(naming.getNamingService(), new ServiceKey(context.getNamespace(), serviceName));
                long deadline = System.nanoTime() + timeout.toNanos();
                while (!catalog.snapshot().isEmpty() && System.nanoTime() < deadline) {
                    Thread.sleep(20);
                }
                assertTrue(catalog.snapshot().isEmpty(), "SDK refresh published an empty list after removal");
                assertNotNull(parent.getToolkit().getTool(toolName));
                parent.call(user(0)).block(timeout);
                assertNull(parent.getToolkit().getTool(toolName));
            }
        } finally {
            remote.stop(0);
            naming.terminate();
        }
    }

    private static Method serviceMethod(String name, Class<?> parameter) {
        try {
            return NamingService.class.getMethod(name, parameter);
        } catch (NoSuchMethodException releasedSdk) {
            return null;
        }
    }

    private static Msg user(int hop) {
        return Msg.builder().role(MsgRole.USER).textContent("hello")
                .metadata(Map.of(PolarisSubAgentHook.HOP_METADATA, hop)).build();
    }
}
