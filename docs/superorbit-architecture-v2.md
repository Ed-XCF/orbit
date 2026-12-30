# Orbit 新架构方案（第二版讨论稿）

## 一、架构定位

Orbit 是企业级 Agent 运行与管理平台，负责管理主题、用户、会话、沙箱、运行资源、权限、护栏策略及审计数据。

新架构保留原有概念体系和业务管理能力，重新划分控制面与执行面的职责。

| 组件 | 核心职责 |
|---|---|
| Orbit | 资源管理、会话管理、沙箱管理、并发控制、连接授权、MCP 核身、历史及审计查询 |
| AGS | 提供沙箱运行环境、网络入口鉴权、实例生命周期管理 |
| Gateway | WSS 通信、ACP 接入、连接管理、任务 ID 生成、沙箱续期 |
| DSH | 模型交互、任务执行、工具调用、原生会话管理 |
| DSH Hook | 护栏执行、任务记录、执行审计 |
| 企业业务系统 | 用户身份、业务权限、临时令牌签发、业务资源访问 |
| 客户端 | 实时交互、会话管理、历史展示 |

Orbit 退出实时消息链路。客户端通过 WSS + ACP 直连沙箱，沙箱独立完成任务执行及数据持久化。

---

## 二、整体系统架构

```mermaid
flowchart TB
    C["客户端<br/>浏览器 / 桌面端"]

    subgraph Business["企业业务系统"]
        B["业务后端"]
        I["企业身份服务"]
        M["业务 MCP 服务"]
    end

    subgraph Orbit["Orbit 控制面"]
        O1["主题与资源管理"]
        O2["会话与沙箱管理"]
        O3["连接授权与身份核验"]
        O4["护栏策略管理"]
        O5["历史与审计查询"]
        O6["并发控制与状态对账"]
    end

    subgraph AGS["腾讯云 AGS"]
        A["AGS 控制面"]
        P["AGS 流量入口"]

        subgraph Sandbox["沙箱实例"]
            G["Gateway"]
            D["DSH"]
            H["Hook"]
            T["Token Helper"]
            W["临时工作区"]
        end
    end

    PG[("PostgreSQL")]
    S3[("S3 对象存储")]

    C -->|HTTPS| B
    B -->|HTTP| Orbit

    C <-->|WSS + ACP<br/>TrafficToken| P
    P <--> G
    G <--> D
    D --> H
    D --> T
    D --> W

    G -->|ready / redeem| O3
    G -->|自主续期| A
    Orbit -->|创建、查询、销毁| A

    T -->|申请临时令牌| I
    I -->|verify| O3
    D -->|业务调用| M

    Orbit --> PG
    Orbit <--> S3
    H -->|任务记录、执行审计| S3
    D <-->|原生历史、聊天记录| S3
```

### 2.1 核心架构原则

1. **控制面与执行面分离**：Orbit 不参与实时消息转发及任务执行编排。
2. **一个会话对应一个有效沙箱**：沙箱可以回收和重新创建。
3. **沙箱自主运行**：完成初始化和连接授权后，可以独立执行普通任务。
4. **按沙箱控制并发**：任务执行状态不参与并发额度计算。
5. **沙箱自主续期**：Gateway 判断活跃度，AGS 负责超时回收。
6. **工作区临时化**：工作区随沙箱回收而丢弃。
7. **会话数据独立持久化**：原生历史、聊天记录、任务记录、记忆及审计使用 S3 保存。
8. **Orbit 接口免认证**：保留业务权限判断、资源归属检查及凭证核验。
9. **沿用原有 MCP 授权体系**：Orbit 核验运行上下文，企业业务系统完成最终授权。
10. **不引入周期性心跳**：通过 AGS 实例状态及必要的业务接口完成管理。

---

## 三、核心业务模型

### 3.1 概念定义

| 概念 | 定义 |
|---|---|
| 主题 Topic | 一组业务能力、资源配置及运行策略的管理边界 |
| 用户 User | 企业业务系统提供的稳定用户身份 |
| 会话 Session | 用户在某个主题下持续交互的上下文 |
| 沙箱 Sandbox | 会话对应的隔离执行实例 |
| 实例代次 Generation | 标识同一会话先后创建的不同沙箱实例 |
| 任务 Task | 用户发起的一次提问及其执行过程 |
| 请求 Request | 一次接口调用或业务请求 |
| 记忆 Memory | 同一主题、同一用户跨会话共享的信息 |
| 工作区 Workspace | 沙箱内供 Agent 读取、创建和修改文件的临时空间 |
| 初始文件 | 创建沙箱时投放至工作区的主题资源 |
| Skills | 主题配置的 Agent 能力 |
| MCP | Agent 可以调用的外部业务工具 |
| 护栏 Guardrail | 对输入、执行和输出行为的限制策略 |
| 审计 Audit | 对业务行为、执行过程和管理决策的追溯记录 |

保留原有任务概念，下文统一使用 `taskId` 表示由 Gateway 生成的任务编号。

### 3.2 核心关系

```mermaid
erDiagram
    TOPIC ||--o{ SESSION : contains
    USER ||--o{ SESSION : owns
    SESSION ||--o{ SANDBOX : creates
    SESSION ||--o{ TASK : contains
    SESSION ||--o{ MESSAGE : contains
    SANDBOX ||--o{ TASK : executes
    SANDBOX ||--|| WORKSPACE : owns
    TOPIC ||--o{ MEMORY : scopes
    USER ||--o{ MEMORY : owns
    TOPIC ||--o{ GUARDRAIL : configures
    TOPIC }o--o{ MCP : authorizes
    TOPIC ||--o{ SKILL : provides
    TOPIC ||--o{ INITIAL_FILE : provides
```

### 3.3 生命周期归属

| 生命周期 | 所属数据 |
|---|---|
| 主题 | Skills、MCP 配置、护栏策略、初始文件来源、引擎配置 |
| 主题 + 用户 | 用户记忆 |
| 会话 | 原生会话历史、聊天记录、任务记录 |
| 沙箱实例 | 工作区、运行进程、实例绑定、临时凭证 |
| 任务 | 输入、执行结果、任务状态、执行审计 |

