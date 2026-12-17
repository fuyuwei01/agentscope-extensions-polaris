# 云边奶茶铺：A2A 多 Agent 自动发现

店长在同一个终端会话里使用 `PolarisAgentCatalog` 和 `PolarisSubAgentHook`，从北极星发现当前命名空间可见的子 Agent，在每轮用户调用开始时更新 `ReActAgent` 的原生 `SubAgentTool`。店长只作为客户端，不预配子 Agent 名单或地址；三个子 Agent 各自用 AgentScope 的 Spring Boot A2A Starter 提供 JSON-RPC，并向北极星注册。

| 模块 | 默认端口 | 职责 |
|---|---:|---|
| `boba-supervisor` | 无（CLI） | 接待顾客、路由并汇总子 Agent 回复 |
| `boba-menu` | `8888` | 查菜单、单杯标价，按口味推荐饮品 |
| `boba-orders` | `8889` | 通过 A2A 或 REST 创建、查询、修改和取消内存演示订单；不支付 |
| `boba-quote` | `8890` | 根据杯数、加料、满减生成演示报价 |

## 菜单和演示数据

| 饮品 | 标准杯 | 口味 |
|---|---:|---|
| 云边茉莉 | ¥18 | 清淡茉莉花香 |
| 桂花云露 | ¥22 | 桂花和乌龙，花香浓 |
| 云桃乌龙 | ¥17 | 白桃和乌龙，清爽果香 |
| 云谷燕麦 | ¥24 | 燕麦奶茶，口感醇厚 |

珍珠每杯加 ¥2，椰果每杯加 ¥3；全单原价满 ¥50 减 ¥5 一次。例如，两杯云边茉莉都加珍珠应为 ¥40；三杯云桃乌龙不加料原价 ¥51，满减后 ¥46。菜单和报价 Agent 的 prompt 共用 [`config/boba-catalog.yml`](config/boba-catalog.yml)；报价由模型按 prompt 计算，不是生产计价规则。没有 RAG、MCP 或数据库。

初始样例：`BOBA-1001` 待取餐（取餐号 `A12`）、`BOBA-1002` 制作中、`BOBA-1003` 已取餐。新订单处于 `PLACED`（已下单）；取消会从内存移除，已出餐的订单不能修改或删除。进程重启后恢复初始样例，各实例的内存不共享，联调用单个订单实例。

## 构建和配置

需要 JDK 17、Maven，以及支持 `Discover(SERVICES)` 按 `AI_AGENT` 过滤并回显类型的北极星服务端和 SDK。若使用适配中的 SDK，先在对应的 `polaris-java` 源码目录安装本地版本：

```bash
mvn -pl polaris-distribution/polaris-all,polaris-ai-skill/polaris-ai-skill-factory -am \
  -Drevision=2.2.1.0-a2a-discovery-local -DskipTests -Dmaven.javadoc.skip=true install
```

在扩展仓库根目录构建四个模块；如果已有适配的 SDK 版本，可以替换版本号：

```bash
DEMO=agentscope-extensions-polaris-example/a2a/a2a-auto-discovery
mvn -pl "$DEMO/boba-supervisor,$DEMO/boba-menu,$DEMO/boba-orders,$DEMO/boba-quote" \
  -am -Dpolaris-java.version=2.2.1.0-a2a-discovery-local -Dmaven.javadoc.skip=true package
```

运行前，四个终端都使用相同的环境变量，并设置上述 `DEMO` 路径：

| 环境变量 | 配置 |
|---|---|
| `POLARIS_DISCOVERY_ADDRESS` | 北极星发现地址，默认 `127.0.0.1:8091` |
| `POLARIS_NAMESPACE` | 已创建的测试命名空间，默认 `default`；建议隔离测试 |
| `POLARIS_TOKEN` | 北极星有鉴权时填写 |
| `OPENAI_API_KEY` | 四个 Agent 默认都使用 OpenAI Chat Completions；运行时提供密钥 |
| `OPENAI_BASE_URL` / `OPENAI_MODEL` | 默认 `https://api.openai.com/v1` / `gpt-4.1-mini`；可换成兼容服务和支持工具调用的模型 |

`TOKEN_HUB_API_KEY` 和 `TOKEN_HUB_BASE_URL` 仍可作为兼容配置。对话会发往配置的模型服务，只使用样例数据。

## 启动和验证热更新

先在两个终端分别启动菜单和订单服务。以下命令用于**同机联调**；跨机器时需替换 `--server.address`，确保 AgentCard URL 能被店长访问。

```bash
java -jar "$DEMO/boba-menu/target/boba-menu.jar" --server.address=127.0.0.1
java -jar "$DEMO/boba-orders/target/boba-orders.jar" --server.address=127.0.0.1
```

在第三个终端启动店长：

```bash
java -jar "$DEMO/boba-supervisor/target/boba-supervisor.jar"
```

