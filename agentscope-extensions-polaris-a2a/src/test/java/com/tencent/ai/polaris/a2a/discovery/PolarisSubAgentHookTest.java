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

import com.tencent.polaris.api.core.ConsumerAPI;
import com.tencent.polaris.api.plugin.registry.LocalRegistry;
import com.tencent.polaris.api.plugin.registry.ResourceEventListener;
import com.tencent.polaris.api.pojo.AgentSkill;
import com.tencent.polaris.api.pojo.ExtendedMetadata;
import com.tencent.polaris.api.pojo.Instance;
import com.tencent.polaris.api.pojo.ServiceEventKey;
import com.tencent.polaris.api.pojo.ServiceInfo;
import com.tencent.polaris.api.pojo.ServiceInstances;
import com.tencent.polaris.api.pojo.ServiceKey;
import com.tencent.polaris.api.rpc.GetAllInstancesRequest;
import com.tencent.polaris.api.rpc.GetHealthyInstancesRequest;
import com.tencent.polaris.api.rpc.InstancesResponse;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.core.tool.subagent.SubAgentTool;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PolarisSubAgentHookTest {

    private static final String NAMESPACE = "main";
    private static final String LOOKUP_TOOL = "remote_agent_lookup";
    private static final ServiceEventKey EVENT = new ServiceEventKey(new ServiceKey(NAMESPACE, ""),
            ServiceEventKey.EventType.SERVICE);
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final LocalRegistry registry = mock(LocalRegistry.class);
    private final ConsumerAPI consumer = mock(ConsumerAPI.class);
    private final AtomicReference<List<ServiceInfo>> services = new AtomicReference<>(List.of());
    private final AtomicReference<CountDownLatch> failed = new AtomicReference<>();
    private final Map<String, List<Instance>> instances = new ConcurrentHashMap<>();
    private final Set<String> unavailable = ConcurrentHashMap.newKeySet();

    @Test
    void refreshOnlyTakesEffectAtTheNextUserCall() throws Exception {
        services.set(List.of(service(NAMESPACE, "lookup", "original capability")));
        try (var catalog = catalog()) {
            Toolkit original = new Toolkit();
            original.registerSchema(schema("external_static"));
            Model model = mock(Model.class);
            ReActAgent agent = agent(original, catalog.newHook(), model);
            AtomicInteger steps = new AtomicInteger();
            when(model.stream(anyList(), anyList(), any())).thenAnswer(invocation -> {
                List<ToolSchema> schemas = invocation.getArgument(1);
                int step = steps.incrementAndGet();
                if (step <= 2) {
                    assertTrue(schemas.stream().anyMatch(item -> LOOKUP_TOOL.equals(item.getName())));
                } else {
                    assertEquals(Set.of("external_static", "remote_agent_replacement"),
                            Set.copyOf(schemas.stream().map(ToolSchema::getName).toList()));
                }
                if (step == 1) {
                    services.set(List.of(service(NAMESPACE, "replacement", "new capability")));
                    notifyUpdate(EVENT);
                    awaitCandidate(catalog, "replacement", "new capability");
                    return Flux.just(ChatResponse.builder().content(List.of(ToolUseBlock.builder()
                            .id("call-1").name("static_step").input(Map.of()).build())).build());
                }
                return reply();
            });
            assertEquals(Set.of("external_static"), original.getToolNames());
            agent.getToolkit().registerTool(new StaticStep());
            agent.call(user()).block(TIMEOUT);
            assertEquals(2, steps.get());
            assertInstanceOf(SubAgentTool.class, agent.getToolkit().getTool(LOOKUP_TOOL));
            agent.getToolkit().removeTool("static_step");
            agent.call(user()).block(TIMEOUT);
            assertEquals(3, steps.get());
        }
    }

    @Test
    void preservesStaticToolsAndAppliesUpdatesToEachToolkit() throws Exception {
        services.set(List.of(service(NAMESPACE, "lookup", "first"), service("shared", "lookup", "exported")));
        try (var catalog = catalog()) {
            var hook = catalog.newHook();
            Toolkit provided = new Toolkit();
            provided.registerSchema(schema(LOOKUP_TOOL));
            ReActAgent withStatic = agent(provided, hook, respondingModel());
            ReActAgent dynamic = agent(new Toolkit(), hook, respondingModel());
            AgentTool staticTool = withStatic.getToolkit().getTool(LOOKUP_TOOL);
            assertTrue(hook.mountedAgents(dynamic).isEmpty());
            withStatic.call(user()).block(TIMEOUT);
            dynamic.call(user()).block(TIMEOUT);
            AgentTool first = dynamic.getToolkit().getTool(LOOKUP_TOOL);
            assertSame(staticTool, withStatic.getToolkit().getTool(LOOKUP_TOOL));
            assertEquals(2, dynamic.getToolkit().getToolNames().size());
            assertEquals(List.of(NAMESPACE, "shared"), hook.mountedAgents(dynamic).stream()
                    .map(PolarisSubAgentHook.MountedAgent::namespace).toList());
            assertEquals(List.of("shared"), hook.mountedAgents(withStatic).stream()
                    .map(PolarisSubAgentHook.MountedAgent::namespace).toList());
            assertEquals(LOOKUP_TOOL, hook.mountedAgents(dynamic).get(0).toolName());
            ArgumentCaptor<GetHealthyInstancesRequest> requests = ArgumentCaptor.forClass(GetHealthyInstancesRequest.class);
            verify(consumer, atLeastOnce()).getHealthyInstances(requests.capture());
            assertTrue(requests.getAllValues().stream().anyMatch(call -> "shared".equals(call.getNamespace())
                    && "lookup".equals(call.getService())));

            services.set(List.of(service(NAMESPACE, "lookup", "updated description")));
            notifyUpdate(new ServiceEventKey(new ServiceKey("unrelated", ""), ServiceEventKey.EventType.SERVICE));
            assertEquals(2, catalog.snapshot().size());
            notifyUpdate(EVENT);
            awaitCandidate(catalog, "lookup", "updated description");
            dynamic.call(user()).block(TIMEOUT);
            withStatic.call(user()).block(TIMEOUT);
            assertNotSame(first, dynamic.getToolkit().getTool(LOOKUP_TOOL));
            assertTrue(dynamic.getToolkit().getTool(LOOKUP_TOOL).getDescription().contains("updated description"));
            assertEquals(Set.of(LOOKUP_TOOL), withStatic.getToolkit().getToolNames());
            assertSame(staticTool, withStatic.getToolkit().getTool(LOOKUP_TOOL));

            catalog.setEnabled(false);
            dynamic.call(user()).block(TIMEOUT);
            withStatic.call(user()).block(TIMEOUT);
            assertTrue(dynamic.getToolkit().getToolNames().isEmpty());
            assertTrue(hook.mountedAgents(dynamic).isEmpty());
            assertSame(staticTool, withStatic.getToolkit().getTool(LOOKUP_TOOL));
        }
    }

    @Test
    void keepsLastGoodSnapshotOnFailureButRemovesToolsForASuccessfulEmptyList() throws Exception {
        services.set(List.of(service(NAMESPACE, "lookup", "first"), service(NAMESPACE, "later", "second")));
        try (var catalog = catalog()) {
            ReActAgent agent = agent(new Toolkit(), catalog.newHook(1), respondingModel());
            agent.call(user()).block(TIMEOUT);
            assertEquals(Set.of("remote_agent_later"), agent.getToolkit().getToolNames());
            CountDownLatch failedRead = new CountDownLatch(1);
            failed.set(failedRead);
            notifyUpdate(EVENT);
            assertTrue(failedRead.await(5, TimeUnit.SECONDS));
            agent.call(user()).block(TIMEOUT);
            assertEquals(Set.of("remote_agent_later"), agent.getToolkit().getToolNames());

            services.set(List.of());
            failed.set(null);
            notifyUpdate(EVENT);
            await(catalog, () -> catalog.snapshot().isEmpty());
            agent.call(user()).block(TIMEOUT);
            assertTrue(agent.getToolkit().getToolNames().isEmpty());
        }
    }

    @Test
    void instanceChangesGateMountingEvenWhenTheServiceListDoesNotChange() throws Exception {
        services.set(List.of(service(NAMESPACE, "empty-first", "empty"), service("shared", "lookup", "active")));
        instances.put("empty-first", List.of());
        try (var catalog = catalog()) {
            var hook = catalog.newHook(1);
            ReActAgent parent = agent(new Toolkit(), hook, respondingModel());
            parent.call(user()).block(TIMEOUT);
            assertEquals(List.of("lookup"), hook.mountedAgents(parent).stream()
                    .map(PolarisSubAgentHook.MountedAgent::name).toList());

            instances.put("empty-first", List.of(mock(Instance.class)));
            notifyUpdate(instanceEvent(NAMESPACE, "empty-first"));
            awaitCandidate(catalog, "empty-first", "empty");
            assertEquals(List.of("lookup"), hook.mountedAgents(parent).stream()
                    .map(PolarisSubAgentHook.MountedAgent::name).toList());
            parent.call(user()).block(TIMEOUT);
            assertEquals(Set.of("remote_agent_empty-first"), parent.getToolkit().getToolNames());

            instances.put("empty-first", List.of());
            notifyUpdate(instanceEvent(NAMESPACE, "empty-first"));
            await(catalog, () -> catalog.snapshot().size() == 1);
            parent.call(user()).block(TIMEOUT);
            assertEquals(List.of("shared"), hook.mountedAgents(parent).stream()
                    .map(PolarisSubAgentHook.MountedAgent::namespace).toList());
        }
    }

    @Test
    void keepsPreviouslyVerifiedCandidatesButSkipsUnknownServicesOnInstanceLookupFailure() throws Exception {
        services.set(List.of(service(NAMESPACE, "lookup", "first")));
        try (var catalog = catalog()) {
            unavailable.addAll(List.of("lookup", "unknown"));
            services.set(List.of(service(NAMESPACE, "lookup", "updated"), service(NAMESPACE, "unknown", "new")));
            notifyUpdate(EVENT);
            awaitCandidate(catalog, "lookup", "updated");
            assertEquals(List.of("lookup"), catalog.snapshot().stream().map(PolarisAgentCatalog.Candidate::name).toList());

            unavailable.remove("lookup");
            instances.put("lookup", List.of());
            notifyUpdate(instanceEvent(NAMESPACE, "lookup"));
            await(catalog, () -> catalog.snapshot().isEmpty());
        }
    }

    @Test
    void rendersServiceCapabilitiesAndFallsBackToLegacySkills() throws Exception {
        ServiceInfo lookup = service(NAMESPACE, "lookup", "legacy capability");
        lookup.setMetadata(Map.of("ai-agent-capabilities", """
                {"description":"Manage drink orders","url":"not-for-the-model","skills":[
                  {"id":"order","name":"Lookup","description":"Look up an order",
                   "tags":["orders"],"examples":["Check order 123"]}]}
                """));
        services.set(List.of(lookup));
        try (var catalog = catalog()) {
            ReActAgent parent = agent(new Toolkit(), catalog.newHook(), respondingModel());
            parent.call(user()).block(TIMEOUT);
            String description = parent.getToolkit().getTool(LOOKUP_TOOL).getDescription();
            assertTrue(description.contains("Manage drink orders"));
            assertTrue(description.contains("Lookup: Look up an order"));
            assertTrue(description.contains("Tags: orders"));
            assertTrue(description.contains("Examples: Check order 123"));
            assertFalse(description.contains("not-for-the-model"));
            assertFalse(description.contains("legacy capability"));

            ServiceInfo malformed = service(NAMESPACE, "lookup", "legacy fallback");
            malformed.setMetadata(Map.of("ai-agent-capabilities", "{not-json"));
            services.set(List.of(malformed));
            notifyUpdate(EVENT);
            awaitCandidate(catalog, "lookup", "legacy fallback");
            parent.call(user()).block(TIMEOUT);
            assertTrue(parent.getToolkit().getTool(LOOKUP_TOOL).getDescription().contains("legacy fallback"));
        }
    }

    private PolarisAgentCatalog catalog() {
        InstancesResponse noInstances = mock(InstancesResponse.class);
        when(consumer.getHealthyInstances(any())).thenReturn(noInstances);
        Instance instance = mock(Instance.class);
        when(consumer.getAllInstances(any())).thenAnswer(invocation -> {
            GetAllInstancesRequest request = invocation.getArgument(0);
            ServiceInstances result = mock(ServiceInstances.class);
            when(result.isInitialized()).thenReturn(!unavailable.contains(request.getService()));
            when(result.getInstances()).thenReturn(instances.getOrDefault(request.getService(), List.of(instance)));
            when(result.getMetadata()).thenReturn(Map.of());
            return new InstancesResponse(result, "", null);
        });
        return new PolarisAgentCatalog(NAMESPACE, () -> {
            CountDownLatch failure = failed.get();
            if (failure != null) {
                failure.countDown();
                throw new IllegalStateException("discovery unavailable");
            }
            return services.get();
        }, consumer, registry, EVENT, Duration.ofMinutes(1), namespace -> new PolarisAgentCardResolver(consumer, namespace));
    }

    private static ServiceEventKey instanceEvent(String namespace, String name) {
        return new ServiceEventKey(new ServiceKey(namespace, name), ServiceEventKey.EventType.INSTANCE);
    }

    private void notifyUpdate(ServiceEventKey key) {
        ArgumentCaptor<ResourceEventListener> listener = ArgumentCaptor.forClass(ResourceEventListener.class);
        verify(registry).registerResourceListener(listener.capture());
        listener.getValue().onResourceUpdated(key, null, null);
    }

    private static ReActAgent agent(Toolkit toolkit, PolarisSubAgentHook hook, Model model) {
        when(model.getModelName()).thenReturn("test-model");
        return ReActAgent.builder().name("primary").toolkit(toolkit).model(model).hook(hook).build();
    }

    private static Model respondingModel() {
        Model model = mock(Model.class);
        when(model.stream(anyList(), anyList(), any())).thenAnswer(unused -> reply());
        return model;
    }

    private static Flux<ChatResponse> reply() {
        return Flux.just(ChatResponse.builder().content(List.of(TextBlock.builder().text("ok").build())).build());
    }

    private static Msg user() {
        return Msg.builder().role(MsgRole.USER).textContent("hello").build();
    }

    private static ToolSchema schema(String name) {
        return ToolSchema.builder().name(name).description("static").parameters(Map.of()).build();
    }

    private static ServiceInfo service(String namespace, String name, String description) {
        AgentSkill skill = AgentSkill.builder().name("test skill").description(description).build();
        return ServiceInfo.builder().namespace(namespace).service(name)
                .extendedMetadata(List.of(ExtendedMetadata.builder().agentSkill(skill).build())).build();
    }

    private static void awaitCandidate(PolarisAgentCatalog catalog, String name, String description)
            throws InterruptedException {
        await(catalog, () -> catalog.snapshot().stream()
                .anyMatch(candidate -> name.equals(candidate.name()) && candidate.description().contains(description)));
    }

    private static void await(PolarisAgentCatalog catalog, BooleanSupplier condition)
            throws InterruptedException {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertTrue(condition.getAsBoolean(), () -> "Unexpected snapshot: " + catalog.snapshot());
    }

    public static class StaticStep {
        @Tool(name = "static_step", description = "continue reasoning")
        public String step() {
            return "continue";
        }
    }
}
