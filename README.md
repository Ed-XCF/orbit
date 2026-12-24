# orbit
An enterprise-grade AI agent platform for session management, task orchestration, sandboxed execution, and security guardrails.

## 开发入口

实现 Orbit 前先读 [架构与实现指南](docs/architecture.md)。文档包含组件边界、接口与状态转换、沙箱目录、故障恢复和验收场景。

## 后端

后端位于 `backend/`，Maven 坐标为 `io.github.orbit:orbit`，根包为 `io.github.orbit`。
当前锁定 Java 25、Spring Boot 4.0.8、Spring Modulith 2.0.8、Spring Data JDBC、PostgreSQL 18 和 springdoc 3.0.3。
工程约束沿用团队通用规范 tech-okf，业务与运行设计见架构稿。

| 模块 | 职责 |
|---|---|
| `topic` | 主题、成员、资源版本、用户记忆 |
| `session` | 会话、Run、幂等受理、执行状态、事件交付 |
| `sandbox` | AGS 绑定与生命周期、引擎通信、文件快照与恢复 |
| `guardrail` | 策略、输入输出检查、执行约束与审计 |

各模块以 `package-info.java` 声明，当前由 session 编排 topic、sandbox、guardrail。新增调用时按需声明，禁止循环依赖。
共享技术件平铺根包。本地联调使用 local 配置。

### 构建和运行

安装 JDK 25，设置 `JAVA_HOME` 后执行：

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

沙箱目标为腾讯云 AGS，管理端按架构稿采用 E2B 兼容接口。目标地域的国际站开通资格、自定义镜像、内网路径、身份凭据与隔离能力都待实测。当前只提供本地替身，未接入云账号。地域未定，不预填任何云端地址。

### 本地联调

准备 JDK 25、Python 3.10 以上、psql 和 PostgreSQL 18。设置上述三个数据库变量，数据库用户需有创建 schema 的权限。从仓库根目录执行

```sh
ORBIT_INTEGRATION=true backend/mvnw -f backend/pom.xml verify
python3 local/check.py
```

第一条使用 simulation 配置做确定性测试。第二条创建随机 schema、对象目录和短期测试凭证，启动 Orbit 与独立 HTTP 服务，使用回环端口 18981 和 18982。结束后清理测试环境。只使用虚构数据。

需要保留环境时，在空库按顺序执行以下命令。先确保 psql 与 JDBC 指向同一数据库。

```sh
psql -X -v ON_ERROR_STOP=1 -f sql/001_orbit.sql -f sql/002_lifecycle.sql -f sql/local.sql
export SPRING_PROFILES_ACTIVE=local SERVER_ADDRESS=127.0.0.1
export ORBIT_OBJECT_ROOT="$(mktemp -d)" ORBIT_MOCK_ROOT="$(mktemp -d)"
export ORBIT_SERVICE_TOKEN="$(openssl rand -hex 32)"
export ORBIT_AGENT_TOKEN="$(openssl rand -hex 32)"
export ORBIT_IDENTITY_TOKEN="$(openssl rand -hex 32)"
export ORBIT_URL=http://127.0.0.1:8080
python3 local/cloud.py &
mock_pid=$!
java -jar backend/target/orbit-0.0.1-SNAPSHOT.jar
kill "$mock_pid"
```

重启时沿用目录和凭证。多实例共享数据库、支持硬链接的私有对象目录和同一个模拟服务。已有 001 表的空业务环境只需执行 002 和 local。请勿在已有模拟数据的库混用两套种子脚本。

企业后端携带 `Authorization: Bearer <ORBIT_SERVICE_TOKEN>` 与 `X-User-Id: alice`。联调成员为 finance 下的 alice、bob 和 contracts 下的 alice。

1. `POST /sessions` 发送 `{"topic_id":"finance"}`，取得 session_id。
2. `POST /sessions/{session_id}/runs` 发送 `{"input":"核对发票"}`，带新 Idempotency-Key，取得 run_id。重试沿用原键。
3. `GET /runs/{run_id}` 查询，`POST /runs/{run_id}/cancel` 请求停止。
4. `GET /runs/{run_id}/events/stream` 订阅。携 Last-Event-ID 续订。每次连接约 20 秒，在线和归档共用游标。断流后未收到终态应重连。
5. 成功后从 `GET /runs/{run_id}/artifacts/report` 下载脱敏文本。

### 本地实现边界

- 两段 HTTP 与 SSE 使用真实网络。模拟服务按沙箱编号分目录，将引擎会话编号映射为 Orbit 会话编号。模型输出用固定样例，身份回调和 MCP 用本地替身。执行护栏通过虚拟文件访问和网络请求验证拒绝与审计。沙箱不执行 Shell，不提供操作系统级隔离。工作负载证明、工具权限、网络出口、资源上限和真实引擎仍需按架构指南联调。
- 对象存储用本地不可变 JSON 模拟，整包保存历史和工作文件。运行检查点独立于终态快照。文本合并后统一检查，外部 SSE 只交付检查后的内容。归档包含事件和关联审计，未受理请求的审计保留在 PostgreSQL。
- 管理员在事务中插入完整的 orbit_release 版本，再更新 orbit_topic.policy_version。回滚时指向旧版本。主题规则支持字面匹配与观察模式，强制凭证检查始终生效。本地记忆提取按“记住：”“我偏好”“我的工作习惯是”“我的业务背景是”识别明确陈述，在下次创建沙箱时加载。
- 失联保留绑定并停止换票。对无法恢复的 UNKNOWN 实例，管理员必须先独立确认旧沙箱已终止并核实业务结果，再调用数据库过程 `resolve_lost_run(run_id, sandbox_id, 首个缺失序号或 NULL, 终止证据, 业务结果)`。该过程保留原记录和上次快照，发布失败事件。
