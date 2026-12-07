# 部署与代码同步结果报告

- 执行时间：2026-12-07
- 执行人：Trae Agent
- 结论：**代码同步与前端部署完成，双远端一致，本地站点验证通过；后端 jar 因数据库约束暂缓**

---

## 1. 完成度核查（对应要求 1）

| 检查项 | 结果 |
| --- | --- |
| 未提交变更（执行前） | 21 项（6 修改 + 15 未跟踪） |
| `src/main` TODO/未实现标记 | 0 |
| 后端回归 | `mvn -B test`：**995 通过 / 0 失败 / 2 跳过**，BUILD SUCCESS（1分18秒） |
| 前端回归 | `npx vitest run`：**40 文件 / 470 用例全通过** |
| 前端构建 | `npm run build` 成功，142 文件 / 约 4.6MB |
| 敏感信息扫描 | 未发现明文密钥/私钥；`.deploy` 仅跟踪 `r1_deploy.sh` |

**结论**：**已开发部分质量达标，但项目整体未完成** —— Phase 2 计划中 C-04（照护人主体）、C-05（授权发放）、C-10（同意能力）等尚未开始，M2 排期未定稿。因此本轮定位为「已完成部分的同步与部署」，不代表全量交付。

## 2. 提交与推送（对应要求 3）

本次新增 4 个主题提交：

| 提交 | 主题 |
| --- | --- |
| `09a6ff4` | feat(care-subject): C-01 统一照护主体层与 V42 迁移 |
| `a85dd32` | docs(v2): Phase 2 架构/清单/Muse 同步/M2 排期与执行计划 |
| `ca17293` | docs(evaluation): 刷新基线与对抗验证报告 |
| `1246520` | feat(consent): M2/C-06 同意事项枚举、V43 subject_consent 迁移与回滚/校验脚本 |

**双远端推送结果**

| 远端 | 推送 | 推送后 HEAD |
| --- | --- | --- |
| GitHub `unknowfish-azy/yinling_medical` | `c25c1e4..1246520  main -> main` | `1246520943f026bbdcfd21ae0299454a45389aed` |
| AtomGit `kAsi1111111/yinling-medguard` | `04e8c3e..1246520  main -> main`（Hooks PASSED） | `1246520943f026bbdcfd21ae0299454a45389aed` |
| 本地 | — | `1246520943f026bbdcfd21ae0299454a45389aed` |

抽样核对（V42/V43/评审报告）两侧文件清单一致。

## 3. 云服务器部署（对应要求 2）

**服务器状态**：`47.110.73.0`，CentOS 7 / kernel 3.10，容器 `yinling-api`（Up 25h）、`yinling-mysql`（healthy）、`yinling-web`（Up 2d）。

**部署决策**：用户授权「部署代码但不操作生产数据库」。由于**后端 jar 内含 V41/V42/V43，启动时 Flyway 会自动迁移生产库**（当前生产 Flyway=40），与约束冲突，故：

- ✅ **前端 dist 已部署**：本地构建 → 上传 → 原子替换 `/opt/yinling/web/dist`，备份 `dist.bak-20261207-162401`，旧版保留为 `dist.old`。
- ⏸ **后端 jar 暂缓**：待单独授权数据库迁移窗口，或明确以 `FLYWAY_ENABLED=false` 部署（不推荐，会掩盖版本漂移）。

**部署后验证（服务器侧）**

| 项 | 结果 |
| --- | --- |
| `http://127.0.0.1/`（nginx） | 200 |
| `/index.html` | 200 |
| `/assets/*` 抽样 | 200 |
| `yinling-api` `/actuator/health` | `{"status":"UP"}` |
| nginx → `/backend/actuator/health` | 200 |

## 4. 本地站点逐页验证（对应要求 2）

验证环境：Vite dev server（`5173` 为配置端口且在后端 CORS 白名单内），后端 `8080` 健康 UP。

| 页面 | 渲染 | 数据加载 | 结论 |
| --- | --- | --- | --- |
| `/home` | 正常 | 今日剂次 3、待处理 2、风险分 48、用药计划列表 | PASS |
| `/dashboard` | 正常 | 漏服 2、依从率、4 张分析卡 | PASS |
| `/plan` | 正常 | 表格 3 行、近 7 天应服 21 剂台账 | PASS |
| `/records` | 正常 | 表格 5 行、5 条疑似漏服 | PASS |
| `/alerts` | 正常 | 明确空态「暂无预警记录」 | PASS |
| `/agent` | 正常 | 94 个工具、4 模式标签、空态提示 | PASS |
| `/elders` | 正常 | 表格 1 行（王秀兰） | PASS |
| `/emergency` | 正常 | 表格 3 行、待处理 3 | PASS |
| `/kg/library` | 正常 | 药品卡与类别统计 | PASS |