关键约束：

- 一个会话归属于一个用户和一个主题。
- 一个会话同时最多拥有一个有效沙箱。
- 一个会话可以先后使用多个沙箱实例。
- 同一会话每次重新创建沙箱时增加 `generation`。
- 同一会话不支持多端同时连接。
- 沙箱回收不影响会话历史、记忆、任务记录及审计。
- 沙箱回收会丢弃整个工作区。

---

## 四、核心业务流程

### 4.1 新建会话与申请沙箱

```mermaid
sequenceDiagram
    participant C as 客户端
    participant B as 业务后端
    participant O as Orbit
    participant A as AGS 控制面
    participant P as AGS 流量入口
    participant G as 沙箱 Gateway
    participant D as DSH

    rect rgb(240,246,255)
        Note over C,D: 第一阶段：申请沙箱
        C->>B: 新建会话
        B->>O: 提交用户及主题信息
        O->>O: 校验业务权限
        O->>O: 创建会话、校验并占用并发额度
        O->>O: 分配 sandboxId 和 generation
        O->>A: 创建沙箱，注入配置，Timeout=15m
        A-->>O: 返回 InstanceId
        O->>O: 建立实例绑定
    end

    rect rgb(240,253,244)
        Note over C,D: 第二阶段：沙箱初始化
        A->>G: 启动沙箱
        G->>G: 加载资源、准备工作区
        G->>D: 启动 DSH
        G->>O: ready
        O->>O: STARTING → RUNNING
        O-->>G: 返回 2 小时 STS
    end

    rect rgb(255,248,235)
        Note over C,D: 第三阶段：获取连接凭证
        O->>A: AcquireSandboxInstanceToken
        A-->>O: 返回 TrafficToken
        O->>O: 签发一次性 Ticket
        O-->>B: sessionId、WSS 地址、TrafficToken、Ticket
        B-->>C: 返回连接信息
    end

    rect rgb(248,242,255)
        Note over C,D: 第四阶段：建立连接
        C->>P: WSS 握手，携带 TrafficToken
        P->>P: 校验 TrafficToken
        P->>G: 转发 WebSocket 连接
        G-->>C: WSS 连接建立
        C->>G: 提交 Ticket
        G->>O: redeem 核销 Ticket
        O->>O: 校验绑定、权限及有效期
        O-->>G: 返回绑定身份
        G-->>C: 业务连接认证成功
        C<<->>G: ACP 实时交互
    end
```

Orbit 创建沙箱时负责准备以下信息：

| 分类 | 内容 |
|---|---|
| 身份上下文 | userId、topicId、sessionId、sandboxId、generation |
| 引擎配置 | DSH、模型及相关运行参数 |
| 主题资源 | Skills、MCP、Token Helper |
| 护栏配置 | 各阶段护栏规则及版本 |
| 初始文件 | 上传资源或 Git 来源配置 |
| 用户记忆 | 当前最新发布版本 |
| 存储配置 | 历史、聊天记录、任务记录、审计的存储路径及访问能力 |
| Orbit 地址 | ready、redeem 等内部接口地址 |

不再注入实例级 JWT。

### 4.2 已有会话申请连接

用户使用已有 `sessionId` 申请连接时，Orbit 根据沙箱实际状态决定复用还是重建。

```mermaid
flowchart TD
    A["使用 sessionId 申请连接"] --> B["校验用户、主题及会话归属"]
    B --> C{"存在沙箱绑定？"}

    C -->|否| G["校验并占用并发额度"]
    C -->|是| D["查询 AGS 实际状态"]

    D --> E{"沙箱状态"}
    E -->|运行中| F["复用现有沙箱"]
    E -->|启动中| J["等待原实例就绪"]
    E -->|已回收| H["关闭旧绑定并释放额度"]
    E -->|无法确认| X["暂缓申请，等待核实"]

    H --> G
    G --> I["创建新沙箱，增加 generation"]
    I --> K["恢复原生历史、加载记忆、重新投放初始文件"]
    K --> L["等待 ready"]

    F --> M["获取 TrafficToken 并签发 Ticket"]
    J --> M
    L --> M

    M --> N["客户端建立 WSS 连接"]
    N --> P["AGS 验证 TrafficToken"]
    P --> Q["Gateway 核销 Ticket"]
    Q --> R["ACP session/resume"]
```

| 场景 | 沙箱处理 | 并发额度 | 工作区 |
|---|---|---|---|
| 新建会话 | 创建新沙箱 | 校验并占用 | 初始化 |
| 已有会话，沙箱未回收 | 复用原沙箱 | 沿用 | 保留 |
| 已有会话，沙箱已回收 | 重新创建 | 校验并占用 | 重新初始化 |
| 沙箱正在创建 | 等待已有实例 | 不重复占用 | 等待初始化 |
| 实例状态未知 | 暂缓重建 | 保留原占用 | 暂不处理 |

### 4.3 任务执行

```mermaid
sequenceDiagram
    participant C as 客户端
    participant G as Gateway
    participant D as DSH
    participant H as Hook
    participant S as S3
    participant M as MCP

    C->>G: ACP 提交提问
    G->>G: 生成 taskId
    G->>D: 执行任务
    D->>H: 触发任务开始 Hook
    H->>S: 写入 started.json

    alt 开始记录写入失败
        H-->>D: 终止执行
        D-->>G: 执行失败
        G-->>C: 返回失败
    else 开始记录写入成功
        D->>H: 输入护栏及相关性判断

        alt 护栏拒绝
            H->>S: 写入拒绝审计
            D-->>G: 返回拒绝结果
            G-->>C: 交付拒绝结果
        else 护栏通过
            D->>D: 模型推理与任务执行
            D->>H: 执行护栏
            D->>M: 按需调用 MCP
            M-->>D: 返回业务结果
            D->>H: 输出护栏
            D-->>G: 输出结果
            G-->>C: ACP 返回消息
        end

        D->>S: 持久化原生历史及聊天记录
        H->>S: 写入 finished.json 及审计
    end
```

