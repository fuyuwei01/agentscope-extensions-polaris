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

package com.tencent.ai.polaris.example.a2a.discovery;

import com.sun.net.httpserver.HttpServer;
import com.tencent.ai.polaris.a2a.constant.PolarisA2aConstants;
import com.tencent.ai.polaris.a2a.discovery.PolarisAgentCatalog;
import com.tencent.ai.polaris.a2a.util.AgentCardCodec;
import com.tencent.ai.polaris.core.PolarisContextManager;
import com.tencent.ai.polaris.core.PolarisServerProperties;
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
import org.junit.jupiter.api.Test;
import shade.polaris.com.google.protobuf.StringValue;

import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class AutoDiscoveryDemoIntegrationTest {

    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(10);
    private static final String MENU = "boba-menu";
    private static final String ORDERS = "boba-orders";
    private static final String QUOTE = "boba-quote";

    @Test
    void discoversAndCallsAllThreeServicesWhileTheSameConversationObservesChanges() throws Exception {
        Method addService = serviceMethod("addService", ServiceProto.Service.class);
        Method removeService = serviceMethod("removeService", ServiceKey.class);
        assumeTrue(addService != null && removeService != null, "Build with the typed-discovery Polaris SDK");

        NamingServer naming = NamingServer.startNamingServer(-1);
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger menuCalls = new AtomicInteger();
        AtomicInteger orderCalls = new AtomicInteger();
        AtomicInteger quoteCalls = new AtomicInteger();
        addEndpoint(http, MENU, "推荐云边茉莉，18 元每杯。", menuCalls);
        addEndpoint(http, ORDERS, "BOBA-1001 待取餐，取餐号 A12。", orderCalls);
        addEndpoint(http, QUOTE, "两杯云边茉莉都加珍珠，共 40 元。", quoteCalls);
        http.start();
        var settings = new PolarisServerProperties("127.0.0.1:" + naming.getPort());
        settings.setNamespace("discovery-demo-" + UUID.randomUUID());
        try (var context = new PolarisContextManager(settings)) {
            register(context, naming, addService, http, MENU, "菜单与推荐");
            register(context, naming, addService, http, ORDERS, "订单与取餐");
            try (var catalog = PolarisAgentCatalog.open(context)) {
                var parent = ReActAgent.builder().name("demo-parent")
                        .model(new DiscoveryDemoModel(null, schemas -> { })).hook(catalog.newHook()).build();
                String initial = call(parent, "/agents");
                assertTrue(initial.contains("Remote Agent tools (2)") && initial.contains("菜单与推荐")
                        && initial.contains("订单与取餐") && !initial.contains("remote_agent_boba-quote"), initial);
                assertTrue(call(parent, "/call remote_agent_boba-menu 推荐一款清淡的饮品").contains("云边茉莉"));
                assertTrue(call(parent, "/call remote_agent_boba-orders BOBA-1001 能取餐了吗").contains("A12"));
                assertTrue(call(parent, "/call remote_agent_boba-quote 两杯云边茉莉多少钱").contains("not visible this turn"));

                register(context, naming, addService, http, QUOTE, "多杯报价");
                awaitList(parent, list -> list.contains("Remote Agent tools (3)")
                        && list.contains("remote_agent_boba-quote") && list.contains("多杯报价"));
                assertTrue(call(parent, "/call remote_agent_boba-quote 两杯云边茉莉都加珍珠多少钱").contains("40 元"));

                removeService.invoke(naming.getNamingService(), new ServiceKey(settings.getNamespace(), QUOTE));
                awaitList(parent, list -> list.contains("Remote Agent tools (2)")
                        && !list.contains("remote_agent_boba-quote"));
                assertTrue(call(parent, "/call remote_agent_boba-quote 重新报价").contains("not visible this turn"));
                assertEquals(1, menuCalls.get());
                assertEquals(1, orderCalls.get());
                assertEquals(1, quoteCalls.get());
            }
        } finally {
            http.stop(0);
            naming.terminate();
        }
    }

    private static void addEndpoint(HttpServer http, String name, String reply, AtomicInteger calls) {
        http.createContext("/" + name, exchange -> {
            exchange.getRequestBody().readAllBytes();
            calls.incrementAndGet();
            byte[] body = """
                    {"jsonrpc":"2.0","id":1,"result":{"kind":"message","role":"agent",
                    "messageId":"reply","parts":[{"kind":"text","text":"%s"}]}}
                    """.formatted(reply).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
    }

    private static void register(PolarisContextManager context, NamingServer naming, Method addService,
                                 HttpServer http, String name, String capability) throws ReflectiveOperationException {
        String namespace = context.getNamespace();
        AgentCard card = new AgentCard.Builder().name(name).description(capability)
                .version("1.0.0").url("http://127.0.0.1:" + http.getAddress().getPort() + "/" + name)
                .capabilities(new AgentCapabilities(false, false, false, List.of()))
                .defaultInputModes(List.of("text")).defaultOutputModes(List.of("text")).skills(List.of()).build();
        var registration = new InstanceRegisterRequest();
        registration.setNamespace(namespace);
        registration.setService(name);
        registration.setHost("127.0.0.1");
        registration.setPort(1);
        registration.setMetadata(Map.of(PolarisA2aConstants.META_AGENT_CARD, AgentCardCodec.toJson(card)));
        context.providerAPI().registerInstance(registration);
        addService.invoke(naming.getNamingService(), ServiceProto.Service.newBuilder()
                .setNamespace(StringValue.of(namespace)).setName(StringValue.of(name))
                .setServiceType(ServiceProto.ServiceType.SERVICE_TYPE_AI_AGENT)
                .addExtendedMetadata(ServiceProto.ExtendedMetadata.newBuilder()
                        .setType(ServiceProto.ExtendedMetadata.ExtendedMetadataType.EXTENDED_METADATA_SKILL)
                        .setAgentSkill(ServiceProto.AgentSkill.newBuilder()
                                .setId(name).setName(capability).setDescription(capability)))
                .build());
    }

    private static void awaitList(ReActAgent parent, Predicate<String> ready) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        String list = call(parent, "/agents");
        while (!ready.test(list) && System.nanoTime() < deadline) {
            Thread.sleep(250);
            list = call(parent, "/agents");
        }
        assertTrue(ready.test(list), list);
    }

    private static String call(ReActAgent parent, String text) {
        return parent.call(Msg.builder().role(MsgRole.USER).textContent(text).build())
                .block(CALL_TIMEOUT).getTextContent();
    }

    private static Method serviceMethod(String name, Class<?> parameter) {
        try {
            return NamingService.class.getMethod(name, parameter);
        } catch (NoSuchMethodException releasedSdk) {
            return null;
        }
    }
}
