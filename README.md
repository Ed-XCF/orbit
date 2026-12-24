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
共享技术件平铺根包。首条执行链路在 blackbox 环境开放。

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
- OpenAPI：`/api-docs`；Swagger UI：`/docs`。业务接口仅在 blackbox 环境开放。
- JSON 使用 snake_case，时刻使用 UTC，审计时间收敛至微秒。
- 错误统一为 `{"detail":"…"}`，不返回异常原文。错误语言按规范协商 `zh/id/en`，缺省 `id`。
- 所有请求带 `X-Request-ID`，异步执行器传播并清理 MDC。

从仓库根目录构建镜像：

```sh
docker build -t orbit:local .
```

镜像以非 root 用户运行；部署时注入上述数据库配置。健康、指标和文档入口目前未配置访问认证，
当前版本仅供开发验证；接入企业认证与网络访问控制后再部署到业务环境。

### Blackbox 本地联调

使用空的 PostgreSQL 18 数据库。先从仓库根目录执行以下命令，数据库连接由本地 libpq 环境提供，指向与 JDBC 一致的库。两个脚本仅在初始化时执行一次。

```sh
psql -v ON_ERROR_STOP=1 -f sql/001_orbit.sql -f sql/blackbox.sql
cd backend
export SPRING_PROFILES_ACTIVE=blackbox
export ORBIT_OBJECT_ROOT="$(mktemp -d)"
export ORBIT_SERVICE_TOKEN="$(openssl rand -hex 32)"
./mvnw spring-boot:run
```

保留同一对象目录和服务凭证供重启使用。目录需支持硬链接，仅服务进程可访问。多个进程联调需共用数据库和对象目录。服务凭证至少 32 字符，只交给可信后端。模拟成员为 finance 主题的 alice 和 bob。请求携带 `Authorization: Bearer <服务凭证>` 和 `X-User-Id: alice`。

1. `POST /sessions` 发送 `{"topic_id":"finance"}`，取得 `session_id`。
2. `POST /sessions/{session_id}/runs` 发送 `{"input":"核对发票"}`，带新 `Idempotency-Key`，取得 `run_id`。重试沿用原键。
3. `GET /runs/{run_id}` 查询，`POST /runs/{run_id}/cancel` 请求停止。
4. `GET /runs/{run_id}/events/stream` 订阅。按最后收到的 `id` 携 `Last-Event-ID` 重连。连接最长约 20 秒，结束前未收到终态应续订。
5. 成功后从 `GET /runs/{run_id}/artifacts/report` 下载脱敏文本。

在 backend 目录设置前述数据库环境变量后运行 `ORBIT_INTEGRATION=true ./mvnw verify`。集成测试在独立随机 schema 内初始化并清理数据，连接用户需有建 schema 权限。CI 使用 PostgreSQL 18 自动运行。

### 实现边界

模拟引擎由数据库记录驱动，输出固定的虚构账号。每个 Run 保存本地不可变 JSON 快照，记录输入、模拟报告和父版本。下一轮校验上一版本。外部事件全量保留在 PostgreSQL。护栏只演示简单凭证拦截、账号脱敏与主题输出禁用，禁止用真实业务数据联调。

真实 AGS、dsh-agent 内部 HTTP/SSE、企业身份换票、MCP、主题资源及记忆、执行隔离、真实文件树恢复、对象存储和归档仍需后续实现与联调。默认环境关闭模拟接口和调度。架构稿的建议报文在此版本采用 snake_case 字段与大写状态枚举。