核心规则：

1. Gateway 生成任务 ID。
2. 用户提交的提问即形成任务，包括被输入护栏拦截的提问。
3. DSH 无需向 Orbit 登记任务或申请执行许可。
4. 任务开始记录必须写入 S3，写入失败终止执行。
5. 所有护栏在 DSH Hook 内执行。
6. 任务记录及执行审计直接写入 S3。
7. 任务结束记录写入失败不补写。
8. 普通审计写入失败不影响结果交付。
9. Orbit 不维护任务执行状态机，不订阅实时任务事件。

沙箱内部具体实现和 ACP 消息协议由 Gateway、DSH 负责人设计。

### 4.4 客户端断连及恢复

客户端断开连接后：

- 后台任务可以继续执行。
- Gateway 按业务活跃度独立续期。
- 原生会话历史及聊天记录继续持久化。
- 工作区在实例存活期间继续保留。
- 并发额度保持占用。
- 不需要向 Orbit 上报断连事件。

客户端重新进入会话时：

```mermaid
sequenceDiagram
    participant C as 客户端
    participant B as 业务后端
    participant O as Orbit
    participant S as S3
    participant G as 沙箱 Gateway

    C->>B: 打开已有会话
    B->>O: 分页查询聊天记录
    O->>S: 读取历史消息
    S-->>O: 返回历史消息
    O-->>B: 消息列表及游标
    B-->>C: 展示历史记录

    C->>B: 申请重新连接
    B->>O: 使用原 sessionId 申请连接
    O->>O: 复用或重新创建沙箱
    O-->>B: WSS 地址、TrafficToken、Ticket
    B-->>C: 返回连接信息

    C->>G: 经 AGS 入口建立 WSS 连接
    G->>O: redeem
    O-->>G: 核销成功
    C->>G: ACP session/resume
    G-->>C: 恢复当前会话
```

支持跨设备重新连接，不支持同一会话多端同时在线。

---

## 五、沙箱生命周期与并发控制

### 5.1 沙箱绑定关系

Orbit 为每次沙箱创建建立独立的实例记录。

| 字段 | 说明 |
|---|---|
| `sandboxId` | Orbit 分配的沙箱业务标识 |
| `instanceId` | AGS 分配的云实例标识 |
| `generation` | 当前会话的沙箱实例代次 |
| `topicId` | 所属主题 |
| `userId` | 所属用户 |
| `sessionId` | 所属会话 |
| `status` | 沙箱管理状态 |
| `configVersion` | 创建时绑定的配置版本 |
| `createdAt` | 创建时间 |
| `readyAt` | 服务就绪时间 |
| `stsExpiresAt` | STS 到期时间 |
| `stoppedAt` | 确认回收时间 |

示例：

| sessionId | sandboxId | generation | 状态 |
|---|---|---:|---|
| session_001 | sandbox_A | 1 | STOPPED |
| session_001 | sandbox_B | 2 | STOPPED |
| session_001 | sandbox_C | 3 | RUNNING |

历史实例记录保留用于审计和追溯，只有当前有效实例可以获得新的连接授权。

### 5.2 沙箱状态

```mermaid
stateDiagram-v2
    [*] --> STARTING: 申请并占用额度
    STARTING --> RUNNING: ready 成功
    STARTING --> FAILED: 确认创建失败
    RUNNING --> STOPPING: 主动销毁
    RUNNING --> STOPPED: 确认自动回收
    RUNNING --> UNKNOWN: 无法确认实例状态
    UNKNOWN --> RUNNING: 确认存活
    UNKNOWN --> STOPPED: 确认已回收
    STOPPING --> STOPPED: 确认销毁
    STOPPING --> UNKNOWN: 销毁结果未知
    STOPPED --> [*]
    FAILED --> [*]
```

| 状态 | 含义 | 占用并发额度 |
|---|---|---|
| STARTING | 正在创建或初始化 | 是 |
| RUNNING | 实例已就绪 | 是 |
| STOPPING | 正在销毁 | 是 |
| UNKNOWN | 实例状态待确认 | 是 |
| STOPPED | 已确认回收 | 否 |
| FAILED | 已确认创建失败且无存活实例 | 否 |

### 5.3 并发控制

**以沙箱实例为并发额度的计量单位。**

| 业务事件 | 并发额度变化 |
|---|---|
| 创建新沙箱 | +1 |
| 已回收沙箱重新创建 | +1 |
| 复用已有沙箱 | 不变 |
| 任务开始 | 不变 |
| 任务结束 | 不变 |
| 客户端连接、断连 | 不变 |
| 跨设备重连 | 不变 |
| 沙箱空闲 | 不变 |
| 确认沙箱已回收 | -1 |

接受空闲沙箱占用并发额度造成的资源利用率损失。

沿用原有并发配置维度，调整额度占用和释放时机。

### 5.4 沙箱自主续期及空闲回收

```mermaid
sequenceDiagram
    participant O as Orbit
    participant G as Gateway
    participant A as AGS

    O->>A: 创建实例，Timeout=15m
    G->>O: ready
    O-->>G: 下发 2 小时 STS

    loop 有效业务消息或后台任务执行中
        G->>A: UpdateSandboxInstance，Timeout=15m
        A-->>G: 更新成功
    end

    Note over G,A: 无有效交互且无后台任务
    A->>A: Timeout 到期，自动回收

    O->>A: 路由前查询或定期巡检
    A-->>O: 实例已停止
    O->>O: 关闭实例绑定并释放额度
```

MVP 参数：

| 参数 | 设计值 |
|---|---|
| 初始 Timeout | 15 分钟 |
| 空闲回收时间 | 15 分钟 |
| 续期节流 | 60 秒 |
| STS 有效期 | 2 小时 |
| STS 获取 | ready 时一次性领取 |
| STS 存储 | Gateway 内存 |
| STS 刷新 | 不支持 |
| WS Ping/Pong | 不作为有效业务交互 |
| 周期性心跳 | 不需要 |
| Orbit 巡检间隔 | 15 分钟 |

