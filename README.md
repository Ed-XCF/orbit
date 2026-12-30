# Orbit

Orbit 管理主题、用户权限、会话、沙箱、连接凭证与 MCP 身份核验。客户端经 AGS 直连 Gateway，实时通信使用 WSS 和 ACP。Orbit 通过 S3 提供历史和审计查询。

开发以 [新架构方案（第二版讨论稿）](docs/superorbit-architecture-v2.md) 为准。本文记录实现选择及联调约定。原有 [架构说明](docs/architecture.md) 和 `local/` 演示属于 `feat/blackbox`，依赖已移除的 Run、SSE 和本地引擎协议，不能用于本分支验收。

## 开发入口

后端采用 Java 25、Spring Boot、Spring Modulith、Spring Data JDBC 和 PostgreSQL。工程约束沿用团队通用规范 tech-okf。模块依赖在各自的 `package-info.java` 中声明，禁止循环依赖。共享技术件放在根包。控制台使用 React、TypeScript 和 Vite，优先复用 `admin/src/components/ui/` 组件和 Tailwind CSS 4。

| 模块 | 职责 |
|---|---|
| topic | 主题、发布版本、资源与用户记忆 |
| session | 会话归属、沙箱、容量、凭证及任务查询 |
| audit | 控制面审计与 Hook 审计查询 |
| sandbox | 云 API 与对象存储适配 |
| guardrail | 策略配置检查、MCP 目录、记忆敏感信息过滤 |

在仓库根目录构建。先构建控制台，Maven 会将静态资源打入 JAR。

```sh
npm --prefix admin ci
npm --prefix admin test
npm --prefix admin run build
cd backend
./mvnw clean verify
```

数据库集成测试使用有建 schema 权限的独立测试库。设置 `ORBIT_DATABASE_URL`（JDBC URL）、`ORBIT_DATABASE_USERNAME`、`ORBIT_DATABASE_PASSWORD` 后，在 backend 运行 `ORBIT_INTEGRATION=true ./mvnw clean verify`。测试在随机 schema 中加载 SQL，使用内存对象存储和模拟云服务。真实云服务另行联调。

## 部署与升级

已运行到 016 的环境在升级前执行 `sql/017_output_mode.sql`，旧版本默认采用强制审核。先部署生成资源清单的控制面，再为新实例启用插件镜像。已运行实例保留原有快照。

**Orbit HTTP 接口免调用方认证。** 必须先通过网络策略隔离业务、管理和内部接口。只允许可信业务服务提供 `X-User-Id`，限制沙箱对 ready 和 redeem 的访问，仅允许受信任的身份服务与沙箱换票插件访问 verify。前端用户不得直接访问 Orbit。用户标识与实例 ID 本身不能证明调用方身份。

1. 在空的专用 schema 上按编号顺序各执行一次 `sql/001` 至 `017` 的 SQL 文件。应用不会自动创建业务表。已有 012 的环境先停旧服务，确认旧实例已释放，备份数据库与对象存储，再顺序执行 013–017。请先在副本验证，旧执行表只作保留。升级不转换旧快照、Run、事件和审计记录，涉及存量历史的生产切换须先完成 D08 迁移决策。
2. 设置数据库三个环境变量及 `ORBIT_S3_ENDPOINT`、`ORBIT_S3_REGION`、`ORBIT_S3_BUCKET`、`ORBIT_S3_ACCESS_KEY`、`ORBIT_S3_SECRET_KEY`。按需设置 `ORBIT_S3_PATH_STYLE=true`。需要支持条件写、按键排序与 StartAfter 分页。
3. 设置 `ORBIT_SANDBOX_IMAGES`（逗号分隔的镜像列表）、`ORBIT_INTERNAL_URL`（Gateway 可访问的 Orbit 地址）和 `ORBIT_MODEL`（新会话默认模型）。引擎为 DSH。主题版本可指定模型，创建会话时固定，重建时沿用。模型留空时依赖平台保持默认值兼容。MCP 工具发现地址按需配置 `ORBIT_MCP_DISCOVERY_ENDPOINTS`。
4. 通过 `SPRING_PROFILES_ACTIVE=runtime` 启动 JAR。默认端口 8080，管理端 `/admin/`、健康检查 `/actuator/health`、OpenAPI `/api-docs`。保持 `application.template.yaml` 和 `application.yaml` 一致。

