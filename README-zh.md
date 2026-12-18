# AgentScope Extensions Polaris

[![License](https://img.shields.io/badge/License-BSD%203--Clause-blue.svg)](https://opensource.org/licenses/BSD-3-Clause)

[English](./README.md) | 简体中文

README:

- [介绍](#介绍)
- [模块](#模块)
- [A2A 注册](#a2a-注册)
- [Skill 用法](#skill-用法)
- [MCP 发现](#mcp-发现)
- [调用监控](#调用监控)
- [如何构建](#如何构建)

## 介绍

AgentScope Extensions Polaris 是一个 [AgentScope Java](https://github.com/agentscope-ai/agentscope-java) 扩展项目，集成 [北极星](https://polarismesh.cn/)（PolarisMesh）实现 A2A 注册与发现、已发布和服务挂载 Skill 的只读加载，以及 MCP 服务发现与远程工具绑定。

- [北极星 Github](https://github.com/polarismesh/polaris)
- [AgentScope Java Github](https://github.com/agentscope-ai/agentscope-java)

当前已支持的能力：

- **A2A 管理** — Agent-to-Agent（A2A）端点注册到北极星，并动态发现对端 Agent
- **Skill 加载** — 从北极星加载已发布的 Skill，包括服务挂载的指定版本，并接入 AgentScope Agent
- **MCP 发现** — 发现已注册的 MCP Server，将远程工具绑定到 Toolkit，实例失效时重新连接兼容副本。服务端注册由外部组件完成。
- **Harness 集成示例** — 同一个 HarnessAgent 接入 MCP 发现、Skill 加载与 A2A 注册发现，见 [示例说明](agentscope-extensions-polaris-example/harness/README.md)。使用独立 `harness-example` profile。

## 模块

```
agentscope-extensions-polaris (root)
├── agentscope-extensions-polaris-bom                 # 版本管理 BOM
├── agentscope-extensions-polaris-core                # Polaris SDK 封装（polaris-all）
├── agentscope-extensions-polaris-mcp                 # MCP 客户端发现与会话管理
├── agentscope-extensions-polaris-a2a                 # A2A 注册 / 发现
├── agentscope-extensions-polaris-skill               # Skill 只读仓库
├── agentscope-extensions-polaris-spring-boot-starter # Spring Boot 自动装配（Boot 3.2+）
└── agentscope-extensions-polaris-example             # 示例（不发布）
```

## A2A 注册

`PolarisAgentRegistry` 默认以空协议和端口 `1` 向北极星注册每个不同的 transport host。
同一 host 上的多个 transport 共用一个注册实例。客户端访问的 A2A 端点 URL 保留在 AgentCard 中。

实例元数据包含 `ai-agent-name`、保存完整 AgentCard JSON 的 `ai-agent-card`，以及表示 A2A 协议版本的
`ai-a2a-version`。协议版本取自 `AgentCard.protocolVersion`，当前 AgentScope 1.0.12 使用 `0.3.0`。
北极星实例的 `version` 仍取自 `AgentCard.version`，表示 Agent 自身的业务版本。

通过 `agentscope.polaris.a2a.registry.port` 可以指定北极星实例注册端口：

```yaml
agentscope:
  polaris:
    address: 127.0.0.1:8091
    a2a:
      registry:
        port: 18080        # 可选，默认 1
```

纯 Java 用法：`PolarisAgentRegistry.builder(context).port(18080).build()`。
原有的纯 Java 和 Spring Boot A2A server 示例都支持 `POLARIS_REGISTRY_PORT` 环境变量，默认 `1`。该设置用于注册和注销；
A2A server 的监听端口需要单独配置。

### Spring Boot 服务端示例

基础示例 [`a2a-server-spring-boot`](agentscope-extensions-polaris-example/a2a/a2a-server-spring-boot)
直接使用官方 AgentScope Starter，提供 `/` 上的 JSON-RPC 接口并注册到北极星。
学习 Spring Boot 基础接入时从该示例开始。

进阶示例 [`a2a-server-additional-interfaces-spring-boot`](agentscope-extensions-polaris-example/a2a/a2a-server-additional-interfaces-spring-boot)
增加 HTTP 端口（默认 `8888`）上的 HTTP+JSON `/a2a/rest`，以及 `A2A_GRPC_PORT`（默认 `8889`）上的 gRPC。
`additionalInterfaces` 仅声明这两个额外协议，三个协议共用一个 Agent 和任务存储；
注册时完整卡片保存在一个北极星实例中。构建、离线测试和注册步骤见各示例 README。

Spring Boot 客户端通过示例专用配置 `polaris.demo.discovery.agent-name` 选择要发现的北极星服务，
默认 `polaris-a2a-example-agent`，也可通过 `A2A_AGENT_NAME` 环境变量设置。例如，启动客户端时传入
`--polaris.demo.discovery.agent-name=my-agent`。该属性由本项目示例定义，不是 AgentScope 官方 Starter 的配置。

## Skill 用法

`PolarisSkillRepository` 实现 AgentScope 的 `AgentSkillRepository` 接口，从北极星拉取已发布的 Skill 包（只读）。完整示例见 [`agentscope-extensions-polaris-example/skill/skill-client`](agentscope-extensions-polaris-example/skill/skill-client)：

```bash
POLARIS_ADDRESS=127.0.0.1:8091 POLARIS_SKILL_ADDRESS=127.0.0.1:8094 \
  java -jar agentscope-extensions-polaris-example/skill/skill-client/target/*-jar-with-dependencies.jar
```

纯 Java 示例里的 `POLARIS_SKILL_ADDRESS` 是可选项。不设置时，
`PolarisContextManager.fromAddress(addr)` / `PolarisServerProperties` 会把主北极星地址的端口改写为
`8094` 作为 Skill 服务地址。

只读取挂到某个北极星服务上的技能（`Service.extended_metadata`），用 `PolarisMountedSkillRepository`。它继承 `PolarisSkillRepository`，读操作按挂载名集合过滤。示例见 [`agentscope-extensions-polaris-example/skill/skill-mounted-client`](agentscope-extensions-polaris-example/skill/skill-mounted-client)：

```java
try (PolarisContextManager context =
        PolarisContextManager.fromAddress("127.0.0.1:8091", "127.0.0.1:8094")) {
    PolarisMountedSkillRepository repo =
            PolarisMountedSkillRepository.from(context, "demo-agent");
    List<AgentSkill> skills = repo.getAllSkills();
}
```

`serviceName` 指定要读取挂载技能的北极星服务。下面的 A2A 示例中，它与 Agent 注册名一致。运行示例：

```bash
POLARIS_ADDRESS=127.0.0.1:8091 POLARIS_SKILL_ADDRESS=127.0.0.1:8094 \
POLARIS_SERVICE=demo-agent \
  java -jar agentscope-extensions-polaris-example/skill/skill-mounted-client/target/*-jar-with-dependencies.jar
```

### 让 Agent 用上北极星里的技能

[`agentscope-extensions-polaris-example/a2a/a2a-server`](agentscope-extensions-polaris-example/a2a/a2a-server)
把一个 `ReActAgent` 通过 A2A 注册到北极星，并使用挂在同一个服务上的技能：`PolarisAgentRegistry`
以 agent card 名字注册 Polaris 服务，`PolarisMountedSkillRepository` 按同一个名字读取挂载的技能，
于是 agent 提供的正是挂在它自己身上的技能。

`ReActAgent.Builder` 接收的是 `SkillBox` 而不是 repository，所以示例里自己做了桥接：

```java
Toolkit toolkit = new Toolkit();
SkillBox skillBox = new SkillBox(toolkit);
for (AgentSkill skill : repo.getAllSkills()) {
    skillBox.registration().skill(skill).apply();
}
ReActAgent agent = ReActAgent.builder()
        .model(model)
        .toolkit(toolkit)
        .skillBox(skillBox)      // 自动注册 load_skill_through_path 与 SkillHook
        .build();
```

A2A server 每个请求都会新建 agent，因此这段接线放在一个 `BaseReActAgentRunner` 子类里，每次都新建
`Toolkit` 与 `SkillBox`——`skillBox(...)` 会把该 box 重新绑定到当前 agent 的 toolkit 副本上，多个
agent 共享一个 box 时并发构建会让技能激活作用到别的 toolkit 上。每请求重建同时也刷新了技能目录；
两个 repository 都会缓存列表结果与技能 zip，正常不会真的打到北极星服务端。读取失败只记警告，agent
在无技能状态下继续服务。

用 [`a2a/a2a-client`](agentscope-extensions-polaris-example/a2a/a2a-client) 与它对话，其输入支持
`/skill-list`（列出已进入 Agent 的技能）和 `/skill <name>`（通过 `load_skill_through_path` 打印某个
技能的 SKILL.md）。两个命令的语义写在 system prompt 里，因此接真模型时由模型自己完成：

```bash
POLARIS_DISCOVERY_ADDRESS=127.0.0.1:8091 POLARIS_SKILL_ADDRESS=127.0.0.1:8094 \
A2A_AGENT_NAME=demo-agent \
TOKEN_HUB_API_KEY=sk-xxx TOKEN_HUB_BASE_URL=https://api.openai.com/v1 OPENAI_MODEL=gpt-4o \
  java -jar agentscope-extensions-polaris-example/a2a/a2a-server/target/*-jar-with-dependencies.jar
```

技能默认取自 agent 自己的服务（`POLARIS_SKILL_SOURCE=mounted`）；`published` 表示 namespace 下所有
已发布技能，`none` 表示不用技能。挂载动作本身在北极星侧完成——实例注册无法把技能挂到服务上。

测试环境接不上大模型时，不设 `TOKEN_HUB_API_KEY`（或设 `A2A_MOCK_LLM=true`），会切到离线 mock 模型
响应同样两个命令：它直接解析注入到 system prompt 里的技能目录，并真的发出
`load_skill_through_path` 工具调用，北极星 → SkillBox → Agent 这条链路依然被完整验证。关闭技能时，
mock 只回显最后一条用户消息。

若希望技能自动刷新而不自己重建 agent，可以用 `HarnessAgent` 及其 `DynamicSkillHook`：

```java
try (PolarisContextManager context = PolarisContextManager.fromAddress("127.0.0.1:8091")) {
    AgentSkillRepository repo = PolarisSkillRepository.from(context);
    agent = HarnessAgent.builder().skillRepository(repo) /* ... */ .build();
}
```

### Spring Boot

Spring Boot starter 可以根据 `agentscope.polaris.skill` 自动装配同一个只读仓库。
嵌套的 `skill.address` 会覆盖 SkillAPI 地址；留空时会把主北极星地址端口改写为 `8094`。

```yaml
agentscope:
  polaris:
    address: 127.0.0.1:8091
    namespace: default
    skill:
      enabled: true
      address: ""          # 空则复用主地址的 host，并把端口改为 8094
      names: []
      version: ""
      mounted:
        enabled: false     # true 时切到 PolarisMountedSkillRepository
```

`names` 非空时，仓库只加载这些名字并跳过列表查询。`mounted.enabled=true` 时忽略 `names` / 列表查询，
只读取当前 Agent 对应服务 `extended_metadata` 上挂载的技能。服务名默认取
`agentscope.a2a.server.card.name`，为空再取 `agentscope.agent.name`；可用
`mounted.service-name` 覆盖。

AgentScope starter 里 `agentscope.agent` 生成的 `ReActAgent` 不带 `SkillBox`，只有仓库 bean 技能
到不了 Agent。因此本 starter 会在 `AgentscopeAutoConfiguration` 之前声明同一个 `ReActAgent` bean
（名字、system prompt、`max-iters` 都保持一致，额外挂上装有北极星技能的 `SkillBox`），AgentScope
那个会因为 `@ConditionalOnMissingBean` 自动退让。想保留原来的 Agent，设
`agentscope.polaris.skill.attach-to-agent=false`。自己构建 Agent 的应用照旧把
`AgentSkillRepository` bean 接到 `HarnessAgent` / `ReActAgent` 上即可。

### 说明

- **只读**：不支持 `save` / `delete` / `watch`；Skill 在北极星控制台发布与管理。
- **独立端口**：普通 Polaris 服务发现使用 `8091`；Polaris SkillAPI 使用 `8094`。
- **本地缓存**：下载的 Skill zip 由 polaris-java 缓存在 `./polaris/backup/skill`。
- **共享连接**：`SkillAPI` 与 A2A 扩展共用同一 `SDKContext`。`PolarisSkillRepository.close()` 是空操作，不得销毁 `SkillAPI` / `SDKContext`。`PolarisContextManager.close()` / `SkillAPI.destroy()` **会**销毁共享的 `SDKContext`，其生命周期必须长于 Agent。上面示例中的 try-with-resources 适合短示例；生产环境中 Agent 存活期间必须一直持有该 context。

## MCP 发现

服务端由 Spring AI Polaris 或其他兼容组件注册；客户端读取实例 `host`、`port`、`protocol` 和 `metadata[mcp-endpoint-path]`，通过 MCP 获取工具目录。

Spring Boot 应用引入 AgentScope 基础 Starter 与本项目 Polaris Starter，沿用已有模型配置：

```yaml
agentscope:
  agent:
    enabled: true
  polaris:
    enabled: ${POLARIS_ENABLED:true}
    address: ${POLARIS_DISCOVERY_ADDRESS:${POLARIS_ADDRESS:127.0.0.1:8091}}
    namespace: default
    token: ${POLARIS_TOKEN:}
    mcp:
      discovery:
        attach-to-toolkit: true
        clients:
          - service-name: business-mcp-server
```

默认 Agent 的 Toolkit 自动获得远程工具。自定义 Toolkit Bean 设置 `toolkit-bean-name`；多个 Toolkit 必须明确指定目标。每个 prototype Toolkit 使用独立 Wrapper，绑定完成后才构建 Agent。

会话结束调用 `PolarisMcpClientFactory.release(agent.getToolkit())`，只移除该副本的工具，其他副本继续使用共享连接。原始 Toolkit 也保留使用权，单例 Toolkit 可以继续构建新 Agent；不再使用原始 Toolkit 时调用 `factory.release(originalToolkit)`。全部使用者释放或被垃圾回收后才关闭连接。AgentScope 构建 Agent 时复制 Toolkit，Spring 后处理器自动识别副本；代码中自行构建 Agent 时调用 `factory.retain(agent.getToolkit())`。默认 `idle-timeout: 10m` 回收闲置网络连接和发现订阅，下一次调用重新初始化，业务会话状态不保证保留。

设置 `ToolkitConfig.allowToolDeletion(false)` 时，只要 Toolkit 仍持有任意已绑定的 MCP 工具，`release()` 就保留它的使用权，这些工具仍可正常调用；该使用权在 Toolkit 被垃圾回收或工厂关闭时结束。

`name`、`async-client`、超时都是可选客户端策略；默认异步、请求超时 30s、初始化超时 10s。HTTPS 服务按需配置 `default-scheme: https`；鉴权使用消费方的 `headers` 或 Builder `headerProvider`。服务端 IP、传输和入口路径不在客户端重复配置。

同一 Wrapper 的调用复用所选实例，实例失效后连接兼容副本。已经发送到旧实例的调用会保留旧连接，直到调用完成、报错或取消；显式关闭客户端或工厂会立即关闭连接。不同工具 Schema 或工具重名明确失败。已经发送的工具请求不自动重放。SDK 高级路由和逐次调用负载均衡不在首期。

普通 Java、Spring Boot 客户端、Spring AI Polaris MCP Server 示例及真实北极星 E2E 入口见 [MCP 示例](agentscope-extensions-polaris-example/mcp/README.md)。

## 调用监控

默认关闭。开启后，Polaris Java SDK 汇总调用次数、结果和耗时。`call-reporting.mode` 在应用启动时选择采集方式：`push`（默认）主动推送到 PushGateway，`pull` 则暴露 HTTP 端点供 Prometheus 定期抓取。两种模式不会同时启用。`address` 仍是北极星注册发现地址。

```yaml
agentscope:
  polaris:
    address: 127.0.0.1:8091
    call-reporting:
      enabled: true
      mode: push
      push-gateway-address: 127.0.0.1:9091
```

将 `push-gateway-address` 替换为实际指标网关地址（`host:port`）。不填时使用 SDK 配置，默认发现 `Polaris/polaris.pushgateway`。普通 Java 可以在创建 `PolarisContextManager` 前设置 `properties.getCallReporting().setEnabled(true)` 和 `setPushGatewayAddress(...)`；普通 Java MCP 和 A2A 客户端示例也支持环境变量 `POLARIS_CALL_REPORTING_ENABLED` 与 `POLARIS_PUSH_GATEWAY_ADDRESS`。

**拉取模式**：改用以下配置，并在 Prometheus 添加该应用实例为抓取目标，路径为 `/metrics`。无需配置 PushGateway。

```yaml
agentscope:
  polaris:
    call-reporting:
      enabled: true
      mode: pull
    admin:
      host: 127.0.0.1
      port: 28080
```

`admin.host` 和 `admin.port` 配置 Pull 模式下 Polaris SDK 的 Admin 监听地址，以上为默认值。本机采集可直接用 `http://127.0.0.1:28080/metrics`；远程采集需绑定采集器可访问的地址，并限制入站访问。普通 Java 在创建上下文前调用 `properties.getCallReporting().setMode(PolarisServerProperties.CallReporting.Mode.PULL)`，通过 `properties.getAdmin()` 按需设置主机和端口。拉取使用 SDK 原有的指标标签；Barad 的 URL 类型分组和独立 `callee_tool` 标签目前仅用于推送。

- **MCP**：由 `PolarisMcpClientWrapper` 自动记录发往选中实例的工具调用，MCP `isError=true` 和调用异常都记为失败。
- **远程子 Agent（A2A）**：用 `polarisAgentCardResolver.agentBuilder(agentName).build()` 创建客户端，而不是直接把 resolver 传给 `A2aAgent.builder()`。保留默认的单调用并发保护；指标使用该次调用选中的北极星注册实例，按 AgentScope 的 `PostCallEvent` / `ErrorEvent` 记录结果。
- **范围**：不上传提示词、工具参数、回复正文或异常详情。没有选中实例的发现失败、客户端取消、进程内 `SubAgentTool` 和独立治理事件不在本次上报范围。A2A 协议任务状态未映射为 AgentScope 异常时，指标只反映 AgentScope 调用是否返回，不代表远端任务业务成功。

PushGateway 新协议需要使用包含类型分组支持的 Polaris Java SDK：URL 分组标签 `callee_instance_type` 为 `mcp` 或 `agent`；MCP 正文的 `callee_method` 是登记的入口路径（SSE 模式下为 SSE 入口），`callee_tool` 是工具名。当前默认依赖仍使用旧协议，MCP 工具名仍在 `callee_method`；联调新版 SDK 时可用 `-Dpolaris-java.version=<SDK版本>` 覆盖。网关接收成功后，仍需在 Barad 验证工具可分别查询、A2A 归为 `agent`。

## 如何构建

**Linux and Mac**

```bash
./mvnw clean install
```

**Windows**

```bash
.\mvnw.cmd clean install
```

## 许可证

本项目基于 [BSD 3-Clause 许可证](https://opensource.org/licenses/BSD-3-Clause) 开源。
