# Orbit 新架构补充方案 — DSH 原生插件与护栏设计

## 1. 总体设计

采用 DeepSeek Harness 原生 Cordis 插件机制，将护栏执行、任务记录、审计、MCP 换票等能力部署到沙箱内部。

Orbit 负责管理和下发配置，DSH Agent 负责加载插件，插件在沙箱内独立执行。

所有主题共用同一套插件代码，通过不同的主题配置实现业务差异化。

```mermaid
flowchart TB
    subgraph Orbit["Orbit 控制面"]
        A[主题管理]
        B[护栏策略管理]
        C[MCP 授权管理]
        D[沙箱生命周期管理]
        E[MCP 换票服务]
    end

    subgraph Sandbox["AGS 沙箱"]
        F[Gateway]
        G[DSH Agent]
        H[Cordis 插件机制]

        subgraph Plugins["Orbit 原生插件"]
            I[orbit-guardrails]
            J[orbit-audit]
            K[orbit-mcp]
        end

        F <-->|ACP| G
        G --> H
        H --> I
        H --> J
        H --> K
    end

    L[客户端] <-->|WSS + ACP| F
    M[(S3 对象存储)]

    A --> D
    B --> D
    C --> D
    D -->|创建沙箱并注入配置地址| Sandbox
    D -->|保存配置快照| M
    Plugins -->|读取配置快照| M
    J -->|任务记录及审计数据| M
    K -->|申请换票| E
```

## 2. 职责划分

| 组件 | 职责 |
|---|---|
| Orbit | 主题管理、策略配置、配置下发、沙箱管理、并发控制、MCP 核身 |
| DSH Agent | Agent 运行时、Cordis 插件加载、原生 Hook、ACP、会话管理 |
| Gateway | WSS 通信、Ticket 核销、任务 ID 生成、沙箱续期 |
| Orbit 插件 | 护栏执行、任务记录、审计、MCP 换票接入 |
| S3 | 配置快照、任务记录、审计数据、会话历史持久化 |
| 业务服务 | 最终业务授权及业务临时令牌签发 |
| AGS | 沙箱运行、超时自动回收 |

Orbit 不参与实时消息转发，不参与每次护栏判断，不依赖任务心跳维护并发额度。

---

## 3. 插件设计

第一版固定提供三个 Cordis 原生插件。

| 插件 | 职责 | 是否必装 |
|---|---|---|
| `orbit-guardrails` | 输入护栏、输出护栏、业务相关性、执行护栏 | 是 |
| `orbit-audit` | 任务生命周期记录、审计数据持久化 | 是 |
| `orbit-mcp` | MCP 访问控制、换票及业务令牌接入 | 是 |

三个插件均使用 TypeScript + Bun 开发，与现有 DSH Agent 技术栈保持一致。

### 3.1 插件与主题的关系

所有主题共享同一套插件，通过配置决定具体行为。

| 配置项 | 财务助手 | 研发助手 | 客服助手 |
|---|---|---|---|
| 输入护栏 | 开启 | 开启 | 开启 |
| 输出护栏 | 开启 | 关闭 | 开启 |
| 业务相关性 | 财务领域 | 研发领域 | 客服领域 |
| Shell 执行 | 禁止 | 允许 | 禁止 |
| MCP 授权 | 财务工具 | 研发工具 | 客服工具 |
| 审计 | 开启 | 开启 | 开启 |

设计原则：

- 新增主题无需开发插件。
- 修改主题配置无需重新发布插件。
- 新增执行能力时升级插件及沙箱镜像。
- 第一版不开放主题自定义插件。
- 不支持从主题工作区动态安装业务插件。

### 3.2 插件与 Cordis 的关系

```text
DeepSeek Harness
└── Cordis
    ├── DSH 内置插件
    │   ├── Agent Loop
    │   ├── Tools
    │   ├── MCP
    │   └── ACP
    │
    └── Orbit 业务插件
        ├── orbit-guardrails
        ├── orbit-audit
        └── orbit-mcp
```

直接使用 DeepSeek Harness 原生扩展机制，无需引入 Claude Code Hook 兼容插件或额外的 Hook 执行服务。