正常情况下，STS 到期后 Gateway 无法继续续期，实例在剩余 Timeout 消耗完毕后由 AGS 回收。

预期最长运行时间约为 2 小时 15 分钟，严格上限仍需验证 AGS 平台行为及 STS 权限约束。

### 5.5 状态对账

| 触发时机 | 对账范围 | 目的 |
|---|---|---|
| 已有会话重新申请连接 | 当前会话关联实例 | 判断实例能否复用 |
| 并发额度不足 | 当前额度范围的实例 | 释放已回收实例占用的额度 |
| 每 15 分钟异步巡检 | 存量运行实例 | 清理幽灵运行态记录 |

AGS 负责提供实例真实状态，Orbit 维护业务绑定和管理状态。

AGS 查询失败时不得直接认定实例已经销毁。

---

## 六、接口认证与连接授权

### 6.1 Orbit 接口统一免认证

Orbit 所有 HTTP 接口均不进行调用方认证，包括：

- 业务系统接入接口。
- 管理后台接口。
- 沙箱内部接口。
- MCP 核验接口。

取消原有及上一版方案中的以下设计：

- 实例级 JWT。
- 业务后端服务认证。
- 企业身份服务认证。
- Orbit 接口层认证中间件。

保留业务用户识别、权限判断、资源归属检查和业务凭证核验。

该方案依赖部署环境提供可信访问边界。尤其需要限制管理接口和 STS 下发接口的网络可达范围。

### 6.2 凭证体系

| 凭证 | 签发方 | 使用方 | 用途 | 有效期 |
|---|---|---|---|---|
| TrafficToken | AGS | 客户端 | 沙箱流量入口鉴权 | AGS 管理 |
| Ticket | Orbit | 客户端 | 业务连接授权 | 建议 60 秒，一次性 |
| STS | 云身份服务，经 Orbit 下发 | Gateway | 更新实例 Timeout | 2 小时 |
| 业务临时令牌 | 企业身份服务 | MCP 客户端 | 访问业务 MCP | 业务系统决定 |

### 6.3 客户端两层连接鉴权

```text
客户端
   │
   │ WSS 握手，携带 TrafficToken
   ▼
AGS 流量入口
   │
   │ 校验实例端口访问权限
   ▼
Gateway
   │
   │ 提交一次性 Ticket
   │
   ├──────────────► Orbit /redeem
   │                     │
   │               校验并核销 Ticket
   │                     │
   │◄────────────────────┘
   ▼
ACP 会话交互
```

Orbit 签发 Ticket 时绑定：

```text
userId
topicId
sessionId
sandboxId
generation
expiresAt
```

核销时检查：

- Ticket 是否存在。
- 是否已使用。
- 是否在有效期内。
- 业务绑定是否一致。
- 沙箱实例及 generation 是否有效。
- 用户是否仍有使用权限。

核销成功后立即失效。

Orbit 仅向客户端交付 TrafficToken，不下发 AGS 管控端口使用的 Token。

浏览器携带 TrafficToken 的具体方式需要通过自定义 WSS 端口联调确认。

### 6.4 撤权及配置变更

| 操作 | 对已有沙箱的影响 |
|---|---|
| 修改护栏策略 | 继续使用创建时版本 |
| 修改 MCP 配置 | 继续使用创建时版本 |
| 修改 Skills | 继续使用创建时版本 |
| 修改初始文件 | 下次创建或重建时按配置加载 |
| 发布新的用户记忆 | 下次创建或重建时加载 |
| 撤销用户使用权限 | 拒绝新连接、Ticket 核销及 MCP 换票 |
| 用户撤权后的已有连接 | 不主动断开 |
| 用户撤权后的已有沙箱 | 等待自然回收 |
| 管理员主动销毁实例 | Orbit 直接调用 AGS |

---

## 七、Orbit 与沙箱的接口契约

**MVP 阶段，沙箱只需要调用 Orbit 的两个内部接口。**

### 7.1 接口清单

| 方法 | 接口 | 调用方 | 用途 |
|---|---|---|---|
| POST | `/internal/sandboxes/{id}/ready` | Gateway | 注册就绪状态，领取 STS |
| POST | `/internal/sandboxes/{id}/redeem` | Gateway | 核销连接 Ticket |
| POST | `/internal/verify` | 企业身份服务 | 核验 MCP 换票条件 |

以上接口均免调用方认证。

### 7.2 ready

```http
POST /internal/sandboxes/{sandboxId}/ready
```

请求示意：

```json
{
  "generation": 3
}
```

Orbit 处理：

1. 查询沙箱绑定。
2. 校验实例代次及状态。
3. 签发续期使用的临时凭证。
4. 更新实例为 `RUNNING`。
5. 返回 STS。

响应示意：

```json
{
  "sandboxId": "sandbox_003",
  "generation": 3,
  "status": "RUNNING",
  "sts": {
    "tmpSecretId": "<temporary-secret-id>",
    "tmpSecretKey": "<temporary-secret-key>",
    "token": "<security-token>",
    "expiredAt": "2026-12-30T11:00:00+08:00"
  }
}
```

重复调用不得延长首次确定的 STS 有效期。

### 7.3 redeem

```http
POST /internal/sandboxes/{sandboxId}/redeem
```

请求：

```json
{
  "ticket": "<one-time-ticket>"
}
```

响应：

```json
{
  "userId": "user_001",
  "topicId": "topic_001",
  "sessionId": "session_001",
  "sandboxId": "sandbox_003",
  "generation": 3
}
```

Orbit 原子完成 Ticket 校验和消费。

### 7.4 不需要提供的接口

MVP 不提供以下沙箱回调接口：

- 周期性心跳。
- 任务开始登记。
- 任务结束上报。
- 任务异常上报。
- 实时消息转发。
- 运行时护栏检查。
- 历史文件上传。
- 工作区同步。
- 任务结束记录补写。
- STS 刷新。

### 7.5 V2 扩展

当未来需要支持超过 2 小时的沙箱运行时间时，按需新增：

```http
POST /internal/sandboxes/{sandboxId}/renew
```

