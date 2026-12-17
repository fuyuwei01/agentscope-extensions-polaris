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

import com.tencent.ai.polaris.a2a.discovery.PolarisAgentCatalog.Candidate;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.a2a.agent.A2aAgent;
import io.agentscope.core.hook.Hook;
import io.agentscope.core.hook.HookEvent;
import io.agentscope.core.hook.PreCallEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.core.tool.subagent.SubAgentConfig;
import io.agentscope.core.tool.subagent.SubAgentTool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Function;

/** Mounts native A2A sub-agent tools at each ReActAgent user-call boundary. */
public final class PolarisSubAgentHook implements Hook {

    private static final Logger log = LoggerFactory.getLogger(PolarisSubAgentHook.class);
    private static final String TOOL_PREFIX = "remote_agent_";
    private static final int MAX_TOOL_NAME_LENGTH = 64;
    static final String HOP_METADATA = "polaris-a2a-hop";
    private static final Object OUTBOUND_HOP = new Object();

    private final PolarisAgentCatalog catalog;
    private final int maxExposedAgents;
    private final int maxHops;
    private final Function<String, PolarisAgentCardResolver> resolverFactory;
    private final Map<Toolkit, Mounts> byToolkit = new WeakHashMap<>();

    PolarisSubAgentHook(PolarisAgentCatalog catalog, int maxExposedAgents, int maxHops,
                        Function<String, PolarisAgentCardResolver> resolverFactory) {
        if (maxExposedAgents <= 0) {
            throw new IllegalArgumentException("maxExposedAgents must be positive");
        }
        if (maxHops < 1 || maxHops > 5) {
            throw new IllegalArgumentException("maxHops must be between 1 and 5");
        }
        this.catalog = catalog;
        this.maxExposedAgents = maxExposedAgents;
        this.maxHops = maxHops;
        this.resolverFactory = resolverFactory;
    }

    @Override
    public <T extends HookEvent> Mono<T> onEvent(T event) {
        if (event instanceof PreCallEvent call && event.getAgent() instanceof ReActAgent agent) {
            return Mono.fromCallable(() -> {
                int hop = incomingHop(call.getInputMessages());
                if (hop > maxHops) {
                    throw new IllegalArgumentException("Polaris A2A hop limit exceeded");
                }
                apply(agent, catalog.snapshot(), hop);
                return event;
            }).subscribeOn(Schedulers.boundedElastic());
        }
        return Mono.just(event);
    }

    /** Returns the remote tools actually mounted for this agent by the most recent user call. */
    public List<MountedAgent> mountedAgents(ReActAgent agent) {
        Toolkit toolkit = agent.getToolkit();
        Mounts mounts;
        synchronized (byToolkit) {
            mounts = byToolkit.get(toolkit);
        }
        if (mounts == null) {
            return List.of();
        }
        synchronized (mounts) {
            return mounts.tools.entrySet().stream()
                    .filter(entry -> toolkit.getTool(entry.getKey()) == entry.getValue().tool())
                    .map(entry -> {
                        Candidate candidate = entry.getValue().candidate();
                        return new MountedAgent(candidate.namespace(), candidate.name(), entry.getKey());
                    })
                    .sorted(Comparator.comparing(MountedAgent::namespace).thenComparing(MountedAgent::name))
                    .toList();
        }
    }

    public record MountedAgent(String namespace, String name, String toolName) {
    }

    private void apply(ReActAgent agent, List<Candidate> snapshot, int hop) {
        Toolkit toolkit = agent.getToolkit();
        Mounts mounts;
        synchronized (byToolkit) {
            mounts = byToolkit.computeIfAbsent(toolkit, unused -> new Mounts());
        }
        synchronized (mounts) {
            mounts.hop = hop;
            reconcile(agent, toolkit, snapshot, mounts);
        }
    }

    private void reconcile(ReActAgent agent, Toolkit toolkit, List<Candidate> snapshot, Mounts mounts) {
        if (mounts.lastSnapshot != snapshot && snapshot.size() > maxExposedAgents) {
            log.warn("Polaris returned {} Agent candidates for '{}'; exposing at most {} dynamic tools",
                    snapshot.size(), agent.getName(), maxExposedAgents);
        }
        mounts.lastSnapshot = snapshot;
        Map<String, Candidate> wanted = new LinkedHashMap<>();
        for (Candidate candidate : snapshot) {
            if (wanted.size() == maxExposedAgents) {
                break;
            }
            if (catalog.namespace().equals(candidate.namespace()) && agent.getName().equals(candidate.name())) {
                continue;
            }
            String name = toolName(candidate);
            Mounted mounted = mounts.tools.get(name);
            AgentTool current = toolkit.getTool(name);
            if (current == null || (mounted != null && current == mounted.tool())) {
                wanted.putIfAbsent(name, candidate);
            }
        }

        mounts.tools.entrySet().removeIf(entry -> {
            if (wanted.containsKey(entry.getKey())) {
                return false;
            }
            if (!toolkit.removeToolIfSame(entry.getKey(), entry.getValue().tool())
                    && toolkit.getTool(entry.getKey()) == entry.getValue().tool()) {
                throw new IllegalStateException("Polaris auto-mount requires a Toolkit that allows tool deletion");
            }
            return true;
        });
        wanted.forEach((name, candidate) -> mount(toolkit, mounts, name, candidate));
    }

