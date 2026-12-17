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

import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.util.JsonUtils;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiscoveryDemoModelTest {

    private static final String MENU = "remote_agent_boba-menu";
    private static final String QUOTE = "remote_agent_boba-quote";
    private final DiscoveryDemoModel model = new DiscoveryDemoModel(null, schemas -> { });

    @Test
    void listsOnlyTheRemoteToolSchemasForTheCurrentTurn() {
        String list = text(respond(List.of(schema(QUOTE), schema("static_tool"), schema(MENU)), user("/agents")));
        assertTrue(list.startsWith("Remote Agent tools (2):"));
        assertTrue(list.indexOf(MENU) < list.indexOf(QUOTE));
        assertFalse(list.contains("static_tool"));
        assertTrue(text(respond(List.of(), user("/agents"))).contains("No remote Agent tools visible"));
    }

    @Test
    void callsOnlyVisibleNamesAndSerializesTheFullMessageForTheStreamingAccumulator() {
        Msg request = user("/call " + QUOTE + " say \"hello\" \\ again");
        assertTrue(text(respond(List.of(schema(MENU)), request)).contains("not visible this turn"));
        ChatResponse response = respond(List.of(schema(QUOTE)), request);
        ToolUseBlock call = assertInstanceOf(ToolUseBlock.class, response.getContent().get(0));
        assertEquals("tool_calls", response.getFinishReason());
        assertEquals(QUOTE, call.getName());
        assertEquals(Map.of("message", "say \"hello\" \\ again"), call.getInput());
        assertEquals(call.getInput(), JsonUtils.getJsonCodec().fromJson(call.getContent(), Map.class));
    }

    @Test
    void returnsThisTurnResultWithoutReusingItForTheNextUserTurn() {
        List<ToolSchema> tools = List.of(schema(QUOTE));
        Msg request = user("/call " + QUOTE + " hello");
        ToolUseBlock first = assertInstanceOf(ToolUseBlock.class, respond(tools, request).getContent().get(0));
        Msg reply = Msg.builder().role(MsgRole.TOOL).content(
                ToolResultBlock.text("remote reply").withIdAndName(first.getId(), first.getName())).build();
        assertEquals("remote reply", text(respond(tools, request, reply)));
        ToolUseBlock next = assertInstanceOf(ToolUseBlock.class,
                respond(tools, request, reply, request).getContent().get(0));
        assertNotEquals(first.getId(), next.getId());
    }

    private ChatResponse respond(List<ToolSchema> schemas, Msg... history) {
        return model.stream(List.of(history), schemas, null).blockFirst();
    }

    private static String text(ChatResponse response) {
        return assertInstanceOf(TextBlock.class, response.getContent().get(0)).getText();
    }

    private static ToolSchema schema(String name) {
        return ToolSchema.builder().name(name).description("Test capability").build();
    }

    private static Msg user(String text) {
        return Msg.builder().role(MsgRole.USER).textContent(text).build();
    }
}