HTTP JSON 沿用 snake_case。查询参数见 OpenAPI。时间采用 UTC，审计精度为微秒。请求跟踪使用 `X-Request-ID`，异步执行传播并清理 MDC。错误使用 `{"detail":"…"}`，支持 zh、id、en。业务服务负责识别用户和授权。默认延续已有用户访问权限，管理员可通过 `POST /admin/access` 按主题和用户设置 `enabled`。撤权阻止新连接、核销和换票，已有沙箱自然到期。

## 联调流程

1. 通过控制台发布主题及资源。初始文件可上传，或配置可匿名浅克隆的 HTTPS Git 分支。启动时由沙箱初始化临时 `templates/`，热复用保留修改，重建时按当前版本重新投放。补充方案第 11 章要求工作区其余文件由平台按会话挂载持久卷保留。用户记忆按主题和用户独立发布，新实例读取最新版本。
2. 业务服务携带 `X-User-Id`，以 `{"topic_id":"finance"}` 调用 `POST /sessions`。用返回的 `session_id` 调用 `POST /sessions/{id}/connections`。202 时按 Retry-After 重试。200 返回 `wss_url`、`traffic_token`、`ticket` 和绑定信息。每次重连重新申请，历史查询无需启动沙箱。
3. 沙箱从 `ORBIT_BOOTSTRAP_KEY` 读取指定版本配置，从 `ORBIT_SESSION_PREFIX` 获取会话目录。DSH 维护 `history/native/` 与会话映射。沙箱侧的对象存储授权需要独立配置，必须阻止普通工具伪造任务及审计记录。
4. Gateway 以 `{"generation":1}` 调用 `POST /internal/sandboxes/{id}/ready`。AGS 校验 TrafficToken 后，Gateway 以 `{"ticket":"…"}` 调用同路径的 `redeem`，Ticket 有效 60 秒且仅能核销一次。Gateway 负责单连接、ACP 恢复、忙时续期及取消执行。
5. S3 根目录为 `topics/{topic}/users/{user}/sessions/{session}/`，以实际注入的前缀为准。聊天分片 `messages/000000000001.jsonl` 每行包含 `taskId,generation,role,content`，新分片附带 ACP `messageId`，HTTP 返回 `message_id`。任务目录 `generations/{generation}/tasks/{taskId}/` 的 `started.json` 与 `finished.json` 沿用方案第十二章的 camelCase 格式。开始写入失败须终止执行，结束缺失不补写。Hook 将审计事件写入 `audit/{eventId}.json`。管理端统一查询会扫描审计对象，大规模使用前需验证开销。
6. 身份服务向 `POST /internal/verify` 提交 `user_id,topic_id,session_id,sandbox_id,generation,task_id,audience`。Orbit 检查当前权限、绑定、实例创建时的 MCP 范围及 S3 记录。结束记录丢失会导致仍在当前代次内的旧任务可能通过校验。最终授权与短期令牌签发由业务服务完成。
7. 业务服务按 `GET /sessions/{id}/messages` 或 `/tasks` 查询，续页传 `cursor`。任务详情、审计和取消使用 `/tasks/{id}`、`/tasks/{id}/audit` 和 `POST /tasks/{id}/cancel`，同时传 `sessionId` 和 `generation` 查询参数。

## AGS 与 Gateway 接入

`runtime` 默认关闭云调用。启用前通过部署配置注入以下 Spring 属性，敏感值由密钥管理服务提供。Orbit 的内部接口没有调用方认证，需在可信网络内隔离管理、注册、核销和换票入口。

