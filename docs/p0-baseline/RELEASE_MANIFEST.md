# 银铃药守版本清单（Release Manifest）

- 清单版本：P0-BASELINE-2026-12-05
- 生成日期：2026-12-05
- 当前仓库：`HEAD = 7a33cf5`
- 最近生产发布：`20261205-105500`（source `e7249daa…`）
- 发布状态：**未发布 P0 基线**；当前 HEAD 尚未构建上线
- 文件位置：`docs/p0-baseline/RELEASE_MANIFEST.md`（仓库 `.gitignore` 忽略 `release/` 目录）
- 维护规则：每次上线后由发布脚本重新生成；禁止手工修改哈希与版本号

## 一、基线模块与版本

| 模块 | 当前版本 / 标识 | 代码或配置位置 | 依赖 | 当前状态 |
| --- | --- | --- | --- | --- |
| 后端应用 | `1.0.0-SNAPSHOT` | `pom.xml` | JDK 17、MySQL 8、Flyway | 源码可构建，HEAD 未发布 |
| 前端应用 | `1.0.0` | `ylysh-web/package.json` | Node 20、后端 API | 生产 dist `15d7e71b…` |
| 数据库迁移 | 仓库 `V36`；生产 `31` | `src/main/resources/db/migration` | MySQL 8 | **不一致，V32～V36 未部署** |
| 数据库权限 | 运行账号 `ALL`；目标仅 DML | `scripts/db-least-privilege.sql` | MySQL 8 | 脚本就绪，生产待变更窗口 |
| 智能体提示词 | `2026-12-04.1` | `AgentPrompt.VERSION` | LLM API | 已实现 |
| 意图规划 | `1.18` | `AgentIntentPlanner.VERSION` | 规则 + LLM | 已实现 |
| 回答安全守卫 | `1.2` | `AnswerSafetyGuard.VERSION` | 知识证据等级 | 已实现 |
| 智能体黄金集 | `2.0` | `AgentGoldenSet.VERSION` | CI 基线评测 | 已固定版本，逐题产物待归档 |
| 知识词表 | `1.7` | `KnowledgeLexicon` | 知识库 | 条目数口径未统一（历史出现 172/202） |
| 风险模型 | 特征集 `v2-15d`，覆盖 `11/15` | `risk-model-card.md` | 行为/设备/照片/健康数据 | 未达 15 维 |
| OCR 结构化 | `1.0` | `OcrStructureService.VERSION` | 华为通用 OCR | 五类分类器 + UNKNOWN 降级 |
| OCR 分类器集 | `DRUG_BOX / ID_CARD / RECEIPT / LAB_REPORT / DOCUMENT` | `service/ocr/classifier` | OCR 结构化 | 已实现，真实药盒集待补 |
| OCR 字段确认 | 阈值 `0.90 / 0.75`，V36 双表 | `service/ocr/OcrRecognitionService.java`、`OcrConfirmView.vue` | OCR 结构化、药品主数据 | 已实现，V34 未部署 |
| 流式协议 | `v1` | `AgentStreamProtocol.VERSION` | SSE | 已实现 |
| MCP 示例服务 | `1.0` | `mcp-demo` | MCP 协议 | 已实现 |
| 部署拓扑 | Docker Compose | `docker-compose.yml` | Docker 26.1.4 / Compose 2.27.1 | 生产实际使用 Compose |
| 密钥管理 | 应用侧 `KmsSecretProvider` 已完成；生产未切换 | `security/kms` + `.env` | KMS 网关/RAM 角色 | **生产 P0 阻断** |
| HTTPS | 未启用 | `nginx.conf` 仅 80 | 域名/备案/证书 | **P0 阻断（外部依赖）** |
| 隐私同意 | 未实现统一同意中心 | 仅位置有 consent 字段 | 无 | **P0 阻断** |
| CI | 后端单测 + 基线评测 + 前端构建/单测 | `.github/workflows/ci.yml` | GitHub Actions | 无 MySQL 集成/API E2E |
| 功能状态自动化 | 25 项，按 `features.json` 生成 | `scripts/p0-feature-status.ps1` | PowerShell 7 / CI | 已接入 CI `-Check` |

## 二、模块依赖关系

```text
用户浏览器
  └─ Nginx :80（目标 :443）
       ├─ ylysh-web（静态前端）
       └─ yinling-api（Spring Boot）
            ├─ MySQL 8（Flyway V31 生产 / V32 仓库）
            ├─ 华为通用 OCR
            ├─ 华为云 ModelArts / LLM（可降级本地规则）
            ├─ 知识库 + 词表 1.7
            ├─ 风险模型 v2-15d（11/15）
            └─ 审计日志 / 文件存储（30 天清理）

KMS/Vault（目标，未接入）
  └─ JWT_SECRET / DB_PASSWORD / AGENT_LLM_API_KEY
```

