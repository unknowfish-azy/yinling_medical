# A. 工程与基础设施审计

> 仓库：`e:\ICT\Medical`（本地） / `https://github.com/unknowfish-azy/yinling_medical`
> 基线：分支 `main`，HEAD `26949f7`（审计开始时），远端 `github/origin/server` 三个 remote
> 方法：只读实读源码、配置、迁移脚本、CI 工作流；本阶段未修改任何业务代码
> 状态口径：已实现 / 部分实现 / 仅有前端展示 / 仅模拟数据 / 尚未实现 / 无法确认

## 0. 结论摘要

| 子域 | 状态 | 优先级最高问题 |
| --- | --- | --- |
| Maven 依赖 | 已实现 | Redis/链路追踪「配而不用」（P2） |
| Spring 配置 | 部分实现 | dev 空密码+debug 日志入库（P1）；prod 配置不入库（P1） |
| Flyway 迁移 | 部分实现 | 40 个迁移仅 4 个回滚脚本（P1）；V32 缺 `IF NOT EXISTS`（P1） |
| 日志与异常 | 已实现 | 无异步 appender、审计失败即丢（P1） |
| Docker/部署 | 部分实现 | 镜像默认 dev、构建跳测试、证据文件无持久化（P1） |
| CI/CD | 已实现 | 工具安全 100 项可缺失仍通过（P2） |
| 密钥管理 | 部分实现 | dev JWT 默认密钥入库、私钥文件在工作区（P1） |
| 第三方能力 | 部分实现 | 华为云/LLM/MCP 默认降级；对象存储尚未实现 |

## 1. Maven 依赖与版本（已实现）

证据：`pom.xml`

- 坐标 `com.yinling:yinling-medguard:1.0.0-SNAPSHOT`，parent `spring-boot-starter-parent:3.3.5`，`<java.version>17</java.version>`。
- 关键依赖：`mybatis-plus-spring-boot3-starter:3.5.7`、`mysql-connector-j`（BOM）、华为云 `huaweicloud-sdk-core/sis/ocr/moderation:3.1.221`、`jjwt-*:0.12.6`、`springdoc-openapi-starter-webmvc-ui:2.6.0`、`flyway-core`+`flyway-mysql`、`shedlock-*:5.16.0`、`spring-boot-starter-data-redis`、`spring-boot-starter-aop`、`micrometer-tracing-bridge-otel`、`actuator`+`micrometer-registry-prometheus`、Testcontainers（test）、Lombok（optional）。
- 未引入 knife4j、未引入 langchain4j；接口文档用 springdoc，大模型为自研客户端。
- 问题：
  - `spring-boot-starter-data-redis` 已引入，但 `application.yml` 默认 `app.shared-state=memory`，Redis 实际未启用（P2）。
  - `micrometer-tracing-bridge-otel` 默认 `TRACING_ENABLED=false`，属配而不用（P2）。
  - 未见依赖收敛/无用依赖检查（dependency:analyze）纳入 CI（P2）。
- 建议：补 `docs/v2/audit` 同级的依赖说明，或清理未启用依赖。

## 2. Spring Boot 配置（部分实现）

证据：`src/main/resources/application.yml`、`application-dev.yml`、`application-prod.yml`、`application-eval.yml`

- `application.yml`：`spring.profiles.active: dev`、`server.port: 8080`、multipart `20MB/20MB`、`task.scheduling.pool.size:1`、Flyway `enabled:true` / `baseline-on-migrate:true` / `baseline-version:1` / `validate-on-migrate:true` / `table:flyway_schema_history`；`jwt.secret` 有 dev 默认值；`agent.llm.enabled:false`；`eda.worker.enabled:true`；`app.shared-state:memory`；`app.cors.allowed-origins:http://localhost:5173,...`；actuator 暴露 `health,info,metrics,prometheus`，`health.show-details:always`。
- `application-dev.yml`：`jdbc:mysql://localhost:3306/ylysh_db`、`username:root`、`password:` 空、`logging.level.com.example.ylysh:debug`。
- `application-eval.yml`：端口 8081、库 3307、`agent.llm.enabled:false`、EDA worker/watchdog 关闭、`iot.signature.required:false`。
- `application-prod.yml`：**未被 git 跟踪**（`.gitignore` 命中），`DB_URL/DB_USERNAME/DB_PASSWORD` 无默认值，`JWT_SECRET` 缺失即启动失败，`SWAGGER_ENABLED:false`。
- 问题：
  - prod 配置不入库 → CI/审计无法复现生产基线（P1）。
  - dev 空密码 + debug 级日志，敏感信息易入 stdout（P1）。
  - CORS 白名单硬编码 localhost，生产需外部化（P1）。
  - `application-local.yml` 不存在（仅见 `application-local.yml` 被 ignore 的规则）。
