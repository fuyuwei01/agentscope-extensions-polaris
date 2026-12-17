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
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BobaOrderToolsTest {

    private final BobaOrderTools tools = new BobaOrderTools(new BobaOrderStore());

    @Test
    void normalizesOrderIdAndReturnsThePickupCodeForAReadyOrder() {
        String result = lookup("  boba-1001 ");
        assertTrue(result.contains("BOBA-1001"));
        assertTrue(result.contains("待取餐"));
        assertTrue(result.contains("A12"));
    }

    @Test
    void distinguishesPreparingCollectedAndUnknownOrders() {
        String preparing = lookup("BOBA-1002");
        assertTrue(preparing.contains("制作中"));
        assertFalse(preparing.contains("取餐号"));
        assertTrue(lookup("BOBA-1003").contains("已取餐"));
        assertTrue(lookup("BOBA-9999").contains("没有找到"));
        assertTrue(lookup(" ").contains("请提供"));
    }

    @Test
    void createsListsUpdatesAndDeletesAnOrder() {
        assertTrue(text(tools.createOrder(List.of(new Item("云边茉莉", 2), new Item("云谷燕麦", 1))))
                .contains("BOBA-1004"));
        assertTrue(text(tools.listOrders()).contains("云边茉莉 × 2、云谷燕麦 × 1"));
        assertTrue(lookup("BOBA-1004").contains("已下单"));
        assertTrue(text(tools.updateOrder("BOBA-1004", List.of(new Item("云桃乌龙", 3))))
                .contains("云桃乌龙 × 3"));
        assertFalse(lookup("BOBA-1004").contains("云谷燕麦"));
        assertTrue(text(tools.deleteOrder("BOBA-1004")).contains("已删除"));
        assertTrue(lookup("BOBA-1004").contains("没有找到"));
        assertFalse(text(tools.listOrders()).contains("BOBA-1004"));
    }

    @Test
    void rejectsInvalidItemsAndChangesToServedOrders() {
        assertTrue(text(tools.createOrder(List.of())).contains("Error:"));
        assertTrue(text(tools.createOrder(List.of(new Item("云谷燕麦", 0)))).contains("Error:"));
        assertTrue(text(tools.createOrder(List.of(new Item(" ", 1)))).contains("Error:"));
        assertTrue(text(tools.updateOrder("BOBA-1001", List.of(new Item("云桃乌龙", 1)))).contains("不能修改"));
        assertTrue(text(tools.deleteOrder("BOBA-1003")).contains("不能修改或删除"));
        assertTrue(lookup("BOBA-1001").contains("A12"));
        assertTrue(lookup("BOBA-1003").contains("已取餐"));
    }

    private String lookup(String orderId) {
        return text(tools.lookupOrder(orderId));
    }

    private String text(ToolResultBlock result) {
        return ((TextBlock) result.getOutput().get(0)).getText();
    }
}
