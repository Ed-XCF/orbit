# orbit
An enterprise-grade AI agent platform for session management, task orchestration, sandboxed execution, and security guardrails.

## 开发入口

实现 Orbit 前先读 [架构与实现指南](docs/architecture.md)。文档包含组件边界、接口与状态转换、沙箱目录、故障恢复和验收场景。

## 后端骨架

后端位于 `backend/`，Maven 坐标为 `io.github.orbit:orbit`，根包为 `io.github.orbit`。
当前锁定 Java 25、Spring Boot 4.0.8、Spring Modulith 2.0.8、Spring Data JDBC、PostgreSQL 18 和 springdoc 3.0.3。
工程约束沿用团队通用规范 tech-okf，业务与运行设计见架构稿。

| 模块 | 职责 |
|---|---|
| `topic` | 主题、成员、资源版本、用户记忆 |
| `session` | 会话、Run、幂等受理、执行状态、事件交付 |
| `sandbox` | AGS 绑定与生命周期、引擎通信、文件快照与恢复 |
| `guardrail` | 策略、输入输出检查、执行约束与审计 |

各模块以 `package-info.java` 声明，当前均为零跨模块依赖。新增调用时按需声明，禁止循环依赖。
共享技术件平铺根包。模块目前只有边界声明，尚无业务 Controller、Service、表或外部适配器。

### 构建和运行

安装 JDK 25，设置 `JAVA_HOME` 后执行：

```sh
cd backend
./mvnw verify
```

测试无需数据库，覆盖模块集合与边界、审计时间精度、异步 MDC 传播、请求校验错误、语言协商及 OpenAPI 命名。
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
- OpenAPI：`/api-docs`；Swagger UI：`/docs`。当前没有业务接口。
- JSON 使用 snake_case，时刻使用 UTC，审计时间收敛至微秒。
- 错误统一为 `{"detail":"…"}`，不返回异常原文。错误语言按规范协商 `zh/id/en`，缺省 `id`。
- 所有请求带 `X-Request-ID`，异步执行器传播并清理 MDC。

从仓库根目录构建镜像：

```sh
docker build -t orbit:local .
```

镜像以非 root 用户运行；部署时注入上述数据库配置。健康、指标和文档入口目前未配置访问认证，
此骨架仅供开发验证；接入企业认证与网络访问控制后再部署到业务环境。

### 本轮范围

已建立共享审计、时钟、错误出口、链路、异步执行器、出站 HTTP 基建及 OpenAPI 配置。
出站基建禁用自动重试，正式 AGS 与引擎客户端另行接入；内部 SSE 的长连接超时届时单独设计。
springdoc 3.0.3 的 schema 自省仍使用 Jackson 2；仅 `SpringDocConfiguration` 使用该依赖，
应用请求响应使用 Boot 4 的 Jackson 3。schema 的 snake_case 已有独立测试。
并发协调沿用 Orbit 已定的 PostgreSQL 方案，未引入 Redis 锁。
尚无运维执行动作，因此暂不引入 Spring Shell；没有跨域事件消费者，因此暂不引入事件持久化。
业务号生成器、正式业务时间 JDBC 转换与驱动前精度检查随首个持久化纵切实现。

架构稿中的 camelCase 报文属于此前建议契约；正式外部接口落地时需按 tech-okf 对齐为 snake_case。
本轮保留架构稿原文，未将示例当成已发布接口。
