# orbit
An enterprise-grade AI agent platform for session management, task orchestration, sandboxed execution, and security guardrails.

## 开发入口

实现 Orbit 前先读 [架构与实现指南](docs/architecture.md)。文档包含组件边界、接口与状态转换、沙箱目录、故障恢复和验收场景。

## 管理控制台

控制台位于 `admin/`，使用 React、TypeScript 和 Vite。界面优先复用 `admin/src/components/ui/` 下的 shadcn/ui 组件，布局与响应式样式使用 Tailwind CSS 4，主题映射见 `admin/src/styles.css`。静态资源随 Orbit 的 JAR 和镜像一起交付，运行时无需 CDN 或单独的 Node 服务。当前只在 `local` 配置开放。

### 本地预览

准备 Node.js 24、JDK 25、Python 3.10 以上、psql 与 PostgreSQL 18，并按下文「用 OrbStack 测试 E2B 和 dsh-agent」准备 Docker、Go、uv 和 dsh-agent HTTP 镜像。设置下文的 `ORBIT_DATABASE_URL`、`ORBIT_DATABASE_USERNAME`、`ORBIT_DATABASE_PASSWORD`，使用允许创建 schema 的本地测试库。从仓库根目录执行以下命令。

```sh
npm --prefix admin ci
npm --prefix admin run build
backend/mvnw -f backend/pom.xml clean package -DskipTests
export ORBIT_CLAUDE_SETTINGS="$HOME/.claude/settings.json"
local/edvabe/serve.sh preview
```

预览处理提问前需要配置下方「提问相关性」中的三个决策模型环境变量。仅浏览控制台无需接入模型。

预览在 Edvabe 沙箱中运行 dsh-agent。Claude Code 配置的 `env` 需要提供 `ANTHROPIC_BASE_URL=https://api.deepseek.com/anthropic`、`ANTHROPIC_MODEL` 和 `ANTHROPIC_AUTH_TOKEN`。独立模型容器持有真实密钥，沙箱只拿到临时令牌。对话、会话历史、技能说明和工具结果会发往 DeepSeek，可能产生费用。请仅使用测试数据。配置缺失时不会回退到模拟模型。

预览自动启动 SeaweedFS 4.59，S3 端点为 `http://127.0.0.1:8333`，桶名为 `orbit`。数据保存在 Docker 命名卷，停止预览后保留存储服务。预览只使用分层对象目录，启动时会检查 PostgreSQL 引用的对象是否存在。若发现缺失，先确认挂载了正确的数据卷，再恢复配套备份。请一并备份 PostgreSQL、预览私有目录和 SeaweedFS 命名卷。