1. 输入 `/agents`，确认只有菜单、订单两个工具。问「推荐一款清淡花香的饮品」和「`BOBA-1001` 能取餐了吗？」；终端打印 `[delegate]`，应分别指向菜单和订单。
2. 保持店长运行。在第四个终端启动报价服务：`java -jar "$DEMO/boba-quote/target/boba-quote.jar" --server.address=127.0.0.1`。
3. 等一次 SDK 刷新（默认约 5–6 秒），用 `/agents` 确认多了 `remote_agent_boba-quote`，再问「刚才推荐的那款，两杯都加珍珠，一共多少？」若上一步推荐了云边茉莉，应调用报价并返回 ¥40。
4. 从店长可见的目录移除报价服务，或停止报价进程并在北极星删除该测试服务。刷新后的下一轮 `/agents` 应回到两个工具。只停实例不一定会删除服务；如果仍可见但没有健康实例，工具可能仍在，调用会失败。

`/agents` 打印模型实际收到的工具名和描述。`/call <工具名> <消息>` 强制选一个当前可见工具，仍走原生 Toolkit 和 A2A，例如 `/call remote_agent_boba-orders BOBA-1001 可以取餐了吗`。子 Agent 仍会调用模型；`A2A_DEMO_MODEL=mock` 只关闭店长的 LLM，适合单独调试发现与委派。设 `A2A_DISCOVERY_LOG_LEVEL=DEBUG` 可查看目录刷新和实例选择。

**能力描述来源：** 子 Agent 在 AgentCard 中发布 `skills`。店长构造工具时使用的是北极星 `Discover(SERVICES)` 返回的服务级 `extended_metadata`，不会逐个查 AgentCard。若北极星部署不会从 AgentCard 同步技能，可在测试服务的扩展元数据中录入对应技能（见各子模块 `application.yml`）；没有扩展元数据时仍能按服务名发现、用 `/call` 验证，但自然语言路由能用的能力信息会更少。列表为空时先确认服务类型为 `AI_AGENT`，不是预先创建的同名普通微服务。

## 演示订单 CRUD

**对话方式：** 对店长依次说「帮我下单两杯云边茉莉和一杯云谷燕麦」→「查一下这个订单」→「把这个订单改成三杯云桃乌龙和一杯云谷燕麦」→「取消这个订单」→「再查一下这个订单」。取消后应查不到。可用 `/call remote_agent_boba-orders <消息>` 指定子 Agent；在 `/call` 的每条消息里请写明订单号。

**REST 方式：** 订单 Agent 的 A2A 工具和 REST 共用同一个内存订单库。你可以在对话中下单，用 REST 查或改，再回到对话里看到变化。接口的 [OpenAPI 3.0 规范](boba-orders/src/main/resources/static/openapi.yaml) 也由服务在 `/openapi.yaml` 提供，可导入 Postman、Apifox 或 Swagger Editor。

| 接口 | 作用 | 成功状态 |
|---|---|---|
| `POST /api/orders` | 创建，返回订单与 `Location` | `201` |
| `GET /api/orders` | 列出全部样例订单 | `200` |
| `GET /api/orders/{orderId}` | 按订单号查询 | `200` |
| `PUT /api/orders/{orderId}` | 替换整张订单的饮品清单，保留状态 | `200` |
| `DELETE /api/orders/{orderId}` | 删除尚未出餐的订单 | `204` |

无效品项返回 `400`，不存在的订单返回 `404`，修改或删除已出餐订单返回 `409`。直接测试 HTTP 时不需要北极星或模型：

```bash
java -jar "$DEMO/boba-orders/target/boba-orders.jar" \
  --agentscope.polaris.enabled=false --agentscope.a2a.server.enabled=false --agentscope.agent.enabled=false
```

在另一个终端运行（提取订单号需要 `jq`）：

```bash
API=http://127.0.0.1:8889/api/orders
curl -fsS http://127.0.0.1:8889/openapi.yaml
ORDER_ID=$(curl -fsS "$API" -H 'Content-Type: application/json' \
  -d '{"items":[{"drink":"云边茉莉","quantity":2}]}' | jq -er .orderId)
curl -fsS "$API/$ORDER_ID"
curl -fsS -X PUT "$API/$ORDER_ID" -H 'Content-Type: application/json' \
  -d '{"items":[{"drink":"云桃乌龙","quantity":3}]}'
curl -fsS "$API"
curl -i -X DELETE "$API/$ORDER_ID"  # 204
curl -i "$API/$ORDER_ID"           # 404
```

接口没有鉴权，只处理假数据，订单服务默认绑定 `127.0.0.1`；仅在隔离的联调网络中改用其他监听地址，不要暴露到公网。

## 自动验证

上面的构建命令也运行测试：用模拟北极星和三个本地 A2A 端点验证店长在同一会话看到 `2 → 3 → 2`；另外验证订单工具和实际 REST 接口能交叉完成 CRUD、共用同一份状态。不需要真实北极星或 OpenAI 凭证。默认的旧版 SDK 会跳过依赖按类型发现的集成用例。
