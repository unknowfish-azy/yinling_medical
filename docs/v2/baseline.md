# Phase 0 · 工程基线报告

> 审计对象：GitHub `main` 分支，SHA `26949f7cbe41c8f0d3f79d79ad0ab8b0358b5a10`（2026-12-06 锁定）。
> 本报告只读产出，未改动仓库代码、未连接线上数据库、未提交或推送。
> 标注约定：`事实` = 本轮直接读到代码/配置可复核；`待补证` = 需要线上环境或运维口径确认，不得据此臆断。

## 1. 仓库与版本基线

| 项 | 值 | 证据 |
| --- | --- | --- |
| 后端框架 | Spring Boot 3.3.5 | `pom.xml:10` |
| JDK | 17 | `pom.xml:21` |
| 项目版本 | 1.0.0-SNAPSHOT | `pom.xml:16` |
| ORM | MyBatis-Plus 3.5.7 | `pom.xml` 依赖段 |
| JWT | jjwt 0.12.6 | `pom.xml:83` |
| 数据库迁移 | Flyway，`src/main/resources/db/migration` | `application.yml:34-44` |
| 前端框架 | Vue 3.5.13 + Vite 6.0.7 + Element Plus 2.9.3 | `ylysh-web/package.json` |
| 前端测试 | vitest ^3.2.4（实测 3.2.7）+ happy-dom 21.0.4 | `ylysh-web/package.json` |
| 包类型 | `"type": "module"` | `ylysh-web/package.json` |
| Node 基线 | CI 固定 Node 20 | `.github/workflows/ci.yml:73-78` |

## 2. 构建与测试基线

### 2.1 本地命令

- 后端：`mvn -B --no-transfer-progress test`（CI 同命令，`.github/workflows/ci.yml:28`）。
- 前端单测：`npx vitest run`（CI 同命令，`.github/workflows/ci.yml:86`）。
- 前端构建：`npm run build`（`package.json` scripts），CI 在 `.github/workflows/ci.yml:89`。
- 前端辅助门禁：`npm run a11y:check`、`npm run visual:check`、`npm run test:scroll`（`package.json`）。

### 2.2 基线结论

- `事实`：CI 流水线包含 4 个 job——后端编译与单测、智能体基线评测门禁、前端单测+构建、无障碍门禁。**没有任何部署 job**（`.github/workflows/ci.yml` 全文仅 `backend`/`agent-baseline`/`frontend`/`a11y`）。
- `事实`：后端 CI 在编译前执行 `scripts/p0-feature-status.ps1 -Check`（`.github/workflows/ci.yml:17`），前端无等价门禁脚本。
- `事实`：智能体基线评测 `BaselineEvaluationTest` 带 `-Dbaseline.gate=true`，门禁失败会阻断构建（`.github/workflows/ci.yml:54`）。
- `事实`：前端单测目录 `ylysh-web/tests/` 下有 35 个测试文件 + `helpers/`、`visual/` 两个子目录（本轮 `ls` 结果）。
- `待补证`：后端 `mvn test` 本轮未重跑，最新全绿结果以 CI 为准；前端全量 36 文件/446 用例通过为上一轮会话实测，本轮未重跑。

## 3. 部署路径现状

仓库内并存三套部署口径，彼此不同步：

| 路径 | 用途 | 证据 |
| --- | --- | --- |
| 根 `docker-compose.yml` | 本地/开发编排 | 仓库根 |
| `.deploy/server/docker-compose.yml` + 手工 SQL | 生产服务器手工部署 | `.deploy/server/` |
| `deploy/huawei-cloud/` | 华为云 K8s 编排 | `deploy/huawei-cloud/` |

- `事实`：生产文档口径称 Flyway 版本为 31，而仓库迁移已到 V40（见 `flyway-environments.md`）。
- `事实`：CI 无部署步骤，发布依赖人工执行。
- `待补证`：线上实际 `flyway_schema_history` 版本、当前镜像 tag、运行中的交互。

## 4. 发布阻断项（Phase 0 结论）

1. `事实`：SOS 触发接口 `POST /api/emergency/sos` 在拦截器中完全放行，且控制器未做限流、设备身份校验、来源审计（详见 `sos-security-review.md`）。这是**安全边界未闭合**项，Phase 1 前必须给出专项方案，但不得简单取消免登录。
2. `事实`：生产文档与仓库迁移版本存在 31 vs 40 的口径差，迁移前必须核对线上 `flyway_schema_history`。
3. `事实`：前端 `careModes.js` 是纯 localStorage 演示配置，无服务端策略，无法承载多人群业务（详见 `guardian-ui-inventory.md`）。
4. `事实`：无集成测试 / E2E / 部署门禁，V2.0 双空间改造只能靠单测 + 手工回归兜底，需补 Phase 0 回归基线（见 `regression-baseline.md`）。
5. `待补证`：线上数据库版本、旧业务真实交互、AtomGit 比对结果。

## 5. 兼容底线

- 老人端登录态与家属端分离存储（`ylysh-web/src/utils/auth.js:6-7`），老人端 token 通过 `Authorization: Bearer` 传递（`ylysh-web/src/api/request.js:80-86`）。
- 老人端接口集合由后端 `isElderApi` 与前端 `isElderApi` 双向定义，两处必须同步，否则会出现「前端发老人 token / 后端判家属接口」的错位（`AuthInterceptor.java:149-155`、`request.js:7-14`）。
- 任何 V2.0 改造不得让既有家属端 `/api/**` 业务接口改变语义或收窄权限，直到 CareSubject 适配层落地并灰度验证。
