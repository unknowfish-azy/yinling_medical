# Phase 0 · 回归基线

> 目标：明确 V2.0 改造必须保持通过的旧功能与门禁，避免重构引入回归。

## 1. 前端测试资产

- 测试文件：`ylysh-web/tests/` 下 35 个 `*.test.js` + `helpers/`（Mock 工厂与文档）+ `visual/`（视觉基线）。
- 与 Guardian 直接相关：`guardian-space.test.js`、`guardian-mode-settings.test.js`、`care-modes.test.js`、`offline-sos.test.js`、`privacy-consent.test.js`、`voice-picker.test.js`、`browser-speech.test.js`、`speech-queue.test.js`、`lip-sync.test.js`、`wake-word.test.js`、`agent-avatar.test.js`。
- Mock 工厂：`tests/helpers/guardian-mocks.js`（28 导出，138 用例，覆盖率 100%，上一轮实测）。
- 上一轮全量：36 文件 / 446 用例通过（`npx vitest run`）。`待补证`：本轮未重跑。
- 视觉基线：`npm run visual:check` 依赖 Playwright Chromium；CI 的 a11y job 会安装浏览器（`.github/workflows/ci.yml:94-98`），本地若未装浏览器会失败。

## 2. 后端测试资产

- 目录：`src/test/java/com/example/ylysh/...`（含 `BaselineEvaluationTest`、`AgentMcpControllerTest`、`MockBean 集成测试` 等）。
- 门禁：CI 运行 `mvn -B --no-transfer-progress test`（`.github/workflows/ci.yml:28`）。
- 基线评测：`BaselineEvaluationTest` 带 `-Dbaseline.gate=true`，用于智能体行为门禁（`.github/workflows/ci.yml:35-62`）。
- `待补证`：后端用例总数与最新全绿结果本轮未重跑。

## 3. CI 门禁清单

| Job | 作用 | 证据 |
| --- | --- | --- |
| `backend` | Maven 编译 + 单测 + P0 特性状态检查 | `ci.yml:10-29` |
| `agent-baseline` | 智能体基线评测门禁 | `ci.yml:31-67` |
| `frontend` | vitest + 构建 | `ci.yml:69-91` |
| `a11y` | 无障碍检查 | `ci.yml:93-108` |

- `事实`：无集成测试 job、无 E2E job、无部署 job。
- `事实`：`backend` 和 `frontend` job 使用 Maven/npm 缓存。

## 4. V2.0 需要纳入的回归集（用户已准备，尚未入库）

- 300 题 Agent 回归集：用于验证数字护士/智能体在双空间改造后行为不退化。
- 100 项工具安全测试：用于验证工具调用权限与参数校验。
- `建议`：把这两套回归集放到 `tests/regression/` 或独立仓库，接入 CI（可先手动跑，再逐步门禁化）。`待补证`：当前存放位置与运行方式。

## 5. 回归底线（改造期间不得破坏）

1. 老人端三键（用药确认 / SOS / 语音问答）在既有接口下的行为不变，直到新主体层灰度切换。
2. 家属端 `family_elder` 绑定与 `caregiver_authorization` 授权结果不变。
3. `/api/emergency/sos` 的免登录可达性与 24h 离线补发语义不变。
4. 四角色端隔离（admin/community/elder/family）不变。
5. 前端适老化工具条与 3D 降级路径不变（a11y 门禁覆盖）。
6. 既有 35 个前端测试文件与后端测试全绿。

## 6. 缺口

- 无跨端集成测试（家属→老人、社区→老人、设备→SOS）。
- 无性能/限流回归（SOS 限流补齐后需专门压测）。
- 无数据迁移回滚演练（Flyway 无 U 脚本）。
- 视觉基线依赖本地浏览器安装，未完全 CI 化。