---

## 4. 代码仓库与目录结构

Cordis 业务插件统一放在 Orbit 仓库维护。

```text
orbit/
├── backend/                        # Orbit 控制面
├── frontend/                       # Orbit 管理端
│
├── plugins/                        # DSH 原生业务插件
│   ├── package.json
│   ├── tsconfig.json
│   ├── bun.lock
│   │
│   ├── guardrails/
│   │   ├── src/
│   │   │   ├── index.ts
│   │   │   ├── input.ts
│   │   │   ├── output.ts
│   │   │   ├── relevance.ts
│   │   │   └── execution.ts
│   │   └── tests/
│   │
│   ├── audit/
│   │   ├── src/
│   │   │   ├── index.ts
│   │   │   ├── task.ts
│   │   │   └── audit.ts
│   │   └── tests/
│   │
│   ├── mcp/
│   │   ├── src/
│   │   │   ├── index.ts
│   │   │   └── exchange.ts
│   │   └── tests/
│   │
│   └── shared/
│       ├── config.ts
│       ├── context.ts
│       ├── storage.ts
│       └── types.ts
│
├── sandbox/                        # 沙箱镜像组装
│   ├── Dockerfile
│   └── presets/
│       └── orbit/
│           └── alwith-dsh-preset.json
│
└── docs/
```

### 仓库职责

| 仓库 | 维护范围 |
|---|---|
| `orbit` | Orbit 控制面、管理端、业务插件、沙箱镜像组装 |
| `dsh-agent` | DSH 通用运行时、ACP、插件加载机制、通用扩展能力 |
| `deepseek-harness` | DeepSeek Harness 原生框架 |

DSH Agent 保持业务通用性，Orbit 业务逻辑统一在 Orbit 仓库中维护。

---

## 5. 沙箱镜像与插件装载

### 5.1 镜像构建

```mermaid
flowchart TD
    A[DSH Agent 基础镜像] --> D[Orbit 沙箱镜像]
    B[Orbit Cordis 插件] --> D
    C[Orbit Preset] --> D
    D --> E[发布至镜像仓库]
    E --> F[AGS 创建沙箱]
```

沙箱镜像中预装全部 Orbit 插件。

### 5.2 沙箱内目录

建议采用以下目录结构。

```text
/opt/orbit/
├── plugins/
│   ├── guardrails/
│   ├── audit/
│   ├── mcp/
│   └── shared/
│
├── presets/
│   └── orbit/
│       └── alwith-dsh-preset.json
│
└── config/
    └── bootstrap.json
```

其中，`bootstrap.json` 为运行时配置的可选本地载体，也可以直接读取到内存。

插件代码及配置与用户工作区隔离，禁止 Agent 修改强制护栏插件、加载配置及主题策略。

### 5.3 插件注册

利用现有 DSH Agent 的自定义 Preset 能力。

```bash
ALWITH_DSH_PRESET=/opt/orbit/presets/orbit
```

Orbit Preset 继承当前 `minimal` 的基础能力，并注册三个业务插件。

启动时必须校验全部必需插件实际生效，防止通过配置关闭强制护栏。

---

## 6. 主题配置下发

### 6.1 配置快照

Orbit 创建沙箱时，获取当前主题的配置并生成不可变快照，统一写入 S3。

沿用 SuperOrbit 当前已有的 Bootstrap 机制。

```text
{sessionPrefix}/
└── generations/
    └── {generation}/
        └── bootstrap/
            └── {sha256}
```

配置范围包括：

| 配置 | 内容 |
|---|---|
| 主题资源 | Agent 定义、Skills、模板资源 |
| 模型配置 | 当前会话使用的模型 |
| 记忆配置 | 用户记忆及版本 |
| 输入护栏 | 输入限制规则 |
| 输出护栏 | 输出限制及阻断规则 |
| 相关性护栏 | 业务范围及判断策略 |
| 执行护栏 | 工具调用、执行限制 |
| MCP 配置 | 当前主题授权的 MCP 能力 |

### 6.2 环境变量注入

沿用当前已有的环境变量。

