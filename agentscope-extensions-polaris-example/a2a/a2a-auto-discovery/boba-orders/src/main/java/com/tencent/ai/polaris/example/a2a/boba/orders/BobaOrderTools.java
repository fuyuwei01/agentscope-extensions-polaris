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

import com.tencent.ai.polaris.example.a2a.boba.orders.BobaOrderStore.Item;
import com.tencent.ai.polaris.example.a2a.boba.orders.BobaOrderStore.Order;
import com.tencent.ai.polaris.example.a2a.boba.orders.BobaOrderStore.OrderException;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Collectors;

public final class BobaOrderTools {

    private final BobaOrderStore orders;

    public BobaOrderTools(BobaOrderStore orders) {
        this.orders = orders;
    }

    @Tool(name = "create_order", description = "按明确的下单请求创建演示订单，不收费。")
    public ToolResultBlock createOrder(
            @ToolParam(name = "items", description = "饮品清单，每项包含 drink（饮品名）和 quantity（杯数）")
            List<Item> items) {
        return result(() -> "创建成功：" + format(orders.create(items)));
    }

    @Tool(name = "list_orders", description = "列出当前所有演示订单及状态。")
    public ToolResultBlock listOrders() {
        List<Order> current = orders.list();
        return ToolResultBlock.text(current.isEmpty() ? "当前没有演示订单。" : current.stream()
                .map(BobaOrderTools::format).collect(Collectors.joining("\n")));
    }

    @Tool(name = "lookup_order", description = "查询指定演示订单的饮品、取餐状态和取餐号。")
    public ToolResultBlock lookupOrder(@ToolParam(name = "order_id", description = "订单号，例如 BOBA-1001")
                                      String orderId) {
        return result(() -> format(orders.lookup(orderId)));
    }

    @Tool(name = "update_order", description = "用完整的新饮品清单替换指定演示订单的原清单，不改变状态。")
    public ToolResultBlock updateOrder(
            @ToolParam(name = "order_id", description = "要修改的订单号") String orderId,
            @ToolParam(name = "items", description = "修改后的完整饮品清单，每项包含 drink 和 quantity")
            List<Item> items) {
        return result(() -> "修改成功：" + format(orders.update(orderId, items)));
    }

    @Tool(name = "delete_order", description = "按用户明确的取消或删除请求移除尚未出餐的演示订单。")
    public ToolResultBlock deleteOrder(@ToolParam(name = "order_id", description = "要删除的订单号") String orderId) {
        return result(() -> {
            orders.delete(orderId);
            return "演示订单 " + orderId.strip() + " 已删除。";
        });
    }

    private static ToolResultBlock result(Supplier<String> operation) {
        try {
            return ToolResultBlock.text(operation.get());
        } catch (OrderException error) {
            return ToolResultBlock.error(error.getMessage());
        }
    }

    private static String format(Order order) {
        String items = order.items().stream().map(item -> item.drink() + " × " + item.quantity())
                .collect(Collectors.joining("、"));
        String pickup = order.pickupCode() == null ? "" : "；取餐号：" + order.pickupCode();
        return "演示订单 " + order.orderId() + "：" + items + "；状态：" + order.status().label() + pickup;
    }
}
