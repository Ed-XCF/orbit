# orbit
An enterprise-grade AI agent platform for session management, task orchestration, sandboxed execution, and security guardrails.

## 开发入口

实现 Orbit 前先读 [架构与实现指南](docs/architecture.md)。文档包含组件边界、接口与状态转换、沙箱目录、故障恢复和验收场景。

## 管理控制台

控制台位于 `admin/`，使用 React、TypeScript 和 Vite，静态资源随 Orbit 的 JAR 和镜像一起交付，运行时无需 CDN 或单独的 Node 服务。当前只在 `local` 配置开放。

### 本地预览

准备 Node.js 24、JDK 25、Python 3.10 以上、psql 与 PostgreSQL 18。设置下文的 `ORBIT_DATABASE_URL`、`ORBIT_DATABASE_USERNAME`、`ORBIT_DATABASE_PASSWORD`，使用允许创建 schema 的本地测试库。从仓库根目录执行以下命令。

```sh
npm --prefix admin ci
npm --prefix admin run build
backend/mvnw -f backend/pom.xml clean package -DskipTests
python3 local/preview.py
```

打开 [管理控制台](http://127.0.0.1:18080/admin/)，输入启动时显示的令牌文件中的值。macOS 可另开终端执行 `pbcopy < ~/.orbit/preview/admin-token`。令牌只在页面内存中保留，刷新后需要重新登录。请勿通过 URL、日志或代码传递令牌。

预览服务绑定本机 18080 和 18082 端口，使用独立 schema，首次启动通过管理接口建立“财务分析”示例。按 Ctrl+C 停止。再次启动沿用同一数据库和私有目录，目录默认是 `~/.orbit/preview`，可用 `ORBIT_PREVIEW_ROOT` 指定。开发时可另开终端执行 `ORBIT_URL=http://127.0.0.1:18080 npm --prefix admin run dev`。

### 客服演示

按本地预览步骤准备数据库和 JAR，使用 `python3 local/preview.py --kefu` 启动。打开 [小满商店](http://127.0.0.1:18081/)，输入“查物流”，再发“A1001”，接着问“能退款吗”。也可以查询 A1002 的退款进度。订单均为虚构数据，所有工具只读。

首次启动会在本地预览环境为全局策略添加 `kefu-mcp` 目标，保留原策略其他配置，并为 `kefu` 发布带有订单、物流和退款工具的版本。已有草稿或主题已停用时会停止初始化。可在管理控制台查看绑定和历史版本。

业务服务在 18081 接受消息，按浏览器 Cookie 区分模拟访客，代表访客向 Orbit 创建会话、提交任务并转发 SSE。服务凭据只在后端使用。Mock 引擎按关键词和历史选择工具，通过 Orbit 身份核验后，使用短期票据请求 `http://127.0.0.1:18083/mcp`。该地址仅对应本地 `mock://kefu-mcp`。此演示不调用外部模型、Edvabe 或真实电商系统。

运行中的演示可用 `python3 local/kefu_check.py` 验证多轮查询，用 `node admin/test/kefu.mjs` 验证桌面和移动端聊天。按 Ctrl+C 停止本次预览。

### 配置主题

1. 在「主题管理」创建主题，填写名称、稳定的主题 ID 和描述。主题默认未启用。
2. 在「资源配置」导入 Skill 目录或直接填写 SKILL.md。选择「添加资源 → MCP 服务」，填写目标、地址和允许调用的工具。在同一页「服务认证 → 换票程序」中使用内置模拟换票、新建并上传脚本，或复用已有程序。修改共享脚本时，当前服务会得到独立副本。删除服务或解除绑定时，仅在没有其他服务引用时清理原程序。
3. 在「运行设置」选择本地批准的沙箱镜像、并发和存储上限。在「主题护栏」设置输入和输出拦截词，查看、测试或收紧执行护栏。引擎固定为 dsh-agent，用户记忆按主题和用户自动管理。
4. 资源与设置按主题共享草稿。检查「发布版本」中的变更范围后发布，或仅观察护栏。打开「版本记录」查看历史文件，恢复成草稿或切换生效版本。可在「全局护栏」新建策略、样本测试、观察、启用和回滚。
5. 发布并启用主题后，由业务系统决定向哪些用户提供服务。首次请求即可创建会话，无需在 Orbit 登记用户。停用期间不能发起业务请求、订阅事件或下载文件，历史数据保留。

本地资源包支持 UTF-8 文本，含脚本与嵌套目录，每个 Skill 最多 256 个文件，主题文件合计不超过 8 MiB。请勿上传真实密钥。模拟器按授权范围分发只读文件，换票由内置模拟实现，不执行上传的程序，也不访问填写的 HTTPS 服务。可用模拟指令 `调用工具 invoice-mcp query` 验证工具授权。

### 试用执行护栏

1. 在「全局护栏 → 新建策略」填写出站域名、工作目录权限、CPU、内存、进程数、文件数和违规处理。存储上限包含引擎历史。保存策略后可用「测试执行护栏」验证样本，再观察或启用该版本。
2. 在主题的「主题护栏 → 编辑执行护栏」取消「沿用全局执行护栏」，选择只读并保存草稿。页面按当前全局版本预览可用权限。出站域名取交集，资源上限取较小值，工作目录和违规处理取更严格的设置。MCP 服务按全局允许的目标和主题内的工具授权单独控制。
3. 在「测试执行护栏」分别测试读取和写入 `worktree/report.txt`。只读时允许读取，拒绝写入。选择「调用 MCP 服务」，填写目标和工具名可验证工具授权。样本测试不创建任务。发布后可通过业务接口发送 `读取文件 worktree/report.txt`、`写入文件 worktree/report.txt`、`访问域名 reports.example.com` 或 `模拟用量 CPU 3` 验证本地沙箱。用量类型还支持 `MEMORY`（MiB）、`PROCESSES`、`FILES` 和 `STORAGE`（字节）。
4. 观察版本只记录命中，生效版本继续执行。在主题护栏或全局策略的「观察结果」中查看候选版本的规则、预期动作和累计任务数。同一任务每类规则只计一次，归档后仍保留统计。模拟违规操作被拒绝时，当前任务失败。选择「拒绝并停止任务」时，沙箱先冻结任务，Orbit 请求取消并核实结果。新版本收紧既有授权时，Orbit 停止对应的在途任务。真实 AGS 的网络、挂载和资源隔离仍需联调。

### 查看审计

控制台「审计中心」默认按任务显示最近的匹配事件，展开查看时间线。「事件视图」也包含配置变更、无任务的输入拒绝和身份核验。可按本地时间、主题、用户、请求、会话、任务、沙箱、执行方、动作和结果筛选。管理员令牌只能确认管理身份类别。

企业后端沿用服务令牌和 `X-User-Id`。调用 `GET /runs/{runId}/audit` 查看自己的任务，或用响应头里的请求编号调用 `GET /audit?requestId=...` 查询拒绝记录。传入的 `X-Request-ID` 只接受 1–128 位英文字母、数字及 `_.:-`，其他值由 Orbit 生成 UUID 替换。编号只用于关联。每页最多 100 条，事件编号 `event_id` 是公开标识，使用 `next_cursor` 作为下次请求的 `cursor`。管理端 `GET /admin/audit` 按记录编号倒序，传 `tasks=true` 按任务分组。

本地客服演示运行后执行 `python3 local/kefu_check.py`，再按主题 `kefu` 查看换票身份核验和模拟沙箱报告。核验通过不能证明票据已签发或 MCP 调用成功。没有沙箱报告时显示「未收到执行证据」。输出交付仅表示服务侧的处理结果。

## 后端

后端位于 `backend/`，Maven 坐标为 `io.github.orbit:orbit`，根包为 `io.github.orbit`。
当前锁定 Java 25、Spring Boot 4.0.8、Spring Modulith 2.0.8、Spring Data JDBC、PostgreSQL 18 和 springdoc 3.0.3。
工程约束沿用团队通用规范 tech-okf，业务与运行设计见架构稿。

| 模块 | 职责 |
|---|---|
| `topic` | 主题、资源版本、用户记忆 |
| `session` | 会话、Run、幂等受理、绑定记录、事件交付 |
| `audit` | 统一审计、权限范围查询、观察命中统计 |
| `sandbox` | AGS 实例操作、引擎通信、文件快照与恢复 |
| `guardrail` | 全局规则、输入输出检查与执行约束 |

各模块以 `package-info.java` 声明，当前由 session 编排 topic、sandbox、guardrail。topic 通过 sandbox 的对象存储接口暂存资源，并读取 guardrail 的全局授权。新增调用时按需声明，禁止循环依赖。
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

脚本默认使用当前系统用户名、空密码和 `127.0.0.1:5432/postgres`，可用上文的三个数据库变量覆盖。只连接允许创建临时 schema 的测试库。已有 JAR 时直接复用，后端改动后请重新打包。首次运行需要下载 Go 和 Python 依赖。成功时输出 `PASS` 和三个不同的沙箱 ID。测试结束关闭本次服务并清理测试 schema 和容器，保留本地镜像和 Docker 内部网络以便重跑。

默认复用本机 `dsh-agent-http:parallel-test`，也可通过 `DSH_IMAGE` 指向其他本地镜像。镜像需提供 Bun、`/usr/bin/envd`、`/app/src/main.ts http` 及依赖。若没有现成镜像，可用带 HTTP 入口的 dsh-agent 源码作为构建上下文，参考提交 `281bb71`，执行

```sh
go run github.com/contember/edvabe/cmd/edvabe@v0.4.5 build-image --template=base
docker build -f local/edvabe/Dockerfile.agent -t orbit-dsh-agent:dev ../dsh-agent
DSH_IMAGE=orbit-dsh-agent:dev local/edvabe/serve.sh check
```

联调使用真实的 Orbit、PostgreSQL、E2B Python SDK 2.68.1、Docker 容器和 dsh-agent HTTP/SSE。脚本在临时目录构建 Edvabe v0.4.5，限定控制端口为 `127.0.0.1:18984`，隔离镜像标签和实例发现标记。两个示例主题共用一份测试镜像，每个会话独占容器。模型在容器内固定应答，测试覆盖热复用、跨会话并行与历史隔离、取消时等待引擎结束、历史回传、回收和冷恢复。引擎使用只读预设，历史由本地适配器按消息重放。技能和 MCP 文件可以分发，联调不执行上传脚本、不接企业 MCP、不验证 AGS 实例隔离或云端护栏。

需要手动调试时，在一个终端运行 `local/edvabe/serve.sh`，另一个终端按下节手动启动流程准备独立目录、数据库和凭据，将 `python3 local/cloud.py &` 替换为以下命令。保持 Java 的 `local` 配置。切换模式时使用独立的测试数据，避免复用另一模式的会话绑定。

```sh
ORBIT_SANDBOX=edvabe uv run --no-project --with e2b==2.68.1 python local/cloud.py &
```

### 本地联调

准备 JDK 25、Python 3.10 以上、psql 和 PostgreSQL 18。设置上述三个数据库变量，数据库用户需有创建 schema 的权限。从仓库根目录执行

```sh
ORBIT_INTEGRATION=true backend/mvnw -f backend/pom.xml verify
python3 local/check.py
```

第一条使用 simulation 配置做确定性测试。第二条创建随机 schema、对象目录和短期测试凭证，启动 Orbit 与独立 HTTP 服务，使用回环端口 18981、18982 和 18983。两个 Orbit 进程共用 PostgreSQL，测试会主动终止测试进程来验证接管。结束后清理测试环境。只使用虚构数据。

需要保留环境时，在空库按顺序执行以下命令。先确保 psql 与 JDBC 指向同一数据库。

```sh
psql -X -v ON_ERROR_STOP=1 -f sql/001_orbit.sql -f sql/002_lifecycle.sql -f sql/003_guardrails.sql -f sql/004_admin.sql -f sql/006_execution.sql -f sql/007_audit.sql -f sql/local.sql
export SPRING_PROFILES_ACTIVE=local SERVER_ADDRESS=127.0.0.1
export ORBIT_OBJECT_ROOT="$(mktemp -d)" ORBIT_MOCK_ROOT="$(mktemp -d)"
export ORBIT_SERVICE_TOKEN="$(openssl rand -hex 32)"
export ORBIT_ADMIN_TOKEN="$(openssl rand -hex 32)"
export ORBIT_PLATFORM_TOKEN="$(openssl rand -hex 32)"
export ORBIT_AGENT_TOKEN="$(openssl rand -hex 32)"
export ORBIT_IDENTITY_TOKEN="$(openssl rand -hex 32)"
export ORBIT_URL=http://127.0.0.1:8080
python3 local/cloud.py &
mock_pid=$!
java -jar backend/target/orbit-0.0.1-SNAPSHOT.jar
kill "$mock_pid"
```

重启时沿用目录和凭证。多实例共享数据库、支持硬链接的私有对象目录和同一个模拟服务。已有 001 表的空业务环境顺序执行 002、003、004、006、007 和 local。已有 003 及业务数据的环境先执行一次 `sql/004_admin.sql`。Spring Modulith 自动管理本地事件日志表。请勿在已有模拟数据的库混用两套种子脚本。

旧库升级前，先确认业务系统已接管用户访问控制。停止旧实例，备份原有授权表，在对应的 Orbit schema 执行 [升级脚本](sql/005_business_users.sql) 清理旧表。新建库无需执行该脚本。主题、草稿、会话、任务和记忆不受影响。

已有管理控制台的库请先停写并备份数据库及对象目录，配置上述数据库环境变量，在仓库根目录执行 `python3 local/migrate_audit.py public "$ORBIT_OBJECT_ROOT"`，将 public 换成实际 schema。预览服务重启时自动执行同一升级。脚本补齐 006，校验独立审计对象和旧事件包的 SHA-256、编号与归属，再事务执行 [007](sql/007_audit.sql)。对象缺失或不匹配时先恢复原对象再重试。旧对象保留供事件回放，已升级库无需重跑 006。可用 `python3 local/audit_migration_check.py` 在临时 schema 验证升级。

旧主题沿用全局策略，旧全局版本默认禁止额外出站，工作目录可读写，最多 2 核、2048 MiB、128 个进程、999 个工作文件，违规时拒绝操作。原有并发与存储上限保留。

企业后端携带 `Authorization: Bearer <ORBIT_SERVICE_TOKEN>`，将当前登录用户的稳定编号写入 `X-User-Id`，覆盖终端传入的同名头。下面以 `alice` 为例，也可使用新的用户编号。Orbit 校验服务凭证和主题状态，按用户隔离会话、文件和记忆。

1. `POST /sessions` 发送 `{"topic_id":"finance"}`，取得 session_id。
2. `POST /sessions/{session_id}/runs` 发送 `{"input":"核对发票"}`，带新 Idempotency-Key，取得 run_id。重试沿用原键。
3. `GET /runs/{run_id}` 查询，`POST /runs/{run_id}/cancel` 请求停止。
4. `GET /runs/{run_id}/events/stream` 订阅。携 Last-Event-ID 续订。每次连接约 20 秒，在线和归档共用游标。断流后未收到终态应重连。
5. `GET /runs/{run_id}/events?after=0&limit=64` 返回可用事件区间、是否已经归档、当前页与是否还有下一页。传最后一条外部事件编号翻页。
6. 成功后从 `GET /runs/{run_id}/artifacts` 取得文件名、版本与交付状态，用 `GET /runs/{run_id}/artifacts/{artifact_id}` 下载。示例报告的编号为 `report`，无法安全解析的文件禁止下载。

### 管理与运行

手动启动后使用同源路径 `/admin/` 进入控制台，登录时填写 `ORBIT_ADMIN_TOKEN`。本地联调使用五个独立凭证，企业后端、管理端、身份回调、沙箱管理、引擎端口分别对应 SERVICE、ADMIN、IDENTITY、PLATFORM、AGENT。每个凭证至少 32 个字符，管理凭证留空时管理入口不可用。管理请求携带 `Authorization: Bearer <ORBIT_ADMIN_TOKEN>`，完整示例见 [管理接口联调](local/check.py)。

| 请求 | 用途 |
|---|---|
| `GET /admin/topics`、`GET /admin/topics/{topic}` | 管理目录、版本列表、草稿或当前配置 |
| `GET /admin/topics/{topic}/releases/{version}` | 查询不可变的历史版本与资源文件 |
| `POST /admin/topics/{topic}/draft`、`/publish`、`/discard` | 先保存完整草稿，再原子发布或放弃。新建省略 revision，编辑需携带当前修订号，冲突返回 409 |
| `GET /admin/policies` | 查询全局策略版本和生效、观察指针 |
| `POST /admin/topics/{topic}/releases` | 创建不可覆盖的主题资源与策略版本，配置镜像、技能、获准的 MCP 和资源上限 |
| `POST /admin/topics/{topic}/active` | 选择生效版本或回滚、管理主题开关。选择 observe 为 true 的版本只切换观察规则，保留原强制版本 |
| `POST /admin/policies`、`POST /admin/policies/{version}/test` | 登记全局规则并用样本预览判断 |
| `POST /admin/policies/{version}/execution_test` | 传入模拟操作 `probe`，可叠加主题 `execution` 和 `max_bytes`，返回 `allowed` 和 `violation_action` |
| `GET /admin/execution_observations?version=2` | 查询全局候选版本的执行命中汇总，传入 `topic_id` 时查询指定主题版本。只返回规则、预期动作和累计任务数 |
| `POST /admin/policies/active` | 选择生效版本，按需指定观察版本。全局和主题的禁用项合并，授权取交集、上限取较小值 |
| `POST /internal/verify` | 仅供已认证身份服务核对绑定。已发起派发但尚未确认运行时返回 409，其他拒绝不得按暂未就绪处理 |

`GET /runs/{run_id}` 分开报告执行状态、交付状态与故障摘要 `issue`。收到引擎终态后先进入 SAVING，事件缺口记录为 EVENT_GAP，保存或提交失败时保留占用并重试。EXECUTION_UNKNOWN 表示继续核实原任务，禁止重新发起业务操作。检查通过、事件连续且快照已提交后再交付最终事件。

### 默认 Mock 模式的实现边界

- 两段 HTTP 与 SSE 使用真实网络。内部 SSE 约定用 Last-Event-ID 和 through 指定左开右闭的连续区间，引擎发送到 through 后关闭本次响应。Orbit 持续查询并续订，先确认首条启动事件，每批缺口从上次安全位置补读。该约定须与真实 dsh-agent 联调。模拟服务按沙箱编号分目录，将引擎会话编号映射为 Orbit 会话编号。模型输出用固定样例，身份回调和 MCP 用本地替身。执行护栏通过虚拟操作、模拟用量和文件清单验证拒绝、取消与审计。沙箱不执行 Shell，不提供操作系统级隔离。沙箱与 Run 联合核验、工具权限、网络出口、资源上限和真实引擎仍需按架构指南联调。
- COS 使用私有目录模拟，文件按内容摘要保存，按清单增量读取历史与工作区。缺失的路径表示删除。最终清单校验后保留保存回执，重建只读 PostgreSQL 已提交的快照。运行检查点独立于终态快照。文本合并后统一检查，外部 SSE 只交付检查后的内容。业务事件包仅包含事件。审计永久保存在 PostgreSQL。
- 管理控制台发布时在同一事务登记版本并切换指针，原有单资源接口仍可分开登记和切换。主题规则支持字面匹配与观察模式，强制凭证检查始终生效。本地记忆提取按“记住：”“我偏好”“我的工作习惯是”“我的业务背景是”识别明确陈述。完成事件只传 Run 编号，异步提取后按主题和用户独立发布。热复用沿用已加载版本，下次创建沙箱时按最新策略重新过滤。
- 失联保留绑定并停止换票。对无法恢复的 UNKNOWN 实例，管理员必须先独立确认旧沙箱已终止并核实业务结果，再调用数据库过程 `resolve_lost_run(run_id, sandbox_id, 首个缺失序号或 NULL, 终止证据, 业务结果)`。该过程保留原记录和上次快照，发布失败事件。

### 验收入口

更新控制台后先重新构建前端和 JAR。`npm --prefix admin test` 校验编辑逻辑。`python3 local/check.py` 默认运行全部服务端场景。浏览器测试单独执行，先在 admin 目录运行 `npx playwright install chromium`，再回仓库根目录运行 `python3 local/check.py --only browser`。定位失败时追加 `--only` 和下表中的单组参数。每次运行使用独立测试数据，模拟服务只绑定回环地址。

| 参数或测试类 | 主要断言 |
|---|---|
| `OrbitFlowTests` | 新用户首次使用、伪造身份、跨用户访问、幂等冲突、并发受理、策略不可用、上传成功后数据库提交失败、主题停用与重试 |
| `EventStreamTests` | 终态恰好在两次读取间提交，首次交付与补发一致 |
| `SnapshotStoreTests` | 非法路径拒绝、不可变对象复用和清单校验 |
| `handoff`、`restart`、`partial` | 在受理后、引擎回执丢失后、分片之间终止节点。接管不重复执行，首张票需等运行状态确认 |
| `races`、`cancel` | 双节点初始化和受理竞争、同用户并行、迟到取消、派发途中取消、主题停用时关闭活跃订阅 |
| `tail`、`unknown` | 终态先于最后两条事件、未知业务结果保持占用 |
| `platform`、`memory` | 两类端口凭证隔离、增量传输、删除与重建、同用户不同会话的记忆版本、跨用户和跨主题隔离 |
| `console` | 管理鉴权、草稿与冲突保护、发布、资源分发、目标交集、文件恢复和回滚 |
| `execution` | 沙箱授权交集、文件权限、用量上限、候选观察、违规停止、回滚和运行中收紧 |
| `browser` | 从管理页面创建主题、上传目录、在 MCP 服务内配置换票程序、测试执行护栏、发布及回滚 |
| `admin`、`policy`、`audit` | 策略预览、观察、发布与回滚、输入拒绝和执行拦截的审计查询 |
| `scenario` | 脱敏与历史、文件下载、换票声明错配、失联与回收、归档复查、人工结案 |

本地管理接口通过 Mock 或 Edvabe 提供，路径和凭证不能用于腾讯云。国际站 AGS 的 E2B 兼容 SDK、真实镜像和进程、企业网络与沙箱与 Run 联合核验等仍按[外部依赖验证](docs/architecture.md#外部依赖验证)逐项实测。