```bash
ORBIT_USER_ID
ORBIT_TOPIC_ID
ORBIT_SESSION_ID
ORBIT_SANDBOX_ID
ORBIT_GENERATION
ORBIT_INTERNAL_URL
ORBIT_SESSION_PREFIX
ORBIT_BOOTSTRAP_KEY
```

插件根据 `ORBIT_BOOTSTRAP_KEY` 读取对应的配置快照。

S3 访问权限由沙箱独立的存储授权机制提供。`ready` 返回的 AGS 续期 STS 仅用于更新沙箱超时时间。

### 6.3 配置生效规则

| 场景 | 处理方式 |
|---|---|
| 创建新沙箱 | 加载最新主题配置 |
| 复用未回收沙箱 | 沿用原配置 |
| 沙箱回收后重新创建 | 加载最新主题配置 |
| 管理员修改护栏 | 已运行沙箱保持原配置 |
| 管理员修改 MCP 配置 | 已运行沙箱保持原配置 |
| 配置读取失败 | 禁止进入 Ready 状态 |
| 必需插件注册失败 | 禁止进入 Ready 状态 |

第一版不提供策略热更新、周期性配置拉取或配置推送能力。

---

## 7. 沙箱启动完整流程

```mermaid
sequenceDiagram
    participant C as 客户端
    participant B as 业务服务
    participant O as Orbit
    participant S as S3
    participant A as AGS
    participant D as DSH Agent
    participant P as Cordis 插件

    C->>B: 新建或恢复会话
    B->>O: 申请沙箱
    O->>O: 校验权限及原沙箱状态

    alt 原沙箱仍在运行
        O->>O: 沿用已有额度及配置
    else 新建或原沙箱已回收
        O->>O: 校验并占用并发额度
        O->>O: 生成主题配置快照
        O->>S: 保存 Bootstrap
        O->>A: 创建沙箱并注入环境变量
        A->>D: 启动 DSH Agent
        D->>D: 加载 Orbit Preset
        D->>P: 注册三个 Cordis 插件
        P->>S: 读取主题配置快照
        P->>P: 校验配置并初始化 Hook
        P-->>D: 初始化成功
        D->>O: 沙箱侧调用 ready
        O-->>D: 返回一次性 STS
    end

    O->>A: 获取 TrafficToken
    O->>O: 签发一次性 Ticket
    O-->>B: WSS 地址、TrafficToken、Ticket
    B-->>C: 返回连接信息
```

沙箱内部由启动协调逻辑负责汇总 DSH、Gateway 和插件的就绪状态，统一调用 `ready`。

---

## 8. orbit-guardrails 护栏插件

### 8.1 原生 Hook 对应关系

| 能力 | DSH 原生扩展点 | 执行动作 |
|---|---|---|
| 输入护栏 | `agent/pre-step` | 允许或拒绝模型执行 |
| 业务相关性 | `agent/pre-step` | 判断是否符合业务范围 |
| 执行护栏 | `tools/pre-execute` | 检查工具及调用参数 |
| 强制工具限制 | `ctx.tools.guard()` | 强制拒绝违规调用 |
| 工具结果护栏 | `tools/post-execute` | 检查、替换或阻断工具结果 |
| 输出护栏 | ACP 发送前扩展点 | 审核后决定是否交付 |

### 8.2 输入护栏

```text
用户提交问题
    ↓
任务开始记录写入成功
    ↓
输入内容检查
    ↓
业务相关性判断
    ↓
允许执行 / 拒绝执行
```

护栏判断在沙箱内部完成。

需要模型参与判断的护栏，由插件根据主题配置调用相应模型。

强制护栏执行异常时，默认拒绝本次受控操作。

### 8.3 执行护栏

当模型准备调用工具时，DSH 触发工具执行前的原生 Hook。

```text
模型发起工具调用
    ↓
检查工具授权
    ↓
检查工具参数
    ↓
检查执行策略
    ↓
允许执行 / 拒绝执行
```

工具拒绝后，可以将拒绝原因返回模型，由模型决定后续处理。

文件系统及网络等底层限制仍由沙箱隔离机制配合保障。

### 8.4 输出护栏