[对象存储映射](docs/architecture.md#对象存储映射)以 `topics/{topicId}/` 为根。发布资源位于 `resources/{version}/`，包含 `skills/`、`mcp/` 和可选的 `templates/`。本地上传的初始文件按原始字节的 SHA-256 存放，由版本索引保留相对路径。草稿独立放在 `resources/drafts/`。用户记忆保存在 `users/{userId}/memory/{version}/preferences.json`，同主题的多个会话共享。

每个 `users/{userId}/sessions/{sessionId}/` 下，`history/` 按内容摘要保存不可变文件版本，`snapshots/` 保存完整路径清单和最终回执，`events/{runId}/{首序号}-{末序号}/` 保存事件包。查找文件时，从 PostgreSQL 已提交的快照摘要打开清单，按逻辑路径取得对应文件摘要。含特殊字符的标识使用 `~` 加无填充 Base64URL 编码。

在「资源配置 → 管理初始文件」选择[初始文件来源](docs/architecture.md#初始文件来源)，保存草稿并发布。

- 本地上传可选文件或文件夹，最多 256 个文件。文件随草稿提交，发布后按原始字节存储。
- Git 仓库填写允许匿名读取的 HTTPS 仓库地址和分支（默认 `main`）。初始化拉取无需将仓库域名加入执行护栏，也不会自动授权 Agent 访问仓库。沙箱初始化时须能连通仓库。新建或重建沙箱时，沙箱浅克隆指定分支最新内容到工作区 `templates/`，移除 `.git`，不套仓库名目录。回滚主题不会回滚仓库提交。SeaweedFS 只保存来源配置。
- Git 拉取由 Edvabe 沙箱直接执行，模拟模式不拉取。更新已有预览时重建沙箱镜像并重启本地适配器。默认隔离网络只允许访问该网络可达的服务，仓库证书须受镜像信任。重定向、认证、符号链接、子模块和拉取失败均会中止初始化。

复用期间保留工作区修改，不重复拉取。工作区中的所有文件都随沙箱回收丢弃。Orbit 仅同步引擎历史，业务端通过 SSE 和事件回放获得经检查的文本，不支持文件导出。

更新本地 Orbit 后台时，构建新 JAR 后执行 `kill -HUP "$(cat ~/.orbit/preview/backend.pid)"`。本地入口保持 18080，两个 JVM 交替使用 18084 和 18085。新实例就绪后接收新请求，旧实例等现有连接结束再退出。通过 `Orbit ready` 日志确认切换。仅适用于共享相同配置、数据库结构兼容的后台更新。整套预览重启会断开连接，下一轮消息发出前会根据模型配置重新绑定沙箱，未确认的任务不会自动重放。

需要看对话正文时，在启动预览前设置 `export ORBIT_LOG_CONVERSATIONS=1`，启动后执行 `docker logs -f orbit-model`。相同 id 对应同一次模型请求。默认只记录状态码。开启后 Docker 日志会包含问题和模型回答，命中凭证特征时整段隐藏，其他内容仍可能含敏感信息，容器删除后清除，仅限虚构数据。

打开 [管理控制台](http://127.0.0.1:18080/admin/)，输入启动时显示的令牌文件中的值。macOS 可另开终端执行 `pbcopy < ~/.orbit/preview/admin-token`。令牌只在页面内存中保留，刷新后需要重新登录。请勿通过 URL、日志或代码传递令牌。

预览服务绑定本机 18080 和 18082 端口，使用独立 schema，首次启动读取 `local/fixtures/` 并通过管理接口建立财务和合同示例。按 Ctrl+C 停止。再次启动沿用同一数据库和私有目录，目录默认是 `~/.orbit/preview`，可用 `ORBIT_PREVIEW_ROOT` 指定。开发时可另开终端执行 `ORBIT_URL=http://127.0.0.1:18080 npm --prefix admin run dev`。

### 客服演示

按本地预览步骤准备数据库和 JAR，使用 `local/edvabe/serve.sh preview --kefu` 启动。打开 [小满商店](http://127.0.0.1:18081/)，输入“查物流”，再发“A1001”，接着问“能退款吗”。也可以查询 A1002 的退款进度。订单均为虚构数据，所有工具只读。

首次启动会在本地预览环境注册 `kefu-mcp` 服务，并为 `kefu` 发布带有订单、物流和退款工具的版本。已有草稿或主题已停用时会停止初始化。可在管理控制台查看绑定和历史版本。

业务服务在 18081 接受消息，按浏览器 Cookie 区分模拟访客，代表访客向 Orbit 创建会话、提交任务并转发 SSE。服务凭据只在后端使用。当前 dsh-agent HTTP 接口只支持文本对话。模型根据上下文选择工具和订单号，本地适配器校验主题授权和用户提供的订单号，通过 Orbit 身份核验后，使用短期票据请求 `http://127.0.0.1:18083/mcp`。工具结果由 dsh-agent 交给模型生成回复。换票程序和订单服务仍使用本地演示数据。

运行中的演示可用 `python3 local/kefu_check.py` 验证多轮查询，用 `node admin/test/kefu.mjs` 验证桌面和移动端聊天。按 Ctrl+C 停止本次预览。

### 配置主题

1. 在「主题管理」创建主题，填写名称、稳定的主题 ID 和描述。主题默认未启用。
2. 在侧栏「MCP 服务」填写唯一的 Audience 和服务地址，点击「获取工具清单」，然后上传换票程序或选择已有程序。修改共享程序会生成独立副本。在主题「资源配置」导入 Skill 或填写 SKILL.md，通过「添加资源 → MCP 服务」选择已注册的服务，在下拉框中搜索并勾选工具。
3. 在「运行设置」选择本地批准的沙箱镜像和并发上限。在「主题护栏」配置必填的提问相关性，按需设置输入和输出拦截词，查看、测试或收紧执行护栏。引擎固定为 dsh-agent，用户记忆按主题和用户自动管理。
4. 资源与设置按主题共享草稿。检查「发布版本」中的变更范围后发布，首次发布自动启用主题，后续发布保留启用状态。打开「版本记录」查看历史文件，恢复成草稿或切换生效版本。在侧栏「并发上限」单独管理全局、每用户和每主题的并发上限。保存后对新任务生效。
5. 发布并启用主题后，由业务系统决定向哪些用户提供服务。首次请求即可创建会话，无需在 Orbit 登记用户。停用期间不能发起业务请求或订阅事件，历史数据保留。

初始文件支持二进制内容，Skill 和换票程序使用 UTF-8 文本，支持脚本与嵌套目录，每个 Skill 最多 256 个文件。上传与快照不设 8 MiB 总量上限。上传仍采用整份 JSON 草稿和 Base64 编码，实际容量受请求处理、内存和超时约束。请勿上传真实密钥。Orbit 按授权范围分发只读文件，服务地址、授权工具和换票程序均必填。仅在 Mock 回归模式下可用模拟指令 `调用工具 invoice-mcp query` 验证工具授权。

### 维护 MCP 服务

- 在 `ORBIT_MCP_DISCOVERY_ENDPOINTS` 中列出允许发现的完整 HTTPS 地址，用逗号分隔。本机服务也可使用 `http://127.0.0.1`。地址不允许携带凭证、查询参数或片段。Orbit 向指定服务发送初始化请求和分页 `tools/list`，不发送管理员凭据、不执行工具、不跟随重定向。服务需支持 MCP 2025-06-18 的 HTTP JSON 响应，当前不支持需要认证或仅提供 SSE 的工具发现。
- 工具清单只读，修改地址后须重新获取。服务未配置或不可达时，控制台不会生成示例工具。
- 注册与授权分开。目录更新不会改写历史版本。主题通过「查看变更 → 同步到草稿」确认变更，自动取消已撤下的工具，不自动授权新工具。发布前再次核对绑定。撤销服务权限时，在相关主题移除服务并发布。需要立即暂停时先停用相关主题。
- 本地演示使用 [服务与主题配置](local/fixtures/mcp.json) 和 [测试换票程序](local/fixtures/exchange.py)。本地引擎只加载部署者配置在 `local/fixtures/` 中的可信 Python 文件。绑定文件的内容须与该文件一致，不直接运行控制台上传的代码。程序通过 `exchange(verify, claim)` 调用身份核验，成功后返回五秒有效的演示票据。这个接口仅用于本地演示。
- 已使用旧配置的环境需在服务目录补齐地址和换票程序，重新获取工具，再同步并发布相关主题。

### 提问相关性

在「主题护栏 → 编辑提问相关性」填写服务范围（必填），拖动两个滑块设置补充信息和放行的下限。保存草稿后发布生效，回滚时恢复对应版本的配置。允许保存未配置的草稿。缺少配置的版本无法发布、启用或回滚，存量版本须补齐并重新发布才能受理新请求。新建本地预览使用[客服、财务和合同预设](local/fixtures/topic-relevance.json)。

Orbit 后端通过 System One 协议直接请求决策模型，所有主题共用以下部署配置。发布前应先验证服务可用性。未配置或调用失败时，所有主题暂停受理，返回 HTTP 503。

| 环境变量 | 用途 |
|---|---|
| `ORBIT_DECISION_URL` | 完整 HTTPS 推理地址，不含查询参数和凭据。隔离验证允许 HTTP 回环地址 127.0.0.1 |
| `ORBIT_DECISION_MODEL` | 服务商分配的模型标识 |
| `ORBIT_DECISION_TOKEN` | 通过部署环境注入的 Bearer 令牌，仅供 Orbit 使用 |

收到 `CLARIFY` 后，业务端沿用原会话号，用新的幂等键提交补充信息。Orbit 合并原问题与补充信息，放行后一起交给 Agent。每个问题最多澄清两次，累计最多 4096 个字符，首次提示后 15 分钟过期。以“换个话题”开头可主动结束上次澄清。

服务端将当前提问、服务范围和最近至多两轮可交付对话发送到指定地址。请按企业数据处理要求选择端点。协议参考[腾讯云决策模型接口](https://www-sg.tencentcloud.com/document/product/1333/86126)和[百炼决策模型接口](https://www.alibabacloud.com/help/zh/model-studio/decision-model-api)。Orbit 无需新增网关。供应商的模型标识和授权方式由部署方确认。

在本地测试环境运行 `python3 local/check.py --only relevance`，使用临时数据库 schema、SeaweedFS 和回环决策服务检查阈值、上下文、版本切换与客服响应。该测试验证协议和业务分流，分类准确率需用真实模型和标注样本另行评估。

### 试用执行护栏

1. 在「主题护栏 → 编辑执行护栏」填写允许额外访问的出站域名，将工作目录权限设为只读并保存草稿。CPU、内存、进程、文件数和存储配额由沙箱平台管理。
2. 在「资源配置」中选择 MCP 服务并勾选允许调用的工具。服务授权独立于额外出站域名。
3. 在「测试执行护栏」分别测试读取和写入 `worktree/report.txt`。只读时允许读取，拒绝写入。选择「调用 MCP 服务」，填写目标和工具名可验证工具授权。此操作不创建任务。发布后可通过业务接口发送 `读取文件 worktree/report.txt`、`写入文件 worktree/report.txt`、`访问域名 reports.example.com` 验证本地沙箱。
4. 执行违规时，沙箱拒绝操作并冻结当前任务，Orbit 请求取消并核实终态。新版本收紧既有授权时，Orbit 停止对应的在途任务。真实 AGS 的网络、挂载和资源隔离仍需联调。

### 查看审计

控制台「审计中心」提供「任务审计」「配置审计」。任务按 Run 展示执行结果。创建 Run 前被输入护栏拒绝的提交逐条显示「输入拦截」，可按请求编号或会话查询，不记录输入原文。配置按管理请求合并同一次提交的多项变更。筛选后展开仍可查看该组完整时间线。可按本地时间、主题、用户、请求、会话、任务、沙箱、执行方、动作和结果筛选。管理员令牌只能确认管理身份类别。

企业后端沿用服务令牌和 `X-User-Id`。调用 `GET /runs/{runId}/audit` 查看自己的任务，或用响应头里的请求编号调用 `GET /audit?requestId=...` 查询拒绝记录。传入的 `X-Request-ID` 只接受 1–128 位英文字母、数字及 `_.:-`，其他值由 Orbit 生成 UUID 替换。编号只用于关联。每页最多 100 条，事件编号 `event_id` 是公开标识，使用 `next_cursor` 作为下次请求的 `cursor`。管理端 `GET /admin/audit` 按记录编号倒序，传 `view=TASK` 或 `view=CONFIG` 分组。展开时带上对应的 `runId` 或 `requestId` 和 `expand=true`。配置请求复用同一编号会合并显示，请为每次调用使用独立请求编号。

本地客服演示运行后执行 `python3 local/kefu_check.py`，再按主题 `kefu` 查看换票身份核验和本地适配器报告。核验通过不能证明票据已签发或 MCP 调用成功。没有沙箱报告时显示「未收到执行证据」。输出交付仅表示服务侧的处理结果。执行检查按网络访问、文件读取、文件写入和 MCP 工具授权区分。新版 MCP 授权记录展示目标服务与工具名。输出在生成时检查一次，SSE 和历史事件沿用已保存的交付决定，后续规则变更不追溯历史内容。每次读取仍校验会话归属与主题启用状态。

## 后端

后端位于 `backend/`，Maven 坐标为 `io.github.orbit:orbit`，根包为 `io.github.orbit`。
当前锁定 Java 25、Spring Boot 4.0.8、Spring Modulith 2.0.8、Spring Data JDBC、PostgreSQL 18 和 springdoc 3.0.3。
工程约束沿用团队通用规范 tech-okf，业务与运行设计见架构稿。

| 模块 | 职责 |
|---|---|
| `topic` | 主题、资源版本、用户记忆 |
| `session` | 会话、Run、幂等受理、绑定记录、事件交付 |
| `audit` | 统一审计、权限范围查询 |
| `sandbox` | AGS 实例操作、引擎通信、文件快照与恢复 |
| `guardrail` | 凭证检查、MCP 目录与执行约束 |

各模块以 `package-info.java` 声明，当前由 session 编排 topic、sandbox、guardrail。topic 通过 sandbox 的对象存储接口暂存资源，并通过 guardrail 核验注册服务与工具清单。新增调用时按需声明，禁止循环依赖。
共享技术件平铺根包。本地联调使用 local 配置。

### 构建和运行

只构建后端可直接使用 JDK 25。需要控制台时，先按上面的步骤构建 `admin/dist`。设置 `JAVA_HOME` 后执行以下命令。

```sh
cd backend
./mvnw verify
```

默认测试无需数据库，覆盖模块集合与边界、审计时间精度、异步 MDC 传播、请求校验错误、语言协商及 OpenAPI 命名。
运行需要可连接的 PostgreSQL 18，配置由环境变量注入：

```sh
export ORBIT_DATABASE_URL='jdbc:postgresql://127.0.0.1:5432/orbit'
export ORBIT_DATABASE_USERNAME='orbit'
# ORBIT_DATABASE_PASSWORD 由本地环境或密钥管理系统注入。
./mvnw spring-boot:run
```

应用不会自动建业务表；后续以迁移脚本管理 DDL。`application.template.yaml` 与运行配置保持一致。
默认端口为 8080，可通过 `SERVER_PORT` 覆盖。

- 健康：`/actuator/health`；信息与指标：`/actuator/info`、`/actuator/prometheus`。
- OpenAPI：`/api-docs`；Swagger UI：`/docs`。默认配置关闭业务接口和调度。
- JSON 使用 snake_case，时刻使用 UTC，审计时间收敛至微秒。
- 错误统一为 `{"detail":"…"}`，不返回异常原文。错误语言按规范协商 `zh/id/en`，缺省 `id`。
- 所有请求带 `X-Request-ID`，异步执行器传播并清理 MDC。

从仓库根目录构建镜像：

```sh
docker build -t orbit:local .
```

镜像以非 root 用户运行；部署时注入上述数据库配置。健康、指标和文档入口目前未配置访问认证，
当前版本仅供开发验证；接入企业认证与网络访问控制后再部署到业务环境。

### 云服务选型

部署目标统一为腾讯云国际站。企业网络使用 VPC 与内网 CLB，镜像使用 TCR，状态库使用 [TencentDB for PostgreSQL 18](https://indonesia.tencentcloud.com/document/product/409/59717)，文件和归档使用 [COS](https://www-sg.tencentcloud.com/document/product/436/34688)，模型接入目标为 [TokenHub 国际站](https://indonesia.tencentcloud.com/document/product/1300/78941)。身份服务、用户目录与 MCP 由企业提供。

沙箱目标为腾讯云 AGS，管理端按架构稿采用 E2B 兼容接口。目标地域的国际站开通资格、自定义镜像、内网路径、身份凭据与隔离能力都待实测。本地支持 Mock 和 Edvabe 容器两种方式，未接入云账号。地域未定，不预填任何云端地址。

### 用 OrbStack 测试 E2B 和 dsh-agent

在 Mac 上启动 OrbStack 与本机 PostgreSQL，准备 JDK 25、psql、Go 1.24+、uv 和带 HTTP 入口的 dsh-agent 镜像。仓库根目录执行

```sh
local/edvabe/serve.sh check
```

本地 Edvabe 需要 Docker 支持在沙箱网络命名空间中用 `NET_ADMIN` 运行一次性 nftables 配置容器。Agent 不持有该权限。白名单按启动时解析的 IP 生效，共用 IP 的域名无法区分。Docker 内部网络本身仍需能访问仓库。

脚本默认使用当前系统用户名、空密码和 `127.0.0.1:5432/postgres`，可用上文的三个数据库变量覆盖。只连接允许创建临时 schema 的测试库。已有 JAR 时直接复用，后端改动后请重新打包。首次运行需要下载 Go 和 Python 依赖。成功时输出 `PASS` 和三个不同的沙箱 ID。测试结束关闭本次服务并清理测试 schema 和容器，保留本地镜像和 Docker 内部网络以便重跑。

默认复用本机 `orbit-dsh-agent:304c7a0`，也可通过 `DSH_IMAGE` 指向其他本地镜像。镜像需提供 Bun、`/usr/bin/envd`、`/app/src/main.ts http` 及依赖。若没有现成镜像，可用带 HTTP 入口的 dsh-agent 源码作为构建上下文，使用支持 HTTP 原生恢复的提交 `304c7a0` 或兼容版本，执行

```sh
go run github.com/contember/edvabe/cmd/edvabe@v0.4.5 build-image --template=base
docker build -f local/edvabe/Dockerfile.agent -t orbit-dsh-agent:304c7a0 ../dsh-agent
DSH_IMAGE=orbit-dsh-agent:304c7a0 local/edvabe/serve.sh check
```

联调使用真实的 Orbit、PostgreSQL、E2B Python SDK 2.68.1、Docker 容器和 dsh-agent HTTP/SSE。脚本在临时目录构建 Edvabe v0.4.5，限定控制端口为 `127.0.0.1:18984`，隔离镜像标签和实例发现标记。两个示例主题共用一份测试镜像，每个会话独占容器。仅 `check` 使用容器内的离线固定应答模型，测试覆盖热复用、跨会话并行与历史隔离、取消时等待引擎结束、历史回传、回收和冷恢复。引擎以独立用户运行，工作区按主题授予禁止访问、只读或读写权限。技能、MCP 和记忆文件只读。适配器从记忆文件读取偏好，通过 HTTP 系统消息传给引擎。续聊使用引擎返回的 `sessionId` 和本轮新增消息。模型文本完整检查后才转交引擎，命中凭证规则时替换为拦截标记。技能和 MCP 文件可以分发，联调不执行上传脚本、不接企业 MCP、不验证 AGS 实例隔离或云端护栏。

**原生会话恢复。** 首轮成功后，Orbit 将原生会话 ID 和引擎历史目录一起写入快照。沙箱重建时恢复相同目录和工作路径，工作区临时文件仍会丢弃。取消、失败或命中凭证拦截的轮次不推进原生上下文。仅接受包含原生会话元数据的快照。切换镜像时需同时更新 Orbit 后端与本地适配器。

需要手动调试时，在一个终端运行 `local/edvabe/serve.sh`，另一个终端按下节手动启动流程准备独立目录、数据库和凭据，将 `python3 local/cloud.py &` 替换为以下命令。保持 Java 的 `local` 配置。切换模式时使用独立的测试数据，避免复用另一模式的会话绑定。

```sh
ORBIT_SANDBOX=edvabe ORBIT_OFFLINE_MODEL=1 uv run --no-project --with e2b==2.68.1 python local/cloud.py &
```

### 本地联调

准备 JDK 25、Docker、uv、Python 3.10 以上、psql 和 PostgreSQL 18。设置上述三个数据库变量，数据库用户需有创建 schema 的权限。从仓库根目录执行

```sh
ORBIT_INTEGRATION=true backend/mvnw -f backend/pom.xml verify
uv run --no-project --with boto3==1.45.8 python local/check.py
```

可单独执行 `uv run --no-project --with boto3==1.45.8 python local/seaweed_check.py`，在独立容器中验证分层目录、重复写入保护、重启恢复和缺失对象检测。

上述第一条命令使用 simulation 配置做确定性测试。第二条创建随机 schema、临时 SeaweedFS 容器和短期测试凭证，启动 Orbit 与独立 HTTP 服务，使用回环端口 18981、18982 和 18983。两个 Orbit 进程共用 PostgreSQL，测试会主动终止测试进程来验证接管。结束后清理测试环境。只使用虚构数据。

需要保留环境时，在空库按顺序执行以下命令。先确保 psql 与 JDBC 指向同一数据库。

```sh
psql -X -v ON_ERROR_STOP=1 -f sql/001_orbit.sql -f sql/002_lifecycle.sql -f sql/003_guardrails.sql -f sql/004_admin.sql -f sql/006_execution.sql -f sql/007_audit.sql -f sql/008_enforced_policies.sql -f sql/009_mcp.sql -f sql/010_topic_guardrails.sql -f sql/012_topic_relevance.sql
export SPRING_PROFILES_ACTIVE=local SERVER_ADDRESS=127.0.0.1
export ORBIT_MOCK_ROOT="$(mktemp -d)"
# 使用独立目录和空闲端口，可与客服预览同时运行。
export ORBIT_PREVIEW_ROOT="$(mktemp -d)"
ORBIT_S3_ENDPOINT="$(uv run --no-project --with boto3==1.45.8 python local/seaweed.py --port 0)"
export ORBIT_S3_ENDPOINT ORBIT_S3_BUCKET=orbit
export ORBIT_S3_REGION=us-east-1 ORBIT_S3_PATH_STYLE=true ORBIT_S3_ACCESS_KEY=orbit
export ORBIT_S3_SECRET_KEY="$(cat "$ORBIT_PREVIEW_ROOT/s3-secret")"
export ORBIT_SERVICE_TOKEN="$(openssl rand -hex 32)"
export ORBIT_ADMIN_TOKEN="$(openssl rand -hex 32)"
export ORBIT_PLATFORM_TOKEN="$(openssl rand -hex 32)"
export ORBIT_AGENT_TOKEN="$(openssl rand -hex 32)"
export ORBIT_IDENTITY_TOKEN="$(openssl rand -hex 32)"
export ORBIT_URL=http://127.0.0.1:8080
export ORBIT_PLATFORM_URL=http://127.0.0.1:18982 ORBIT_SANDBOX=mock
export ORBIT_AGENT_URL="$ORBIT_PLATFORM_URL"
export ORBIT_SANDBOX_IMAGES="$(PYTHONPATH=local python3 -c 'import demo; print(",".join(demo.IMAGES))')"
export ORBIT_MCP_DISCOVERY_ENDPOINTS="$ORBIT_AGENT_URL/mcp/invoice,$ORBIT_AGENT_URL/mcp/contract"
python3 local/cloud.py &
mock_pid=$!
java -jar backend/target/orbit-0.0.1-SNAPSHOT.jar &
orbit_pid=$!
# 首次启动需要示例数据时执行。等待健康检查成功后再初始化。
until curl -fs "$ORBIT_URL/actuator/health" >/dev/null; do kill -0 "$orbit_pid" || exit 1; sleep 1; done
python3 local/demo.py
wait "$orbit_pid"
kill "$mock_pid"
```

重启时沿用目录和凭证，跳过示例初始化。沙箱镜像由 `ORBIT_SANDBOX_IMAGES` 指定，多个镜像用逗号分隔。控制台从服务端获取镜像列表。多实例共享数据库、同一个 S3 桶和同一个模拟服务。Spring Modulith 自动管理本地事件日志表。

旧库升级前，先确认业务系统已接管用户访问控制。停止旧实例，备份原有授权表，在对应的 Orbit schema 执行 [升级脚本](sql/005_business_users.sql) 清理旧表。新建库无需执行该脚本。主题、草稿、会话、任务和记忆不受影响。

**取消文件导出的版本升级。** 先停止接收新任务，等待正在执行的任务保存完成，再停止旧版节点。升级脚本会删除旧下载索引表，保留历史审计和不可变对象。同时更新 Orbit 和沙箱适配器，确保两端都只同步引擎历史。旧快照中的工作区条目会被忽略。

已有管理控制台的库请先停写并备份数据库及对象目录，配置上述数据库环境变量，在仓库根目录执行 `python3 local/migrate_audit.py public /path/to/legacy/objects`，将 public 换成实际 schema。预览服务重启时自动执行同一升级。脚本补齐 006，校验独立审计对象和旧事件包的 SHA-256、编号与归属，依次执行 [007](sql/007_audit.sql)、[008](sql/008_enforced_policies.sql)、[009](sql/009_mcp.sql)、[010](sql/010_topic_guardrails.sql)、[011](sql/011_disable_file_export.sql) 和 [012](sql/012_topic_relevance.sql)。009 增加全局服务目录。升级脚本从生效主题的资源快照合并已注册服务，遇到同一标识对应不同地址或认证程序时中止并提示冲突。008 保持当前生效版本，原观察版主题仅供查看或恢复为草稿，需重新发布才能生效。对象缺失或不匹配时先恢复原对象再重试。旧对象保留供事件回放，已升级库无需重跑 006。可用 `python3 local/audit_migration_check.py` 在临时 schema 验证升级。

升级前请检查各主题的拦截词、出站域名、工作目录权限与 MCP 授权。010 保留生效的三项并发上限、MCP 目录和历史审计，删除全局护栏版本。原全局限制不会复制到主题。未配置执行护栏的主题默认禁止额外出站，工作目录可读写。

企业后端携带 `Authorization: Bearer <ORBIT_SERVICE_TOKEN>`，将当前登录用户的稳定编号写入 `X-User-Id`，覆盖终端传入的同名头。下面以 `alice` 为例，也可使用新的用户编号。Orbit 校验服务凭证和主题状态，按用户隔离会话、文件和记忆。

1. `POST /sessions` 发送 `{"topic_id":"finance"}`，取得 session_id。
2. `POST /sessions/{session_id}/runs` 发送 `{"input":"核对发票"}`，带新 Idempotency-Key，取得 run_id。重试沿用原键。
3. `GET /runs/{run_id}` 查询，`POST /runs/{run_id}/cancel` 请求停止。
4. `GET /runs/{run_id}/events/stream` 订阅。携 Last-Event-ID 续订。每次连接约 20 秒，在线和归档共用游标。断流后未收到终态应重连。
5. `GET /runs/{run_id}/events?after=0&limit=64` 返回可用事件区间、是否已经归档、当前页与是否还有下一页。传最后一条外部事件编号翻页。

### 管理与运行

手动启动后使用同源路径 `/admin/` 进入控制台，登录时填写 `ORBIT_ADMIN_TOKEN`。本地联调使用五个独立凭证，企业后端、管理端、身份回调、沙箱管理、引擎端口分别对应 SERVICE、ADMIN、IDENTITY、PLATFORM、AGENT。每个凭证至少 32 个字符，管理凭证留空时管理入口不可用。管理请求携带 `Authorization: Bearer <ORBIT_ADMIN_TOKEN>`，完整示例见 [管理接口联调](local/check.py)。

| 请求 | 用途 |
|---|---|
| `GET /admin/topics`、`GET /admin/topics/{topic}` | 管理目录、版本列表、草稿或当前配置 |
| `GET /admin/topics/{topic}/releases/{version}` | 查询不可变的历史版本与资源文件 |
| `POST /admin/topics/{topic}/draft`、`/publish`、`/discard` | 先保存完整草稿，再原子发布或放弃。新建省略 revision，编辑需携带当前修订号，冲突返回 409 |
| `GET /admin/mcp`、`POST /admin/mcp` | 读取全局服务目录，带 revision 更新目录及换票程序 |
| `POST /admin/mcp/tools` | 按 audience 和 endpoint 获取工具名称 |
| `GET /admin/capacity`、`POST /admin/capacity` | 读取并发上限，携带 revision 更新三项上限 |
| `POST /admin/topics/{topic}/releases` | 创建不可覆盖的主题资源与策略版本，指定镜像、技能、已注册的 `audience`、非空授权工具列表 `tools` 和并发上限 |
| `POST /admin/topics/{topic}/active` | 选择生效版本或回滚、管理主题开关 |
| `POST /admin/execution_test` | 传入模拟操作 `probe`，按主题 `execution` 与工具授权 `tools` 判断，返回 `allowed`，测试不会影响运行中的任务 |
| `POST /internal/verify` | 仅供已认证身份服务核对绑定。已发起派发但尚未确认运行时返回 409，其他拒绝不得按暂未就绪处理 |

`GET /runs/{run_id}` 分开报告执行状态、交付状态与故障摘要 `issue`。收到引擎终态后先进入 SAVING，事件缺口记录为 EVENT_GAP，保存或提交失败时保留占用并重试。EXECUTION_UNKNOWN 表示继续核实原任务，禁止重新发起业务操作。检查通过、事件连续且快照已提交后再交付最终事件。

### 默认 Mock 模式的实现边界

- 两段 HTTP 与 SSE 使用真实网络。内部 SSE 约定用 Last-Event-ID 和 through 指定左开右闭的连续区间，引擎发送到 through 后关闭本次响应。Orbit 持续查询并续订，先确认首条启动事件，每批缺口从上次安全位置补读。该约定须与真实 dsh-agent 联调。模拟服务按沙箱编号分目录，将引擎会话编号映射为 Orbit 会话编号。模型输出用固定样例，身份回调和 MCP 用本地替身。执行护栏通过虚拟操作和文件清单验证拒绝、取消与审计。沙箱不执行 Shell，不提供操作系统级隔离。沙箱与 Run 联合核验、工具权限、网络出口、资源上限和真实引擎仍需按架构指南联调。
- 本地通过 AWS SDK for Java v2 接入 SeaweedFS，腾讯云 COS 的条件写入与签名兼容性待实测，文件按内容摘要保存，按清单增量读取引擎历史。缺失的路径表示删除。最终清单校验后保留保存回执，重建只读 PostgreSQL 已提交的快照。运行检查点独立于终态快照。文本合并后统一检查，外部 SSE 只交付检查后的内容。业务事件包仅包含事件。审计永久保存在 PostgreSQL。
- 管理控制台发布时在同一事务登记版本并切换指针，原有单资源接口仍可分开登记和切换。主题规则支持字面匹配，强制凭证检查始终生效。本地记忆提取按“记住：”“我偏好”“我的工作习惯是”“我的业务背景是”识别明确陈述。完成事件只传 Run 编号，异步提取后按主题和用户独立发布。热复用沿用已加载版本，下次创建沙箱时按最新策略重新过滤。
- 失联保留绑定并停止换票。对无法恢复的 UNKNOWN 实例，管理员必须先独立确认旧沙箱已终止并核实业务结果，再调用数据库过程 `resolve_lost_run(run_id, sandbox_id, 首个缺失序号或 NULL, 终止证据, 业务结果)`。该过程保留原记录和上次快照，发布失败事件。

### 验收入口

更新控制台后先重新构建前端和 JAR。`npm --prefix admin test` 校验编辑逻辑。`uv run --no-project --with boto3==1.45.8 python local/check.py` 默认运行全部服务端场景。浏览器测试单独执行，先在 admin 目录运行 `npx playwright install chromium`，再回仓库根目录运行 `uv run --no-project --with boto3==1.45.8 python local/check.py --only browser`。定位失败时追加 `--only` 和下表中的单组参数。每次运行使用独立测试数据，模拟服务只绑定回环地址。

| 参数或测试类 | 主要断言 |
|---|---|
| `OrbitFlowTests` | 新用户首次使用、伪造身份、跨用户访问、幂等冲突、并发受理、主题输入拦截、上传成功后数据库提交失败、主题停用与重试 |
| `EventStreamTests` | 终态恰好在两次读取间提交，首次交付与补发一致 |
| `SnapshotStoreTests` | 非法路径拒绝、不可变对象复用和清单校验 |
| `handoff`、`restart`、`partial` | 在受理后、引擎回执丢失后、分片之间终止节点。接管不重复执行，首张票需等运行状态确认 |
| `races`、`cancel` | 双节点初始化和受理竞争、同用户并行、迟到取消、派发途中取消、主题停用时关闭活跃订阅 |
| `tail`、`unknown` | 终态先于最后两条事件、未知业务结果保持占用 |
| `platform`、`memory` | 两类端口凭证隔离、增量传输、删除与重建、同用户不同会话的记忆版本、跨用户和跨主题隔离 |
| `console` | 管理鉴权、草稿与冲突保护、发布、资源分发、并发设置、文件恢复和回滚 |
| `execution` | 主题域名授权、文件权限、违规停止、回滚和运行中收紧 |
| `browser` | 从管理页面创建主题、上传目录、在 MCP 服务内配置换票程序、测试执行护栏、发布及回滚 |
| `admin`、`policy`、`audit` | 主题发布与回滚、输入拒绝和执行拦截的审计查询 |
| `scenario` | 脱敏与历史、禁止文件导出、换票声明错配、失联与回收、归档回放、人工结案 |

本地管理接口通过 Mock 或 Edvabe 提供，路径和凭证不能用于腾讯云。国际站 AGS 的 E2B 兼容 SDK、真实镜像和进程、企业网络与沙箱与 Run 联合核验等仍按[外部依赖验证](docs/architecture.md#外部依赖验证)逐项实测。