**交互验证**：UI 登录（`wang/123456`）→ 勾选协议 → 隐私确认 → 跳转 `/home`，token 写入 localStorage，无错误提示。**9/9 页面 PASS**。

**发现（非缺陷）**：自建 `5175` 端口不在后端 CORS 白名单（`application.yml` 默认仅 5173），导致该端口下 POST 写请求返回 403 `Invalid CORS request`；GET 数据加载正常。5173 无此问题。已停止 5175 实例，建议使用配置端口 5173。

**次要告警**：`/home` 的 `AiRobot` 组件存在 1 条 Vue warn `Invalid watch source: /home`，非错误，建议后续修复。

## 5. 一致性确认

| 对象 | 版本 | 状态 |
| --- | --- | --- |
| 本地 | `1246520` | 工作区干净 |
| GitHub | `1246520` | 一致 |
| AtomGit | `1246520` | 一致 |
| 云服务器 · 前端 | 本次构建 dist（12-07 16:24） | 已上线并 200 |
| 云服务器 · 后端 | 12-06 15:37 jar（Flyway=40） | **未同步（有意暂缓）** |

> 说明：后端未同步是「不操作生产数据库」约束下的主动决策，非遗漏。若要求云服务器与仓库完全一致，需另行授权数据库迁移。

## 6. 后续优化建议（对应要求 4）

### 6.1 代码质量
1. **修复 `AiRobot` 的 Vue watch 告警**：`Invalid watch source` 说明 watch 目标非响应式引用，改为 `() => route.path` 或移除无效监听。
2. **统一 `subject_type` 口径**：`CareSubject.TYPE_ELDER='ELDER'` 与方案稿 `'elder'` 不一致，需在 C-06 前定稿并修订文档。
3. **`CareSubjectService` 命名对齐**：实现为 `find/findElder/registerIfAbsent`，方案稿为 `resolveOrNull/resolveElderSubject`，建议统一以降低沟通成本。
4. **补充 `CareSubjectService` 的 `refId` 非空校验**，规避 `ref_id` 为 NULL 时唯一键失效（R5）。

### 6.2 性能
5. **CORS 白名单外部化**：当前端口写死在 `application.yml`，建议改为环境变量并按环境注入，避免换端口即 403。
6. **前端分包已合理**（echarts/element-plus/vue 手动分包），建议补充首屏包体积预算与 `vite build` 产物分析门禁。
7. **`care_subject` 查询路径**：`findElder` 按 `(type, ref_id)` 唯一键查询，性能无虞；后续 C-04/C-06 挂外键时建议确认 `idx_care_subject_ref` 覆盖。

### 6.3 功能扩展
8. **回填既有 `elder` 主体**：V42 建表未回填，`subjectIdOfElder` 恒为 null。建议提供一次性回填脚本或在写路径强制 `registerIfAbsent`。
9. **按批准计划推进 C-04 → C-05 → C-06/C-10**，并在每批次前锁定 Flyway 版本号（V42/V43 已占用，后续从 V44 起）。
10. **M2 排期定稿**：`PHASE_2_M2_SCHEDULE.md` 与干系人确认文档已完成，待转化为可执行里程碑。

### 6.4 运维保障
11. **生产部署解耦数据库变更**：建议 `r1_deploy.sh` 增加 `--skip-flyway` 或独立 `db-migrate` 子命令，使「发代码」与「迁库」可分别授权。
12. **部署前结构漂移检查**：`CREATE TABLE IF NOT EXISTS` 不校验已存在表结构，建议在 preflight 中加 `information_schema` 结构比对。
13. **CORS 与端口规范化**：统一前后端约定的开发端口，或在代理层改写 `Origin`。
14. **回滚演练**：前端已验证「备份目录 + 原子替换」回滚路径（`dist.bak-*` / `dist.old`），建议定期演练并记录耗时。

## 7. 遗留与风险

| 项 | 说明 |
| --- | --- |
| 后端 jar 未同步 | 受「不操作生产数据库」约束；生产仍为 12-06 版本、Flyway=40 |
| 生产 Flyway 落后 | 生产 40，本地 41；V42/V43 未上生产 |
| 工作区并行写入 | 执行期间仍有并行进程改动（如 `T1SubjectConsentLocalVerifyTest.java` 被移除、新增 `PHASE_2_M2_T1_CODE_IMPLEMENTATION_PLAN.md`），已按主题提交 |
| 未验证项 | 未做生产端到端页面验证（无生产域名，且用户指定本地验证） |