- 建议：新增 `application-prod.example.yml`（占位）入库；dev 日志级别改为 info；CORS 走环境变量。

## 3. 数据库迁移与 Flyway（部分实现）

证据：`src/main/resources/db/migration/`（40 个脚本）、`db/rollback/`（4 个脚本）、`docs/v2/flyway-version-audit-report.md`

- 版本：V1 baseline（建 18 表）→ V40；基本采用 `CREATE TABLE IF NOT EXISTS`。
- 例外：`V32__medication_plan_versioning.sql` 的 `CREATE TABLE medication_plan_version` 未加 `IF NOT EXISTS`，重复执行会报错（P1）。
- 演进痕迹：`V21__rehearsal_live_room.sql` 建表，`V22__drop_rehearsal_room.sql` 又删除，属真实「先上后下」变更，未发现同表重复建表。
- 回滚覆盖：`db/rollback/` 仅 `V14__eda_task_runtime`、`V15__eda_evolution`、`V34__operation_idempotency`、`V35__caregiver_authorization`；`docs/db/rollback/` 另有 U32/U33/U36/U37 手工 undo。**36/40 迁移无回滚脚本**（P1）。
- 校验：`src/test/.../migration/FlywayMigrationTest.java` 用 Testcontainers(`mysql:8.0`)，`disabledWithoutDocker=true`，无 Docker 时静默跳过，仅断言 7 张关键表。
- 其他：`.deploy/server/r1_deploy.sh` 硬编码 `EXPECTED_FLYWAY=31`，与当前 V40 不一致，部署 preflight 会误报（P1）。
- 建议：补齐关键破坏性迁移的 `U` 脚本；修正部署脚本期望版本；`FlywayMigrationTest` 增加全量表结构断言。

## 4. 日志与异常处理（已实现）

- `src/main/resources/logback-spring.xml`：仅定义 CONSOLE/FILE pattern（含 `%X{traceId}`），滚动策略在 `application-prod.yml` 以 `logging.logback.rollingpolicy.max-file-size:50MB`、`max-history:14` 配置；无异步 appender。
- 全局异常：`src/main/java/com/example/ylysh/common/GlobalExceptionHandler.java`，`@RestControllerAdvice`，覆盖 `BindException`、`ConstraintViolationException`、参数/请求体错误、`NoResourceFoundException/NoHandlerFoundException`(404)、`ResponseStatusException`(保留 401/403/429)、`Exception` 兜底。
- 问题：审计/通知失败仅 `log.warn`（见 B、G 文档），无 ERROR 告警链路（P1）；traceId 未与审计表关联（P2）。

## 5. Docker 与部署（部分实现）

证据：`Dockerfile`、`docker-compose.yml`、`nginx.conf`、`deploy/huawei-cloud/`、`.deploy/`（未跟踪）

- `Dockerfile` 四段式：`web-build(node:20-alpine)` → `api-build(maven:3.9-eclipse-temurin-17, mvn -DskipTests package)` → `api(eclipse-temurin:17-jre)` → `web(nginx:1.27-alpine)`。
- 问题：api 段硬编码 `SPRING_PROFILES_ACTIVE=dev`；构建期 `-DskipTests`；compose 中 MySQL root 空密码；api/worker 无 healthcheck（P1）。
- `docker-compose.yml` 仅适用 dev/演示，无 prod profile。
- `nginx.conf`：安全响应头、SPA fallback、`/backend/` 反代 `api:8080`、SSE 缓冲关闭、`client_max_body_size 20m`；无 HTTPS（注释指向 `.deploy/server/web/nginx-https.conf.example`）。
- `deploy/huawei-cloud/`：K8s/CCE 清单 00-ConfigMap(`SPRING_PROFILES_ACTIVE:"prod"`)、01-secret.example、02-api(replicas 2)、03-worker(replicas 2 + HPA 1-6)、04-ingress(host `yinling-mygpt.com`)；README 明确 **OBS 对象存储未接入**，照片/语音落本地盘，容器重启丢证据（P1）。
- `.deploy/`（被 ignore，未跟踪）含 `id_ed25519` 私钥、`server/r1_deploy.sh`、离线 Maven 工具链。
- 启动脚本：`scripts/start-app.ps1|sh`（env 文件 + `tools/DbCheck.java` 预检）、`mcp-smoke.sh`、`eda-smoke.sh`。

## 6. CI/CD（已实现）

证据：`.github/workflows/ci.yml`、`.github/workflows/agent-evaluation.yml`

- `ci.yml`：push/PR 到 main/master；job：
  - `backend`：`scripts/p0-feature-status.ps1 -Check` → setup-java17 → `mvn -B test` → 上传 surefire。
  - `agent-baseline`：`mvn -Dtest=BaselineEvaluationTest -Dbaseline.gate=true test`。
  - `frontend`：`npm ci` → `npx vitest run` → `npm run build`。
  - `a11y`：playwright chromium → build → `npm run a11y:check`。