Orbit 根据实例状态、撤权情况和累计运行时间决定是否继续下发 STS。

---

## 八、MCP 管理与换票

### 8.1 配置管理

沿用原架构：

- MCP 服务全局注册。
- 主题配置允许使用的 MCP 及工具。
- MCP 服务关联 Token Helper。
- Orbit 管理配置和授权关系。
- 创建沙箱时下发配置。
- DSH 直接调用企业 MCP。

### 8.2 换票流程

```mermaid
sequenceDiagram
    participant D as DSH
    participant T as Token Helper
    participant I as 企业身份服务
    participant O as Orbit
    participant S as S3
    participant M as 业务 MCP

    D->>T: 获取目标 MCP 凭证
    T->>I: 提交换票声明
    I->>O: POST /internal/verify
    O->>O: 校验用户、主题、会话和沙箱绑定
    O->>S: 查询任务开始及结束记录
    S-->>O: 返回查询结果
    O->>O: 校验实例代次及 MCP 授权
    O-->>I: 返回核验结果

    alt 核验通过
        I->>I: 执行业务权限校验
        I-->>T: 签发业务临时令牌
        T-->>D: 返回认证信息
        D->>M: 直接发起业务调用
        M-->>D: 返回业务数据
    else 核验失败
        I-->>T: 拒绝签发
    end
```

换票声明示意：

```json
{
  "topicId": "topic_001",
  "userId": "user_001",
  "sessionId": "session_001",
  "sandboxId": "sandbox_003",
  "generation": 3,
  "taskId": "task_001",
  "audience": "sales-mcp"
}
```

### 8.3 Orbit 核验规则

1. 用户当前仍具有使用权限。
2. 沙箱属于当前有效绑定。
3. 用户、主题、会话、沙箱及 generation 相互匹配。
4. 目标 MCP 属于当前实例获得的授权范围。
5. S3 中存在对应任务的开始记录。
6. S3 中不存在对应任务的结束记录。
7. 无法完成核验时拒绝换票。

| 开始记录 | 结束记录 | 实例有效 | 任务记录核验 |
|---|---|---|---|
| 不存在 | 不存在 | 是 | 拒绝 |
| 存在 | 不存在 | 是 | 通过该项检查 |
| 存在 | 存在 | 是 | 拒绝 |
| 存在 | 不存在 | 否 | 拒绝 |
| 查询异常 | — | — | 拒绝 |

**已知限制：** 任务结束记录写入失败且不补写时，Orbit 无法仅凭 S3 严格证明任务仍在运行。该情况下可能存在旧任务继续满足核验条件的时间窗口。

最终业务权限及业务临时令牌有效性由企业业务系统负责，Orbit 不额外管理已签发的业务令牌。

---

## 九、护栏策略管理

Orbit 继续提供完整的护栏配置管理能力，运行时执行全部下沉至 DSH Hook。

| 能力 | Orbit | DSH Hook |
|---|---|---|
| 护栏配置 | 管理 | — |
| 策略版本 | 管理 | 使用 |
| 策略下发 | 创建沙箱时下发 | 加载 |
| 输入检查 | — | 执行 |
| 提问相关性判断 | — | 执行 |
| 执行检查 | — | 执行 |
| 输出检查 | — | 执行 |
| 护栏执行审计 | 查询 | 写入 S3 |

规则：

- Hook 属于强制执行节点。
- 护栏策略随沙箱初始化下发。
- 运行中的沙箱保持创建时的策略版本。
- 被输入护栏拦截的提问也属于任务。
- 护栏执行结果进入任务记录及审计。
- Orbit 不参与输入判断、模型调用、执行判断和输出过滤。

---

## 十、工作区与初始文件

### 10.1 工作区生命周期

**完全沿用原架构，工作区属于沙箱实例。**

```mermaid
flowchart LR
    A["创建沙箱 A"] --> B["初始化工作区"]
    B --> C["执行任务<br/>创建、修改、删除文件"]
    C --> D{"沙箱是否回收？"}
    D -->|否| E["保留工作区"]
    E --> C
    D -->|是| F["丢弃整个工作区"]
    F --> G["创建沙箱 B"]
    G --> H["重新投放初始文件"]
```

### 10.2 沙箱逻辑目录

```text
sandbox/
├── skills/
│   └── {skillName}/
│       ├── SKILL.md
│       └── scripts/
├── mcp/
│   ├── config.json
│   ├── helpers/
│   └── servers/
├── memory/
│   └── MEMORY.md
├── sessions/
│   └── {sessionId}/
└── worktrees/
    └── {sessionId}/
        ├── templates/
        │   └── 销售报表模板.xlsx
        ├── 销售分析报告.xlsx
        ├── analysis.py
        └── sales.csv
```

`worktrees/{sessionId}/` 是会话当前实例的工作区，`templates/` 是初始文件投放目录，两者均不持久化。

执行护栏允许时，Agent 可以修改、删除其中的文件，也可以创建新的文件。

### 10.3 初始文件来源

继续支持两种来源，二选一，也允许不配置。

| 来源 | 主题资源保存内容 | 创建及重建时处理 |
|---|---|---|
| 本地上传 | 上传文件及相对目录结构 | 从绑定版本复制至 `templates/` |
| Git 仓库 | HTTPS 仓库地址及分支 | 浅克隆指定分支最新提交，移除 `.git` 后投放 |

沿用原有 Git 初始化规则：

- 仅允许匿名读取的 HTTPS 仓库。
- 默认分支为 `main`。
- 保留仓库内原始相对路径。
- 不额外嵌套仓库名称目录。
- 初始化失败时停止沙箱初始化。
- 主题回滚恢复仓库地址和分支配置，不锁定 Git 提交。

### 10.4 文件生命周期对照

