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

import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

@Service
public class BobaOrderStore {

    private final AtomicLong sequence = new AtomicLong(1003);
    private final Map<String, Order> orders = new ConcurrentHashMap<>();

    public BobaOrderStore() {
        orders.put("BOBA-1001", new Order("BOBA-1001", List.of(new Item("云边茉莉", 2)), Status.READY, "A12"));
        orders.put("BOBA-1002", new Order("BOBA-1002", List.of(new Item("云桃乌龙", 1)), Status.PREPARING, null));
        orders.put("BOBA-1003", new Order("BOBA-1003", List.of(new Item("云谷燕麦", 1)), Status.COLLECTED, null));
    }

    public Order create(List<Item> items) {
        List<Item> validated = validateItems(items);
        String orderId = "BOBA-" + sequence.incrementAndGet();
        Order order = new Order(orderId, validated, Status.PLACED, null);
        orders.put(orderId, order);
        return order;
    }

    public List<Order> list() {
        return orders.values().stream().sorted(Comparator.comparing(Order::orderId)).toList();
    }

    public Order lookup(String orderId) {
        String normalized = normalize(orderId);
        return requireOrder(normalized, orders.get(normalized));
    }

    public Order update(String orderId, List<Item> items) {
        String normalized = normalize(orderId);
        List<Item> validated = validateItems(items);
        return orders.compute(normalized, (id, current) -> {
            Order order = requireEditable(id, current);
            return new Order(id, validated, order.status(), order.pickupCode());
        });
    }

    public void delete(String orderId) {
        String normalized = normalize(orderId);
        orders.compute(normalized, (id, current) -> {
            requireEditable(id, current);
            return null;
        });
    }

    private static String normalize(String orderId) {
        if (orderId == null || orderId.isBlank()) {
            throw new OrderException(ErrorKind.INVALID, "请提供演示订单号，例如 BOBA-1001。");
        }
        return orderId.strip().toUpperCase(Locale.ROOT);
    }

    private static List<Item> validateItems(List<Item> items) {
        if (items == null || items.isEmpty() || items.size() > 20) {
            throw new OrderException(ErrorKind.INVALID, "订单需要 1 到 20 个品项。");
        }
        return items.stream().map(item -> {
            if (item == null || item.drink() == null || item.drink().isBlank()
                    || item.drink().strip().length() > 100) {
                throw new OrderException(ErrorKind.INVALID, "饮品名不能为空，最多 100 个字符。");
            }
            if (item.quantity() == null || item.quantity() < 1 || item.quantity() > 100) {
                throw new OrderException(ErrorKind.INVALID, "每个品项的杯数须为 1 到 100 的整数。");
            }
            return new Item(item.drink().strip(), item.quantity());
        }).toList();
    }

    private static Order requireOrder(String orderId, Order order) {
        if (order == null) {
            throw new OrderException(ErrorKind.NOT_FOUND, "没有找到该演示订单：" + orderId + "。");
        }
        return order;
    }

    private static Order requireEditable(String orderId, Order current) {
        Order order = requireOrder(orderId, current);
        if (order.status() == Status.READY || order.status() == Status.COLLECTED) {
            throw new OrderException(ErrorKind.CONFLICT, "订单已出餐，不能修改或删除。");
        }
        return order;
    }

    public record Item(String drink, Integer quantity) {
    }

    public record Order(String orderId, List<Item> items, Status status, String pickupCode) {
    }

    public enum Status {
        PLACED("已下单"), PREPARING("制作中"), READY("待取餐"), COLLECTED("已取餐");

        private final String label;

        Status(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }
    }

    enum ErrorKind {
        INVALID, NOT_FOUND, CONFLICT
    }

    static final class OrderException extends RuntimeException {
        private final ErrorKind kind;

        OrderException(ErrorKind kind, String message) {
            super(message);
            this.kind = kind;
        }

        ErrorKind kind() {
            return kind;
        }
    }
}