- `agent-evaluation.yml`：按 `docs/agent-evaluation/**` 与 agent 代码/测试路径过滤触发 + `workflow_dispatch`；`dataset` job 跑 `scripts/agent-eval/validate_dataset.py --root docs/agent-evaluation/v1 --check-manifest --allow-missing-tool-suite`；`route-regression` job 跑 `mvn -Dtest=AgentDatasetRouteRegressionTest test`。
- 问题：`--allow-missing-tool-suite` 使「工具安全 100 项」缺失时仅 warning，不阻断（P2）；无 JaCoCo/覆盖率阈值（P2）。

## 7. 密钥与环境变量管理（部分实现）

- `git ls-files` 确认：`.env`、`application-prod.yml` 未跟踪；`.gitignore` 排除 `.env`、`.env.*`、`scripts/env*`（放行 `*.example`）、`application-local.yml`、`application-prod.yml`、`config/application-dev.yml`、`.deploy/`。
- 跟踪的 `scripts/env.example`、`env.prod.example`、`env.dev.example` 等全为占位值（`change-me-*`、`replace-with-*`），安全。
- 硬编码：`application.yml` 的 dev JWT 默认密钥入库（P1）；`DemoDataInitializer.java` 用 `BCryptPasswordEncoder.encode("123456")` 生成演示账号（设计如此，但需文档标注）。
- 未在跟踪的 yml/java 中发现真实华为云 AK/SK 或 DB 口令；华为云凭证一律 `${HUAWEI_AK:}/${HUAWEI_SK:}`。
- 风险：工作区存在未跟踪私钥 `.deploy/id_ed25519` 与本地 `.env`；一旦误 `git add -f` 即泄露（P1）。

## 8. 第三方服务与外部依赖（部分实现）

- 华为云：`service/HuaweiCloudService.java`（SIS TTS/ASR，懒加载 SisClient，未配 AK/SK 仅 warn）、`service/HuaweiOcrService.java`（OCR）、`service/ModerationService.java`（内容审核；个人账户未开通时回退本地 `NEGATIVE_WORDS` 负面词表）。
- 大模型：`service/LlmClientService.java` + `LlmProperties` + `LlmProviderChain.java`，OpenAI 兼容/MaaS，`agent.llm.enabled=false`，主/备端点、`least-inflight` 路由、熔断（`circuit.failure-threshold:2`）。
- MCP：`agent/McpProtocol.java`、`agent/McpServerService.java`（JSON-RPC `initialize/ping/tools/list/tools/call`，强制 elderId 绑定、写操作 `confirm=true`、审计）、`controller/McpController.java`。
- 短信：`huawei.sms.enabled:false`，回退留痕模拟。
- IoT：HMAC 签名（`iot.signature.required`，eval 环境关闭）。
- 对象存储：**尚未实现**（`deploy/huawei-cloud/README.md` 明示 OBS 未接入）。

## 9. 风险清单（按优先级）

| 编号 | 问题 | 证据 | 优先级 |
| --- | --- | --- | --- |
| A-R1 | 工作区私钥/本地 .env 未跟踪但存在，误提交即泄露 | `.deploy/id_ed25519`、`.env` | P1 |
| A-R2 | dev 空密码 + debug 日志 + dev JWT 默认密钥入库 | `application-dev.yml`、`application.yml` | P1 |
| A-R3 | prod 配置不入库，生产基线不可复现 | `.gitignore`、`application-prod.yml` | P1 |
| A-R4 | 36/40 迁移无回滚脚本 | `db/rollback/` | P1 |
| A-R5 | 部署脚本 `EXPECTED_FLYWAY=31` 与 V40 不一致 | `.deploy/server/r1_deploy.sh` | P1 |
| A-R6 | 生产证据文件无持久化（OBS 未接入） | `deploy/huawei-cloud/README.md` | P1 |
| A-R7 | Redis/链路追踪配而不用 | `application.yml` | P2 |
| A-R8 | CI 无覆盖率阈值、工具安全集可缺失 | `.github/workflows/*` | P2 |

## 10. 对 Phase 1 的输入

- Phase 1（双空间前端体验）**不应**触碰部署与密钥配置，仅在前端消费既有接口。
- 建议 Phase 1 顺带修复低风险项：`ylysh-web/src/api/request.js` 补 `/api/evidence/` 老人 token 分支（与后端 `isElderApi` 对齐）。
- 其余基础设施问题（A-R1~A-R6）建议作为独立「工程加固」任务，在 Phase 2 之前或并行评审，避免与前端改造混提交。