| 文件类型 | 复用原沙箱 | 沙箱回收后重建 |
|---|---|---|
| 上传的初始文件 | 保留当前副本 | 从资源版本重新复制 |
| Git 初始文件 | 保留当前副本 | 拉取最新提交 |
| 修改过的初始文件 | 保留修改 | 修改丢失 |
| 删除的初始文件 | 保持删除 | 重新初始化 |
| 工作区新增文件 | 保留 | 丢失 |
| `templates/` 下新增文件 | 保留 | 丢失 |
| DSH 原生历史 | 保留 | 从 S3 恢复 |
| 用户记忆 | 沿用已加载版本 | 加载最新发布版本 |

### 10.5 文件交付边界

继续沿用原架构。

- Orbit 不扫描工作区文件。
- Orbit 不上传工作区文件。
- Orbit 不提供工作区文件列表及下载接口。
- 工作区文件不进入原生会话历史的持久化范围。
- 如需长期保存、导出或下载报表，由业务系统或业务 MCP 负责。

**不引入工作区持久化存储，不需要 AgentCFS。**

---

## 十一、数据存储架构

### 11.1 数据职责划分

```mermaid
flowchart TB
    O["Orbit"]
    D["DSH / Hook"]

    subgraph DB["PostgreSQL"]
        P1["用户与主题"]
        P2["资源与策略配置"]
        P3["会话元数据"]
        P4["沙箱实例及绑定"]
        P5["并发额度"]
        P6["Ticket"]
    end

    subgraph OSS["S3 对象存储"]
        S1["主题资源"]
        S2["用户记忆"]
        S3["DSH 原生历史"]
        S4["聊天记录"]
        S5["任务记录"]
        S6["执行审计"]
        S7["控制面审计"]
    end

    subgraph TMP["沙箱临时存储"]
        W["工作区及初始文件副本"]
    end

    O --> DB
    O <--> OSS
    D <--> OSS
    D --> TMP
```

| 数据 | 保存位置 | 主要写入方 |
|---|---|---|
| 用户、主题及资源配置 | PostgreSQL | Orbit |
| 会话元数据 | PostgreSQL | Orbit |
| 沙箱绑定与状态 | PostgreSQL | Orbit |
| 并发额度 | PostgreSQL | Orbit |
| Ticket | PostgreSQL，建议沿用现有基础设施 | Orbit |
| 主题资源文件 | S3 | Orbit |
| 用户记忆 | S3 | Orbit 记忆处理模块 |
| 原生会话历史 | S3 | DSH |
| 聊天记录 | S3 | 沙箱侧 |
| 任务记录 | S3 | DSH Hook |
| 执行审计 | S3 | DSH Hook |
| 控制面审计 | S3 | Orbit |
| 工作区文件 | 沙箱本地临时存储 | DSH |

### 11.2 S3 目录组织建议

```text
orbit/
├── topics/
│   └── {topicId}/
│       ├── resources/
│       │   └── {version}/
│       │       ├── skills/
│       │       ├── mcp/
│       │       ├── guardrails/
│       │       └── templates/
│       │
│       └── users/
│           └── {userId}/
│               ├── memory/
│               │   └── {version}/
│               │
│               └── sessions/
│                   └── {sessionId}/
│                       ├── history/
│                       │   └── native/
│                       │
│                       ├── messages/
│                       │   ├── 000000000001.jsonl
│                       │   ├── 000000000002.jsonl
│                       │   └── ...
│                       │
│                       └── generations/
│                           └── {generation}/
│                               └── tasks/
│                                   └── {taskId}/
│                                       ├── started.json
│                                       ├── finished.json
│                                       └── audit/
│                                           └── ...
│
└── audit/
    └── control/
        └── ...
```

说明：

- `resources/templates/` 保存管理员上传的初始资源原件。
- Agent 使用的是沙箱内的临时副本。
- 原生会话历史和聊天记录按会话保存，跨实例延续。
- 任务记录按实例代次隔离，避免新旧沙箱任务混淆。
- 不建立持久化 `workspace/` 目录。

具体对象结构、命名和分页方式属于后续详细设计。

### 11.3 数据访问边界

建议按组件分离存储访问权限。

| 组件 | 访问范围 |
|---|---|
| Orbit | 控制面资源及业务范围内的历史、任务、审计 |
| DSH | 当前会话原生历史及必要的运行资源 |
| DSH Hook | 当前实例代次的任务及执行审计目录 |
| Agent 工具 | 当前沙箱内由护栏授权的文件目录 |
| Gateway | 续期所需的 AGS 权限及必要的连接资源 |

任务开始与结束记录应防止普通 Agent 工具自行创建、覆盖及删除。

---

## 十二、任务记录与执行审计

### 12.1 任务记录

每个任务独立存储。

```text
tasks/{taskId}/
├── started.json
├── finished.json
└── audit/
```

任务开始记录示意：

```json
{
  "taskId": "task_001",
  "topicId": "topic_001",
  "userId": "user_001",
  "sessionId": "session_001",
  "sandboxId": "sandbox_003",
  "generation": 3,
  "startedAt": "2026-12-30T09:02:00+08:00"
}
```

任务结束记录示意：

```json
{
  "taskId": "task_001",
  "status": "COMPLETED",
  "deliveryStatus": "DELIVERED",
  "finishedAt": "2026-12-30T09:15:00+08:00"
}
```

保留原架构中执行结果与交付结果分离的概念。任务执行成功时，输出仍有可能被护栏拦截。交付状态只记录沙箱实际能够确认的结果。

### 12.2 写入失败策略

| 记录 | 写入失败处理 |
|---|---|
| 任务开始记录 | 终止任务执行 |
| 任务结束记录 | 不补写，不阻断结果交付 |
| 任务异常记录 | 不补写，不阻断异常处理 |
| 普通执行审计 | 不影响结果交付 |

不引入任务结束补写队列、补偿接口、定时扫描和任务状态心跳。

对于缺少结束记录的任务，查询结果可以显示「未收到结束记录」，避免简单推断其仍在执行。

### 12.3 审计范围

沿用原有业务审计范围，根据事件发生位置调整写入主体。