    private void mount(Toolkit toolkit, Mounts mounts, String name, Candidate candidate) {
        Mounted previous = mounts.tools.get(name);
        AgentTool current = toolkit.getTool(name);
        if (previous != null && previous.tool() == current && previous.candidate().equals(candidate)) {
            return;
        }
        if (current != null && (previous == null || previous.tool() != current)) {
            return;
        }
        try {
            PolarisAgentCardResolver resolver = previous == null
                    || !previous.candidate().namespace().equals(candidate.namespace())
                    ? resolverFactory.apply(candidate.namespace()) : previous.resolver();
            SubAgentTool tool = new SubAgentTool(
                    () -> A2aAgent.builder().name(candidate.name()).agentCardResolver(resolver)
                            .hook(new OutboundHopHook()).build(),
                    SubAgentConfig.builder().toolName(name).description(candidate.description()).build()) {
                @Override
                public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
                    return Mono.defer(() -> {
                        int hop = mounts.hop;
                        if (hop >= maxHops) {
                            return Mono.just(ToolResultBlock.error("Polaris A2A hop limit reached"));
                        }
                        return super.callAsync(param).contextWrite(context -> context.put(OUTBOUND_HOP, hop + 1));
                    });
                }
            };
            if (toolkit.getTool(name) != current) {
                return;
            }
            toolkit.registerAgentTool(tool);
            mounts.tools.put(name, new Mounted(candidate, tool, resolver));
        } catch (RuntimeException error) {
            log.warn("Unable to mount Polaris Agent '{}/{}': {}",
                    candidate.namespace(), candidate.name(), error.getMessage());
        }
    }

    private static int incomingHop(List<Msg> messages) {
        int hop = 0;
        if (messages != null) {
            for (Msg message : messages) {
                Map<String, Object> metadata = message.getMetadata();
                if (metadata == null || !metadata.containsKey(HOP_METADATA)) {
                    continue;
                }
                Object value = metadata.get(HOP_METADATA);
                if (value == null || !value.toString().matches("[0-5]")) {
                    throw new IllegalArgumentException("Invalid Polaris A2A hop metadata");
                }
                hop = Math.max(hop, Integer.parseInt(value.toString()));
            }
        }
        return hop;
    }

    private static final class OutboundHopHook implements Hook {
        @Override
        public <T extends HookEvent> Mono<T> onEvent(T event) {
            if (!(event instanceof PreCallEvent call)) {
                return Mono.just(event);
            }
            return Mono.deferContextual(context -> {
                if (context.hasKey(OUTBOUND_HOP)) {
                    int hop = context.get(OUTBOUND_HOP);
                    call.setInputMessages(call.getInputMessages().stream().map(message -> withHop(message, hop)).toList());
                }
                return Mono.just(event);
            });
        }

        private static Msg withHop(Msg message, int hop) {
            Map<String, Object> metadata = new HashMap<>();
            if (message.getMetadata() != null) {
                metadata.putAll(message.getMetadata());
            }
            metadata.put(HOP_METADATA, hop);
            return Msg.builder().id(message.getId()).name(message.getName()).role(message.getRole())
                    .content(message.getContent()).timestamp(message.getTimestamp()).metadata(metadata).build();
        }
    }

    private String toolName(Candidate candidate) {
        String normalized = candidate.name().replaceAll("[^A-Za-z0-9_-]+", "_");
        String base = TOOL_PREFIX + normalized;
        if (catalog.namespace().equals(candidate.namespace()) && normalized.equals(candidate.name())
                && base.length() <= MAX_TOOL_NAME_LENGTH) {
            return base;
        }
        try {
            byte[] identity = (candidate.namespace() + '\0' + candidate.name()).getBytes(StandardCharsets.UTF_8);
            String suffix = "_" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(identity), 0, 8);
            return base.substring(0, Math.min(base.length(), MAX_TOOL_NAME_LENGTH - suffix.length())) + suffix;
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static final class Mounts {
        private volatile int hop;
        private final Map<String, Mounted> tools = new HashMap<>();
        private List<Candidate> lastSnapshot;
    }

    private record Mounted(Candidate candidate, AgentTool tool, PolarisAgentCardResolver resolver) {
    }
}