| Spring 属性 | 约定 |
|---|---|
| `orbit.ags.enabled` | 设为 `true` 启用 |
| `orbit.ags.region`、`orbit.ags.tool-id` | 已开通的地域及自定义沙箱工具 ID |
| `orbit.ags.secret-id`、`orbit.ags.secret-key` | Orbit 云 API 调用凭据，需有实例管理和指定角色的 AssumeRole 权限 |
| `orbit.ags.role-arn`、`orbit.ags.instance-resource` | 续期角色与已验证的 AGS 实例资源标识模板，后者包含 `{id}`，禁止通配符 |
| `orbit.ags.wss-url` | WSS 地址模板，用 `{id}` 代入实例 ID，指向 Gateway 业务端口 |
| `orbit.ags.cancel-url` | 可选私网 HTTPS 取消端点，含 `{id}`。Orbit 以 POST 发送 `{"taskId":"…"}`，以 2xx 确认受理 |

Orbit 以沙箱 ID 作为 [StartSandboxInstance](https://cloud.tencent.com/document/api/1814/124816) 的 ClientToken，设置 TOKEN 认证、15 分钟超时和 `ORBIT_CREATION_ID` 环境变量。启动结果不明时，按原始环境查找实例，无法确认则保留额度。连接只返回 [TrafficToken](https://cloud.tencent.com/document/api/1814/124818)。ready 通过 [AssumeRole](https://cloud.tencent.com/document/api/1312/48197) 申请 7200 秒凭证，策略只允许指定资源的 `ags:UpdateSandboxInstance`。

上线前需在目标国际站地域核对实例资源授权、可修改字段、超时行为、创建环境回读和浏览器 WSS 握手方式。管理端取消接口需与 Gateway 联调，并限制为 Orbit 可达。

### 恢复失败与人工处置

- 原生历史恢复失败时，Gateway 向 `POST /internal/sandboxes/{id}/ready` 提交 `{"generation":3,"failed":true,"reason":"HISTORY_RESTORE_FAILED"}`。Orbit 请求销毁该代实例。继续调用 `POST /sessions/{id}/connections` 会得到 HTTP 409 和响应头 `X-Orbit-Error: HISTORY_RESTORE_FAILED`。核查并修复历史数据、确认旧实例已回收后，显式调用一次 `POST /sessions/{id}/connections?retry=true`。后续轮询省略 `retry`，避免重复创建。恢复不会重放业务操作。
- `POST /admin/sandboxes/{id}/stop` 返回 202 表示已受理且仍占用额度，204 表示已确认结束。审计分别记录停机请求和实际回收。实例状态未知时会继续对账。
- 对创建已满 3 小时、状态为 `UNKNOWN` 且无实例 ID 的记录，管理员应先在 AGS 独立确认没有对应存活实例，并保留工单。通过受限管理网络调用 `POST /admin/sandboxes/{id}/confirm-absent`，提交 `{"confirmed":true,"reference":"review-1"}`。工单号仅允许 1 至 128 个英文字母、数字、下划线或连字符。Orbit 再次按创建标识查询，查询失败或发现实例时保留额度。查无匹配时依照人工确认标记失败，释放额度并记录工单号。相同工单重复请求返回 204，不重复处置。等待时长和查询空结果均不能单独证明云实例不存在。

### ready 幂等缓存

本地默认使用单进程内存。生产环境需配置共享的 `orbit.ags.ready-redis-uri`，用于在跨节点重试时返回原凭证。远程连接使用 `rediss://`，仅本机测试允许 `redis://127.0.0.1`。使用专用易失实例，关闭 RDB、AOF、备份和请求内容日志，禁止手工持久化。应用会读取 save 和 appendonly 选项。需限制网络和缓存权限。首次签发结果不明或凭证丢失时拒绝补签，防止延长有效期。缓存与数据库同时丢失无法提供跨故障的绝对一次性保证。

联调测试可设置 `ORBIT_TEST_READY_REDIS_URI` 指向专用临时 Redis，并开启 `ORBIT_INTEGRATION=true`。请勿使用已有业务缓存。

## DSH 原生插件与沙箱镜像

实现依据为[插件与护栏补充方案](docs/superorbit-dsh-plugins-and-guardrails.md)。在仓库根目录执行以下检查。构建需要本地 DSH 基础镜像，桥接测试默认读取相邻的 dsh-agent 仓库及其已安装依赖，版本固定在 `304c7a0`。可通过 `DSH_AGENT_DIR` 指定路径。

```sh
(cd plugins && bun install --frozen-lockfile && bun run typecheck && bun test)
sh sandbox/bridge/test.sh
docker build --platform linux/amd64 -f sandbox/Dockerfile -t orbit-superorbit:dev .
uv run --with boto3 python sandbox/smoke.py
```

镜像测试使用 Docker Desktop 的 `host.docker.internal`、临时 SeaweedFS 及离线模型。启动时从 bootstrap 的 `manifest` 核对技能、模板来源和内容摘要，缺失已发布资源时禁止就绪。构建时校验 DSH 源文件摘要并应用 `sandbox/bridge/dsh.patch`，通用接入层随镜像一同版本化。运行时复用宿主的 Cordis 和 DSH 依赖。镜像默认运行标准输入输出 ACP，`http` 参数供本地联调。

- Gateway 启动 DSH 并保持其进程与 ACP 通道跨客户端连接存活。等 stderr 输出 `ACP_READY` 且 Gateway 自身就绪后才调用 ready。启动失败或退出不得注册。恢复错误按上文上报。续期 STS 只保留在 Gateway。
- 单进程绑定一个 Orbit 会话。工作路径默认为 `/workspace`，由平台按会话挂载独立持久卷并赋予 bun 用户写权限。镜像负责首次启动时投放 `templates/`，Gateway 无需重复投放。首次 `session/new`，重连使用相同 cwd、sessionId 和 `session/resume`。每次 `session/prompt` 由 Gateway 设置 `_meta.taskId`，HTTP 测试入口使用顶层 `taskId`。支持文本提问。客户端断开时保留后台任务，显式取消使用 ACP cancel。
- 存储角色由沙箱平台通过 `S3_BUCKET`、`S3_ENDPOINT`、`S3_REGION`、`S3_ACCESS_KEY_ID`、`S3_SECRET_ACCESS_KEY` 和可选 `S3_SESSION_TOKEN` 独立注入。只读本代 bootstrap 与主题 skills、mcp、templates 对象，读写会话下的 `history/native/session.jsonl`、公开 messages 分片及本代 tasks，对 messages 允许列举。必须支持 If-None-Match 条件创建。原生历史包含私有上下文，仅向客户端回放已审核的公开分片。
- 保持镜像和配置只读，隔离工作区、凭据及私有历史。当前主题没有任意 Shell 授权，拒绝 Bash。文件编辑器按执行策略限制在工作区。技能正文来自已验证的 `SKILL.md`，附件通过 `orbit_skill_read` 按技能标识和相对路径只读访问。模型使用 DSH 原有 provider 配置。启用相关性时提供 `ORBIT_DECISION_URL`、`ORBIT_DECISION_MODEL`、`ORBIT_DECISION_TOKEN`。现有主题默认完整缓冲审核，快照可选 `policy.output_mode` 支持 `enforce`、`audit`、`off`。
- 配置 MCP 时提供 `ORBIT_MCP_HELPERS` JSON，例如 `{"enterprise":{"url":"https://identity.example/exchange","sha256":"<已发布 helper.content 的 SHA-256>"}}`。部署方负责在该受信任地址提供企业换票服务。插件先调用 Orbit verify，再向换票服务 POST 相同绑定字段。企业服务须独立核验并授权，返回含 `access_token` 的 JSON。插件使用临时令牌调用 MCP Streamable HTTP 2025-06-18，支持文本结果，不执行从 S3 下载的 Helper 源码。