| 审计内容 | 写入方 |
|---|---|
| 主题、资源配置及变更 | Orbit |
| 用户及权限管理 | Orbit |
| 并发额度管理 | Orbit |
| 沙箱创建、复用、恢复、回收 | Orbit |
| Ticket 签发及核销 | Orbit |
| MCP 身份核验请求及结果 | Orbit |
| 任务开始、结束、取消及异常 | DSH Hook |
| 输入护栏及提问相关性 | DSH Hook |
| 执行护栏 | DSH Hook |
| 输出护栏 | DSH Hook |
| MCP 工具授权及执行报告 | DSH Hook |
| 输出交付结果 | 沙箱侧 |
| 用户记忆发布 | Orbit |
| 异常管理及人工处置 | Orbit |

Orbit 提供统一查询能力。

---

## 十三、会话历史与记忆

### 13.1 三类数据的区别

| 数据 | 用途 | 使用方 |
|---|---|---|
| DSH 原生历史 | 恢复模型及 Agent 执行上下文 | DSH |
| 聊天记录 | 展示用户提问、助手回复及允许展示的业务消息 | 客户端 |
| 用户记忆 | 跨会话保留用户偏好、业务背景及工作习惯 | 同一主题下的 DSH |

### 13.2 原生会话恢复

取消原架构中的历史增量上传、快照清单生成及快照提交机制。

```mermaid
flowchart LR
    A["DSH 执行任务"] --> B["直接持久化原生历史至 S3"]
    B --> C["沙箱回收"]
    C --> D["新建沙箱"]
    D --> E["加载原会话历史"]
    E --> F["ACP session/resume"]
```

恢复规则：

- 保留 Orbit 会话与 DSH 原生会话的对应关系。
- 保持原生历史所需的引擎、模型和目录配置兼容。
- 已有历史恢复失败时，不静默创建新会话。
- 不恢复旧沙箱绑定、凭证及工作文件。
- 不自动重复执行结果未知的业务操作。

### 13.3 聊天记录查询

```mermaid
sequenceDiagram
    participant C as 客户端
    participant B as 业务后端
    participant O as Orbit
    participant S as S3

    C->>B: 查询会话历史
    B->>O: sessionId、cursor、limit
    O->>O: 校验用户权限及会话归属
    O->>S: 分页读取聊天记录
    S-->>O: 返回消息数据
    O-->>B: 消息列表、下一页游标
    B-->>C: 展示历史记录
```

历史查询独立于沙箱生命周期。用户仅查看历史时，无需申请沙箱或占用并发额度。

### 13.4 用户记忆

沿用原有用户记忆规则：

- 按 `topicId + userId` 隔离。
- 同一用户在同一主题下跨会话共享。
- 独立版本发布。
- 创建和重建沙箱时加载最新发布版本。
- 已运行沙箱保持当前记忆版本。
- 记忆文件只读。
- 凭证及禁止留存的敏感信息不得进入记忆。

建议将原有依赖数据库任务完成事件的记忆提取流程调整为基于 S3 任务完成记录的异步处理。

---

## 十四、Orbit 对外接口规划

以下为逻辑接口划分，具体路径在 API 详细设计阶段确定。

### 14.1 企业业务系统接口

| 方法 | 接口 | 用途 |
|---|---|---|
| POST | `/sessions` | 创建会话 |
| GET | `/sessions` | 查询会话列表 |
| GET | `/sessions/{id}` | 查询会话详情 |
| POST | `/sessions/{id}/connections` | 申请沙箱及连接凭证 |
| GET | `/sessions/{id}/messages` | 分页查询聊天记录 |
| GET | `/sessions/{id}/tasks` | 查询任务列表 |
| GET | `/tasks/{id}` | 查询任务详情 |
| GET | `/tasks/{id}/audit` | 查询任务审计 |
| POST | `/tasks/{id}/cancel` | 通过 Gateway 管理接口取消任务 |

创建会话及申请连接是否合并为一个接口，可以在 API 设计阶段确定。

连接申请响应示意：

```json
{
  "sessionId": "session_001",
  "sandboxId": "sandbox_003",
  "generation": 3,
  "wssUrl": "wss://example.invalid/acp",
  "trafficToken": "<traffic-token>",
  "ticket": "<one-time-ticket>",
  "ticketExpiresIn": 60
}
```

### 14.2 内部接口

| 方法 | 接口 | 调用方 | 阶段 |
|---|---|---|---|
| POST | `/internal/sandboxes/{id}/ready` | Gateway | MVP |
| POST | `/internal/sandboxes/{id}/redeem` | Gateway | MVP |
| POST | `/internal/verify` | 企业身份服务 | MVP |
| POST | `/internal/sandboxes/{id}/renew` | Gateway | V2 |

### 14.3 管理后台能力

继续保留原有管理功能，并适配新的生命周期和存储结构。

- 主题管理。
- 引擎及模型配置。
- 用户及权限管理。
- Skills 管理。
- MCP 服务及 Token Helper 管理。
- 初始文件管理。
- 护栏策略管理。
- 并发配置管理。
- 会话查询。
- 沙箱查询及强制回收。
- 任务查询。
- 审计查询。
- 用户记忆管理。

---

## 十五、异常处理原则

| 异常场景 | 处理方式 |
|---|---|
| 并发额度不足 | 对账存量实例，仍不足则拒绝申请 |
| 沙箱创建超时 | 核实 AGS 实际创建结果，避免重复创建 |
| 沙箱初始化失败 | 标记失败，销毁实例，确认后释放额度 |
| ready 响应丢失 | 支持幂等重试，不延长首次 STS 有效期 |
| AGS 查询失败 | 保留原绑定及额度，暂缓重建 |
| TrafficToken 无效 | AGS 拒绝连接 |
| Ticket 无效、过期或已核销 | Orbit 拒绝核销 |
| 客户端断连 | 任务继续执行 |
| 任务开始记录写入失败 | 终止任务 |
| 任务结束记录写入失败 | 不补写 |
| 普通审计写入失败 | 不阻断结果交付 |
| S3 任务核验异常 | 拒绝 MCP 换票 |
| 沙箱意外销毁 | 恢复已持久化历史，丢弃工作区 |
| 原生会话历史恢复失败 | 停止恢复，返回明确错误 |
| 业务操作结果未知 | 不自动重新执行 |
| 用户撤权 | 拒绝新连接及 MCP 换票，等待沙箱自然回收 |
| Orbit 短暂不可用 | 已连接沙箱可继续无需新增授权的任务 |