硬依赖：MySQL、OCR、LLM Key。可降级依赖：LLM（本地规则）、云 ASR（浏览器识别）。外部依赖：域名与备案（HTTPS 前置）。

## 三、准入与准出标准

| 模块 | 准入标准（开发完成） | 准出标准（可发布） | 验证方式 |
| --- | --- | --- | --- |
| 后端应用 | 代码合入；`mvn -B test` 全绿；无新增 P0 阻断 | 健康检查 200；无 5xx；jar SHA256 记录 | `mvn -B test`；`/actuator/health` |
| 前端应用 | `npm ci` 成功；`vitest` 全绿；`npm run build` 成功 | dist SHA256 记录；核心路由冒烟通过 | `npx vitest run`；构建产物哈希 |
| 数据库 | 备份完成；Flyway `validate` 通过；迁移脚本评审 | 生产 schema = 清单版本；行数核对通过 | `flyway validate/info`；`SELECT MAX(version)` |
| 智能体 | 意图/安全/黄金集版本固定 | 黄金集门禁通过；无越权/诊断类回归 | `-Dtest=BaselineEvaluationTest -Dbaseline.gate=true` |
| 知识库 | 词表版本、条目数、来源固定 | 条目数与版本可核对；证据等级可审计 | 启动日志；知识审计报告 |
| 风险模型 | 模型卡声明特征覆盖与降级策略 | 声明与代码一致；无“15 维已完成”失实表述 | 模型卡对照；特征提取测试 |
| OCR | 分类器单测、结构化测试通过 | 既有类型零回归；低置信度 100% 可识别 | OCR 专项测试；真实药盒集 |
| 隐私同意 | 同意表、接口、页面、审计齐备 | 四类数据分别授权；撤回/删除可执行 | 授权/撤回/删除用例 |
| KMS | KMS 资源与权限就绪 | 生产无明文密钥；轮换可执行 | `docker inspect` 无明文；轮换演练 |
| 部署 | 变更单、备份、回滚包、窗口确认 | HTTPS 生效；健康/冒烟通过；可回滚 | 发布检查表；回滚演练 |

## 四、发布制品与证据

| 项目 | 当前值 | 说明 |
| --- | --- | --- |
| 仓库提交 | `7a33cf5` | 当前 HEAD，包含 V32 与 OCR 分类器 |
| 已部署源码 | `e7249daa…` | 最近生产发布使用的提交，早于 HEAD |
| 后端 JAR | `77053178…` | 最近生产 JAR SHA256 前缀；HEAD 需重新构建 |
| 前端 dist | `15d7e71b…` | 最近生产构建哈希 |
| 发布目录 | `/opt/yinling/releases/20261205-105500` | 生产验收记录 |
| Flyway | 生产 `31`，仓库 `36` | V32～V36 未部署，P0 阻断 |
| 后端测试 | 862 通过 / 0 失败 / 2 跳过 | 2026-12-05 本地与 CI 口径 |
| 前端测试 | 214 / 214 | 生产验收报告记录 |
| 验收报告 | `docs/release/production-sync-acceptance-report-2026-12-05.md` | 生产同步验收 |
| 未关闭项 | HTTPS、KMS、隐私、OCR 真实药盒集、V32～V36、告警 | 见 `P0-GAP-MATRIX.md` |

## 五、P0 发布门禁

P0 基线发布必须同时满足：

- [ ] `RELEASE_MANIFEST.md` 中 HEAD、JAR SHA256、前端 SHA256、Flyway 版本与实际一致
- [ ] `P0-GAP-MATRIX.md` 无 `FAIL` 阻断项
- [ ] 后端全量测试通过；前端测试与构建通过
- [ ] 生产 Flyway 达到清单版本（目标 36，含 M-01/M-02）
- [ ] HTTPS 生效，HTTP 自动跳转 HTTPS
- [ ] 生产环境无明文 `JWT_SECRET/DB_PASSWORD/AGENT_LLM_API_KEY`
- [ ] 隐私同意、撤回、删除用例通过
- [ ] OCR 低置信度确认队列可用（代码与单测已就绪，生产回归待补）
- [ ] 备份恢复演练报告通过
- [ ] 发布负责人、测试负责人、技术负责人签字

当前门禁结论：**未通过**。禁止将当前 HEAD 直接标记为 P0 基线版本。

## 六、更新与校验

发布脚本必须执行并写入本文件：

```bash
git rev-parse HEAD
mvn -B clean package
sha256sum target/*.jar
cd ylysh-web && npm ci && npx vitest run && npm run build
find dist -type f -print0 | sort -z | xargs -0 sha256sum | sha256sum
mysql -N -e "SELECT MAX(version) FROM flyway_schema_history WHERE success=1;"
```

校验规则：

1. 清单中的提交必须等于发布提交；
2. JAR/前端哈希必须由发布流水线生成，不得手填；
3. Flyway 版本必须等于生产实际版本；
4. 任一不一致，发布失败，不得进入验收。