当前 DeepSeek Harness 的 `agent/assistant-stream` 属于通知事件，`agent/turn-stopping` 触发时，部分内容可能已经发送至客户端。

因此，需要在 DSH Agent 的 ACP 消息发送前提供可阻断的通用扩展点。

```mermaid
flowchart TD
    A[模型生成内容] --> B{是否开启强制输出护栏}
    B -->|否| C[直接流式输出]
    B -->|是| D[缓冲完整回答]
    D --> E[执行输出护栏]
    E --> F{审核通过}
    F -->|是| G[交付回答]
    F -->|否| H[返回阻断提示]
    C --> I[客户端]
    G --> I
    H --> I
```

建议第一版采用以下方式。

| 策略 | 处理方式 |
|---|---|
| 未开启输出护栏 | 保持实时流式输出 |
| 仅审计 | 保持实时流式输出，记录审计结果 |
| 强制输出阻断 | 缓冲完整回答，审核通过后交付 |

强制阻断还需要覆盖客户端可见的历史消息及会话恢复路径，避免被拦截的内容通过历史查询重新暴露。

---

## 9. orbit-audit 审计插件

负责两个方面：

- 任务生命周期记录。
- 业务审计日志。

任务记录及审计范围沿用原架构约定。

### 9.1 任务开始

Gateway 生成 `taskId`，并将任务上下文传递给 DSH Agent。

DSH Agent 在任务正式执行前调用审计插件，写入任务开始记录。

```text
接收任务
    ↓
获取 taskId
    ↓
写入 S3 started.json
    ├── 成功 → 允许任务执行
    └── 失败 → 终止任务执行
```

同一任务只写入一次开始记录。

由于一次任务可能包含多个模型执行步骤，任务开始应在 ACP 任务准入阶段处理，避免每次 `agent/pre-step` 重复登记。

### 9.2 任务结束

监听实际任务结束事件，记录最终状态。

- 正常完成。
- 执行失败。
- 用户取消。
- 护栏阻断。

任务结束记录写入失败不影响结果交付，不设计补写机制。

### 9.3 审计日志

由插件监听 DSH 执行过程中的相关事件，直接写入 S3。

| 数据 | 写入失败处理 |
|---|---|
| 任务开始记录 | 终止任务执行 |
| 任务结束记录 | 不影响结果交付，不补写 |
| 护栏审计 | 不影响结果交付 |
| 工具调用审计 | 不影响结果交付 |
| MCP 调用审计 | 不影响结果交付 |
| 其他业务审计 | 不影响结果交付 |

DSH 原生会话历史独立使用 S3 持久化，审计插件无需重复维护完整会话历史。

---

## 10. orbit-mcp 插件

MCP 换票流程沿用原架构设计。

```mermaid
sequenceDiagram
    participant D as DSH Agent
    participant P as orbit-mcp
    participant O as Orbit
    participant S as S3
    participant B as 业务服务

    D->>P: 发起 MCP 工具调用
    P->>P: 检查主题 MCP 授权
    P->>O: 提交换票请求
    O->>O: 校验用户、主题、会话、沙箱及 generation
    O->>S: 校验任务开始及结束记录
    S-->>O: 返回任务状态
    O->>B: 提交核身结果及换票请求
    B->>B: 执行最终业务授权
    B-->>O: 签发业务临时令牌
    O-->>P: 返回业务临时令牌
    P->>B: 携带令牌调用业务能力
    B-->>P: 返回业务结果
    P-->>D: 返回工具执行结果
```

职责边界保持不变。

- 插件负责 MCP 换票接入。
- Orbit 负责核验沙箱、用户、会话和当前任务的绑定关系。
- 业务服务负责最终业务授权。
- 业务服务负责业务临时令牌签发及有效期管理。
- MCP 换票属于强制执行节点。

---

## 11. 插件与工作区的关系

插件代码、策略配置与持久化工作区分别管理。