---

## 十六、现有系统改造范围

### 16.1 保留

| 模块 | 调整说明 |
|---|---|
| 用户及主题模型 | 保留 |
| 主题资源管理 | 保留 |
| Skills 管理 | 保留 |
| MCP 服务及授权配置 | 保留 |
| Token Helper 管理 | 保留 |
| 初始文件管理 | 完全沿用原有规则 |
| 工作区生命周期 | 完全沿用原有规则 |
| 护栏策略配置 | 保留 |
| 用户记忆 | 保留业务规则，调整数据来源 |
| 管理控制台 | 保留并适配 |

### 16.2 重构

| 模块 | 调整方向 |
|---|---|
| 会话管理 | 管理会话元数据及当前沙箱绑定 |
| 沙箱管理 | 增加 ready、generation、状态对账 |
| 并发控制 | 按沙箱实例占用额度 |
| MCP 核验 | 查询沙箱绑定及 S3 任务记录 |
| 任务管理 | 提供记录查询及管理操作 |
| 历史查询 | 从 S3 分页读取 |
| 审计管理 | 调整为 S3 存储及统一查询 |
| 记忆提取 | 适配 S3 任务及聊天记录 |
| 异常恢复 | 调整为实例对账及会话恢复 |

### 16.3 移除

- Orbit 接口调用方认证机制。
- Orbit 直接调用 DSH 执行用户提问。
- Orbit 实时消息转发。
- SSE 消息交付及续订。
- 任务排队、派发及执行 Worker。
- 任务执行租约及执行节点接管。
- Orbit 运行时护栏执行。
- 实时任务事件收集及重放。
- 历史增量上传。
- 快照生成、提交及恢复编排。
- PostgreSQL 任务执行状态机。
- 任务事件与审计记录的原有数据库写入链路。
- 以任务执行状态为依据的并发控制。

### 16.4 新增

- 沙箱连接申请。
- AGS TrafficToken 获取。
- 一次性 Ticket 签发及核销。
- 沙箱 ready 注册。
- STS 临时凭证下发。
- 沙箱 generation 管理。
- AGS 实例状态对账。
- 基于 S3 的任务核验。
- 基于 S3 的聊天历史及审计查询。

---

## 十七、技术验证及待确认事项

以下事项与已经确定的业务规则分开管理。

### 17.1 云平台及组件验证

| 编号 | 验证事项 | 优先级 |
|---|---|---|
| T01 | 浏览器能否通过自定义 WSS 地址携带 TrafficToken | P0 |
| T02 | STS 能否限制到单个实例及必要的更新权限 | P0 |
| T03 | AGS Timeout、自动续期行为、实际限频及最长运行时间 | P0 |
| T04 | DSH 原生历史能否直接使用 S3 并完成可靠恢复 | P0 |
| T05 | Hook 任务记录写入权限与 Agent 工具权限隔离 | P0 |
| T06 | Orbit 免认证接口的部署隔离，特别是 STS 下发接口 | P0 |
| T07 | 腾讯云国际站目标地域的 AGS 能力与可用性 | P0 |
| T08 | S3/COS 对象覆盖限制、分页及一致性 | P1 |

### 17.2 详细设计事项

| 编号 | 设计事项 |
|---|---|
| D01 | PostgreSQL 数据模型调整 |
| D02 | S3 对象路径、文件格式及命名规范 |
| D03 | 聊天记录分页游标及审计查询索引 |
| D04 | Ticket 原子核销及过期清理 |
| D05 | 沙箱创建幂等、ready 重试及异常对账 |
| D06 | S3 任务完成记录驱动的记忆提取 |
| D07 | Orbit 与 Gateway、DSH Hook 的接口及数据契约 |
| D08 | 原架构存量数据兼容及迁移范围 |

### 17.3 已知设计取舍

| 设计决策 | 接受的影响 |
|---|---|
| 按沙箱控制并发 | 空闲沙箱仍占用额度 |
| 无周期性心跳 | Orbit 无法实时掌握沙箱活跃状态 |
| STS 单次下发 | 沙箱持续运行时间受限 |
| 工作区随实例销毁 | 无法跨实例继续使用临时文件 |
| 创建时下发策略 | 配置修改不会立即影响已有实例 |
| 任务结束记录不补写 | 可能存在执行记录缺失 |
| 普通审计失败不阻断 | 审计数据可能不完整 |
| Orbit 接口免认证 | 依赖外部可信网络及访问隔离 |

其中，任务结束记录缺失对 MCP 当前任务核验准确性的影响，以及免认证接口的可信调用边界，仍需在正式实施前明确。

---

## 十八、本次方案调整总结

与第一版讨论稿相比，本轮进一步收敛了以下设计。

| 事项 | 第一版 | 当前方案 |
|---|---|---|
| 工作区 | 独立持久化 | 随沙箱销毁 |
| 工作区存储 | AgentCFS 等 | 沙箱临时存储 |
| 初始文件恢复 | 考虑重名冲突 | 完全沿用原架构 |
| 原生历史 | S3 直接持久化 | 保持 |
| 实例 JWT | 24 小时 | 取消 |
| Orbit 接口认证 | 部分接口认证 | 全部免认证 |
| 任务结束记录 | 考虑补写及补偿 | 不补写 |
| 沙箱回调接口 | ready、redeem | 保留两个 |
| 周期性心跳 | 取消 | 保持取消 |
| STS 刷新 | MVP 不支持 | 保持 |

最终，Orbit 的核心业务可以归纳为六个部分：

**主题与资源管理、会话管理、沙箱生命周期管理、连接授权、MCP 核身、历史与审计查询。**

沙箱承担所有实时交互及任务执行职责，S3 承担需要跨沙箱保留的运行数据存储，PostgreSQL 承担控制面业务关系及状态管理。

以上为当前会话内的第二版讨论稿，尚未修改仓库文档及代码。