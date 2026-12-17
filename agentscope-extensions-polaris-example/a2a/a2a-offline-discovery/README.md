# 离线多 Agent 自动发现 Demo

同一个 Spring Boot JAR 可以启动一个 Supervisor 和多个独立的 Echo Agent。两种角色都复用 `EchoLastUserInputModel`，不需要公网、OpenAI API Key 或模型服务。Echo Agent 原样返回收到的文本；Supervisor 按请求指定的服务名选工具，不用模型做路由决策。该示例不依赖奶茶铺示例。

## 构建和部署

构建机使用 JDK 17 或更新版本、Maven，以及支持按服务类型查询的 Polaris Java SDK。请用可从构建机解析的实际版本替换 `POLARIS_JAVA_VERSION`；仓库默认的 `2.2.0.0` 不支持此 Demo 的自动发现。

```bash
export POLARIS_JAVA_VERSION='2.2.1.0-a2a-discovery-local' # 示例：已经安装到本机 Maven 仓库的 SDK 版本
mvn -pl :agentscope-extensions-polaris-example-a2a-offline-discovery -am \
    -Dpolaris-java.version="$POLARIS_JAVA_VERSION" -Dmaven.javadoc.skip=true -DskipTests package
```

将 `agentscope-extensions-polaris-example/a2a/a2a-offline-discovery/target/a2a-offline-discovery.jar` 复制到测试环境。运行只需要 JDK 17 或更新版本，以及到内网北极星和子 Agent 的网络连通性，不需要 Maven。

北极星服务端需支持 `Discover(SERVICES)` 按 `AI_AGENT` 类型过滤并在响应中回显类型。在专用测试命名空间中确认 `echo-alpha`、`echo-beta`、`echo-gamma` 的服务类型为 `AI_AGENT`，且对 Supervisor 所查询的命名空间可见。如果测试环境不会从实例注册元数据识别 Agent 类型，先在北极星创建对应的 Agent 服务，再启动进程。Supervisor 只消费目录，不注册自己。

各进程使用相同的北极星地址、命名空间；如果环境启用 token 鉴权，也需要设置相应的 `POLARIS_TOKEN`。以下示例在同一台机器的同一个终端执行，四个进程均在后台运行：

```bash
# 替换成实际环境的地址和命名空间
export POLARIS_DISCOVERY_ADDRESS='polaris.internal:8091'
export POLARIS_NAMESPACE='a2a-offline-demo'
```

```bash
mkdir -p logs

# Supervisor，默认 HTTP 端口 8899
nohup java -jar a2a-offline-discovery.jar --spring.profiles.active=supervisor \
  < /dev/null > logs/supervisor.log 2>&1 &

# 子 Agent，Agent 名就是北极星服务名
A2A_AGENT_NAME=echo-alpha A2A_SERVER_PORT=8901 \
  nohup java -jar a2a-offline-discovery.jar --spring.profiles.active=echo \
  < /dev/null > logs/echo-alpha.log 2>&1 &
A2A_AGENT_NAME=echo-beta A2A_SERVER_PORT=8902 \
  nohup java -jar a2a-offline-discovery.jar --spring.profiles.active=echo \
  < /dev/null > logs/echo-beta.log 2>&1 &
A2A_AGENT_NAME=echo-gamma A2A_SERVER_PORT=8903 \
  nohup java -jar a2a-offline-discovery.jar --spring.profiles.active=echo \
  < /dev/null > logs/echo-gamma.log 2>&1 &
```

Echo Agent 默认不配置 `server.address`，由 AgentScope A2A Starter 探测本机的非回环 IPv4，用于北极星实例注册和 AgentCard。多网卡环境若选错，可用 `--server.address=<Supervisor 可达的本机或 Pod IP>` 覆盖；不要填 `0.0.0.0`，它不是可供 Supervisor 调用的地址。Supervisor 仍默认只监听 `127.0.0.1`；需要远程访问时，可为 Supervisor 设置 `A2A_SERVER_ADDRESS`。本示例没有 HTTP 鉴权，仅在隔离测试网络使用。

## 验证发现和调用

以下 HTTP 请求都发给 Supervisor。`GET /Agent-list` 与 `GET /Agent` 等价，返回当前实际挂载到 Toolkit 的条目，包含真实 `name`、`namespace` 和内部 `toolName`。没有发现到可挂载的 Agent 时返回 `[]`。调用请传 `name`，不要传 `toolName`。

```bash
curl -sS http://127.0.0.1:8899/Agent-list
curl -sS http://127.0.0.1:8899/Agent

# GET 快速验证：默认发送 hello
curl -sS http://127.0.0.1:8899/Agent/echo-alpha

# POST 自定义消息
curl -sS http://127.0.0.1:8899/Agent/echo-beta \
  -H 'Content-Type: application/json' -d '{"message":"北极星离线联调"}'

# 也可以在 /Agent 中传 name；跨命名空间同名时指定 namespace
curl -sS http://127.0.0.1:8899/Agent \
  -H 'Content-Type: application/json' \
  -d '{"name":"echo-beta","namespace":"a2a-offline-demo","message":"北极星离线联调"}'
```

调用成功示例：`{"namespace":"a2a-offline-demo","name":"echo-beta","reply":"北极星离线联调"}`。未挂载返回 `404`，同名且未指定命名空间返回 `409`，A2A 调用失败返回 `502`。点名调用仍走 AgentScope 的 `Toolkit → SubAgentTool → A2A`，由 Polaris 在调用时解析目标服务的健康实例和 AgentCard。

## 验证热更新

1. 先只启动 Supervisor 和 `echo-alpha`，观察 `/Agent-list`。
2. 保持 Supervisor 运行，部署 `echo-beta`，使其服务对查询命名空间可见。等北极星刷新（默认约 5 秒，另有抖动），再查 `/Agent-list` 并调用 `/Agent/echo-beta`。
3. 注销 `echo-beta` 的最后一个实例，保留服务。等北极星实例列表刷新后，`/Agent-list` 不再列出它，点名调用返回 `404`。重新注册首个实例后可再次挂载。只停止进程但实例仍存在（例如等待健康检查摘除）时，工具可能仍在，点名可能返回 `502`。

目录变化会在下一次 HTTP 请求发起的 Agent 调用开始时应用，不会在同一次 ReAct 执行中间更改 Toolkit；无需重启 Supervisor。

## 本地集成测试

用上面同一个支持类型查询的 SDK 版本运行。测试启动本地模拟北极星、一个 Supervisor 和两个实际的 Echo A2A 服务，不需要真实北极星或公网模型：

```bash
mvn -pl :agentscope-extensions-polaris-example-a2a-offline-discovery -am \
    -Dpolaris-java.version="$POLARIS_JAVA_VERSION" \
    -Dtest=OfflineDiscoveryIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test
```
