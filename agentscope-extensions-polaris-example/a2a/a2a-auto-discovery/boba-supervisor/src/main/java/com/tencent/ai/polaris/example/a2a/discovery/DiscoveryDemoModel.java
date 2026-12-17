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

import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.util.JsonUtils;
import reactor.core.publisher.Flux;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** Renders and selects remote tools using only the schemas actually supplied by ReActAgent. */
final class DiscoveryDemoModel implements Model {

    static final String REMOTE_TOOL_PREFIX = "remote_agent_";
    static final String HELP = """
            /agents                    List the remote tools visible to the model this turn
            /call <tool-name> <message> Call one of those tools through ReAct
            /help                      Show these commands
            /quit                      Exit the shop
            """;

    private final Model chatModel;
    private final Consumer<List<ToolSchema>> trace;

    DiscoveryDemoModel(Model chatModel, Consumer<List<ToolSchema>> trace) {
        this.chatModel = chatModel;
        this.trace = trace;
    }

    @Override
    public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
        List<ToolSchema> remote = tools.stream().filter(tool -> tool.getName().startsWith(REMOTE_TOOL_PREFIX))
                .sorted(Comparator.comparing(ToolSchema::getName)).toList();
        trace.accept(remote);
        int userIndex = messages.size() - 1;
        while (userIndex >= 0 && messages.get(userIndex).getRole() != MsgRole.USER) {
            userIndex--;
        }
        String input = userIndex < 0 ? "" : messages.get(userIndex).getTextContent().strip();
        if ("/agents".equals(input)) {
            return Flux.just(text(listAgents(remote)));
        }
        if ("/call".equals(input) || input.startsWith("/call ")) {
            return Flux.just(call(input, remote, messages.subList(userIndex + 1, messages.size())));
        }
        return chatModel == null ? Flux.just(text(HELP + "Natural-language routing requires A2A_DEMO_MODEL=openai."))
                : chatModel.stream(messages, tools, options);
    }

    @Override
    public String getModelName() {
        return chatModel == null ? "a2a-discovery-commands" : chatModel.getModelName();
    }

    private static ChatResponse call(String input, List<ToolSchema> remote, List<Msg> turnReplies) {
        String[] parts = input.split("\\s+", 3);
        if (parts.length < 3 || parts[2].isBlank()) {
            return text("Usage: /call <tool-name> <message>. Run /agents to see current names.");
        }
        String toolName = parts[1];
        if (remote.stream().noneMatch(tool -> toolName.equals(tool.getName()))) {
            return text("Tool '" + toolName + "' is not visible this turn. Run /agents to see current names.");
        }
        for (Msg reply : turnReplies) {
            for (ToolResultBlock result : reply.getContentBlocks(ToolResultBlock.class)) {
                if (toolName.equals(result.getName())) {
                    return text(result.getOutput().stream()
                            .map(output -> output instanceof TextBlock block ? block.getText()
                                    : JsonUtils.getJsonCodec().toJson(output))
                            .collect(Collectors.joining("\n")));
                }
            }
        }
        Map<String, Object> arguments = Map.of("message", parts[2]);
        ToolUseBlock toolUse = ToolUseBlock.builder().id(UUID.randomUUID().toString()).name(toolName)
                .input(arguments).content(JsonUtils.getJsonCodec().toJson(arguments)).build();
        return response(toolUse, "tool_calls");
    }

    private static String listAgents(List<ToolSchema> remote) {
        if (remote.isEmpty()) {
            return "No remote Agent tools visible this turn. Check Polaris namespace, visibility and service type.";
        }
        return remote.stream().map(tool -> "- " + tool.getName() + "\n  "
                        + tool.getDescription().replace("\n", "\n  "))
                .collect(Collectors.joining("\n", "Remote Agent tools (" + remote.size() + "):\n", ""));
    }

    private static ChatResponse text(String reply) {
        return response(TextBlock.builder().text(reply).build(), "stop");
    }

    private static ChatResponse response(ContentBlock content, String finishReason) {
        return ChatResponse.builder().content(List.of(content)).finishReason(finishReason).build();
    }
}