| 数据 | 存储位置 | 沙箱回收后 |
|---|---|---|
| Cordis 插件代码 | 沙箱镜像 | 新镜像重新提供 |
| Orbit Preset | 沙箱镜像 | 新镜像重新提供 |
| 主题策略快照 | S3 | 保留原代次快照 |
| 插件运行时状态 | 沙箱内存 | 清除 |
| 用户工作区 | 独立持久化存储 | 保留 |
| 会话历史 | S3 | 保留 |
| 用户记忆 | 独立持久化存储 | 保留 |
| 任务记录 | S3 | 保留 |
| 审计数据 | S3 | 保留 |
| AGS 续期 STS | Gateway 内存 | 清除 |

`templates/` 的初始化、更新、恢复规则继续沿用原架构设计。

沙箱重建时，恢复原有用户工作区，同时加载最新主题策略及当前镜像中的插件。

---

## 12. 沙箱需要调用的 Orbit 内部接口

引入 Cordis 插件后，维持已有接口设计。

| 接口 | 调用方 | 用途 |
|---|---|---|
| `POST /internal/sandboxes/{id}/ready` | 沙箱启动协调逻辑 | 服务注册、领取 AGS 续期 STS |
| Ticket redeem 接口 | Gateway | 核销一次性连接 Ticket |
| MCP 换票接口 | `orbit-mcp` | MCP 核身及业务令牌换取 |

继续沿用此前确定的接口认证约定。

以下能力均无需新增 Orbit HTTP 接口。

- 护栏策略实时判断。
- 护栏策略周期性拉取。
- 任务开始上报。
- 任务结束上报。
- 审计日志上报。
- 周期性心跳。
- STS 续签。

---

## 13. 仍需落实的技术事项

以下事项属于具体实现层面的工作，建议在研发前进一步核实。

| 事项 | 负责范围 | 需要落实的内容 |
|---|---|---|
| 原生插件注册 | Orbit | 自定义 Preset、插件装载及依赖管理 |
| 插件强制启用 | Orbit / DSH Agent | 防止必需插件被禁用或绕过 |
| 输出护栏扩展点 | DSH Agent | ACP 消息发送前的阻断能力 |
| 任务上下文传递 | Gateway / DSH Agent | 将 taskId 贯穿任务及工具调用 |
| 任务生命周期 | DSH Agent / Orbit 插件 | 准确识别一次完整业务任务 |
| MCP 换票接入 | Orbit 插件 | 原生 MCP 调用链中的令牌注入方式 |
| S3 访问授权 | 沙箱基础设施 | 配置快照读取及任务、审计数据写入权限 |
| 插件隔离 | 沙箱基础设施 | 防止 Agent 修改插件及强制配置 |
| 原生会话历史 | DSH Agent | S3 持久化及恢复能力 |
| 版本兼容 | Orbit | 固定 DSH 依赖版本及插件兼容性测试 |

---

## 14. 最终设计决策汇总

| 设计项 | 决策 |
|---|---|
| 插件框架 | DeepSeek Harness 原生 Cordis |
| 开发语言 | TypeScript |
| 运行环境 | Bun |
| 代码仓库 | Orbit |
| 插件数量 | 第一版固定三个 |
| 插件发布方式 | 随沙箱镜像发布 |
| 插件注册方式 | DSH 自定义 Preset |
| 主题差异化 | 配置驱动 |
| 配置下发方式 | S3 不可变快照 + 环境变量 |
| 配置生效时机 | 沙箱创建时 |
| 配置热更新 | 不支持 |
| 主题自定义插件 | 第一版不支持 |
| 护栏执行位置 | 沙箱内部 |
| 强制护栏异常 | 拒绝受控操作 |
| 任务开始写入失败 | 终止任务 |
| 任务结束写入失败 | 不补写 |
| 审计写入失败 | 不影响结果交付 |
| MCP 换票 | 沿用原架构 |
| 工作区生命周期 | 沿用原架构 |
| Orbit 新增实时接口 | 无 |

---

**整体上，原《Orbit 新架构方案（第二版讨论稿）》的业务流程保持不变。本次补充主要明确了沙箱内部业务能力的技术实现方式，以及 Orbit 与 DSH Agent 之间的代码和职责边界。**

其中，原生插件机制已通过官方源码及本地依赖核实。三个业务插件、镜像集成及输出审核扩展仍属于待开发内容。