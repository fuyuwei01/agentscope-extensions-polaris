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

package com.tencent.ai.polaris.example.a2a.offline;

import com.tencent.ai.polaris.a2a.discovery.PolarisSubAgentHook;
import com.tencent.ai.polaris.a2a.discovery.PolarisSubAgentHook.MountedAgent;
import com.tencent.ai.polaris.example.a2a.model.EchoLastUserInputModel;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.hook.Hook;
import io.agentscope.core.hook.HookEvent;
import io.agentscope.core.hook.PostReasoningEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.util.JsonUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@RestController
@Profile("supervisor")
public class OfflineSupervisorController {

    private static final Duration TURN_TIMEOUT = Duration.ofSeconds(30);
    private static final String DEFAULT_MESSAGE = "hello";

    private final PolarisSubAgentHook discovery;
    private final ReActAgent supervisor;

    public OfflineSupervisorController(PolarisSubAgentHook discovery,
                                       @Value("${agentscope.agent.name}") String name) {
        this.discovery = discovery;
        this.supervisor = ReActAgent.builder().name(name).model(new EchoLastUserInputModel())
                .maxIters(2).hook(discovery).hook(new DispatchHook()).build();
    }

    @GetMapping({"/Agent", "/Agent-list"})
    public List<MountedAgent> list() {
        return turn(() -> {
            run("list agents", null);
            return discovery.mountedAgents(supervisor);
        });
    }

    @GetMapping("/Agent/{name}")
    public AgentReply call(@PathVariable("name") String name) {
        return call(name, null);
    }

    @PostMapping("/Agent/{name}")
    public AgentReply call(@PathVariable("name") String name, @RequestBody(required = false) AgentRequest request) {
        return call(new AgentCommand(name, request == null ? null : request.namespace(),
                request == null ? null : request.message()));
    }

    @PostMapping("/Agent")
    public AgentReply call(@RequestBody AgentCommand command) {
        if (command.name() == null || command.name().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Agent name is required");
        }
        String message = command.message() == null || command.message().isBlank()
                ? DEFAULT_MESSAGE : command.message();
        return turn(() -> {
            var dispatch = new Dispatch(command.name(), command.namespace(), message);
            try {
                run(message, dispatch);
            } catch (RuntimeException error) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "A2A call failed", error);
            }
            if (dispatch.failure != null) {
                throw dispatch.failure;
            }
            if (dispatch.reply == null) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Agent did not return a result");
            }
            return new AgentReply(dispatch.target.namespace(), dispatch.target.name(), dispatch.reply);
        });
    }

    private <T> T turn(Supplier<T> action) {
        synchronized (supervisor) {
            try {
                return action.get();
            } finally {
                supervisor.getMemory().clear();
            }
        }
    }

    private void run(String text, Dispatch dispatch) {
        Mono<Msg> reply = supervisor.call(Msg.builder().role(MsgRole.USER).textContent(text).build());
        if (dispatch != null) {
            reply = reply.contextWrite(context -> context.put(Dispatch.class, dispatch));
        }
        reply.block(TURN_TIMEOUT);
    }

    private MountedAgent select(Dispatch dispatch) {
        List<MountedAgent> matches = discovery.mountedAgents(supervisor).stream()
                .filter(agent -> agent.name().equals(dispatch.name))
                .filter(agent -> dispatch.namespace == null || dispatch.namespace.equals(agent.namespace()))
                .toList();
        if (matches.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Agent is not mounted; check /Agent-list");
        }
        if (matches.size() > 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Agent name is ambiguous; send namespace in POST");
        }
        return matches.get(0);
    }

    private final class DispatchHook implements Hook {
        @Override
        public <T extends HookEvent> Mono<T> onEvent(T event) {
            if (!(event instanceof PostReasoningEvent reasoning)) {
                return Mono.just(event);
            }
            return Mono.deferContextual(context -> {
                if (!context.hasKey(Dispatch.class)) {
                    return Mono.just(event);
                }
                Dispatch dispatch = context.get(Dispatch.class);
                try {
                    handle(reasoning, dispatch);
                } catch (ResponseStatusException status) {
                    dispatch.failure = status;
                    reasoning.setReasoningMessage(assistant(TextBlock.builder().text(status.getReason()).build()));
                }
                return Mono.just(event);
            });
        }

        private void handle(PostReasoningEvent reasoning, Dispatch dispatch) {
            if (dispatch.toolCallId == null) {
                dispatch.target = select(dispatch);
                dispatch.toolCallId = UUID.randomUUID().toString();
                Map<String, Object> arguments = Map.of("message", dispatch.message);
                reasoning.setReasoningMessage(assistant(ToolUseBlock.builder().id(dispatch.toolCallId)
                        .name(dispatch.target.toolName()).input(arguments)
                        .content(JsonUtils.getJsonCodec().toJson(arguments)).build()));
                return;
            }
            ToolResultBlock result = reasoning.getMemory().getMessages().stream()
                    .flatMap(message -> message.getContentBlocks(ToolResultBlock.class).stream())
                    .filter(block -> dispatch.toolCallId.equals(block.getId()))
                    .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                            "Agent tool returned no result"));
            String reply = result.getOutput().stream().map(block -> block instanceof TextBlock text
                            ? text.getText() : JsonUtils.getJsonCodec().toJson(block))
                    .collect(Collectors.joining("\n"));
            if (reply.startsWith("Error: ") || result.getOutput().isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Remote Agent call failed");
            }
            int separator = reply.indexOf("\n\n");
            dispatch.reply = reply.startsWith("session_id: ") && separator >= 0
                    ? reply.substring(separator + 2) : reply;
            reasoning.setReasoningMessage(assistant(TextBlock.builder().text(dispatch.reply).build()));
        }
    }

    private Msg assistant(ContentBlock content) {
        return Msg.builder().name(supervisor.getName()).role(MsgRole.ASSISTANT).content(content).build();
    }

    public record AgentRequest(String namespace, String message) {
    }

    public record AgentCommand(String name, String namespace, String message) {
    }

    public record AgentReply(String namespace, String name, String reply) {
    }

    private static final class Dispatch {
        private final String name;
        private final String namespace;
        private final String message;
        private MountedAgent target;
        private String toolCallId;
        private String reply;
        private ResponseStatusException failure;

        private Dispatch(String name, String namespace, String message) {
            this.name = name;
            this.namespace = namespace;
            this.message = message;
        }
    }
}
