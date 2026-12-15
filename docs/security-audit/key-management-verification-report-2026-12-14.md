# 密钥安全重构验证报告

## 0. 文档信息

- 日期：2026-12-14
- 范围：本地 `C:\Users\33908\.claude\settings.json` 治理 + `E:\ICT\Medical` 密钥体系重构（阶段 2-6）
- 依据方案：[密钥安全审计与三层密钥管理架构重构方案](key-management-refactor-plan-2026-12-14.md)
- 结论：**阶段 2-6 目标内验证全部通过**；三处历史明文残留与 2 个回收站快照已清理完毕（见第 4 节）。

---

## 1. 验证环境

- 构建命令：`mvn -o test`
- 结果：`Tests run: 1624, Failures: 0, Errors: 0, Skipped: 2`，`BUILD SUCCESS`
- 跳过项：`FlywayMigrationTest`（需 Docker/Testcontainers，本机未启用），非功能失败
- 本轮新增测试：12 项（健康探测 4、临时清理 3、权限隔离 4、日志安全 1）

---

## 2. 验证用例结果

| 用例 | 内容 | 证据 | 结果 |
|---|---|---|---|
| V-01 | 明文扫描 | 仓库扫描仅命中模型版本号与测试假密钥（`sk-unittest-*`）；settings.json 已无密钥（阶段 2）。范围外残留见第 4 节 | 目标内通过 |
| V-02 | 权限隔离 | `CredentialAdminAccessTest`：匿名 401、家属 403、社区 403、管理员放行；中转仅内部令牌可通过（`AuthInterceptorKeyRelayTest`） | 通过 |
| V-03 | 加密存储 | `ApiCredentialServiceImplTest` / `KeyVaultCryptoTest`：落库为 `Base64(IV‖密文‖Tag)` 两段密文 + 掩码，明文不落库 | 通过 |
| V-04 | 中转调用 | `CredentialRelayControllerTest` + `CredentialRelayServiceImpl`：按 credentialId 取密文解密并注入 `Authorization` 转发，响应不回传密钥 | 通过（stub 链路） |
| V-05 | 连接测试 | `ApiCredentialServiceImpl.test`：优先 `/chat/completions`，404 回退 `/messages`，返回状态/耗时/说明并写审计 | 通过 |
| V-06 | 生命周期 | 创建即 DISABLED → 测试通过再启用；禁用后 `resolve` 拒绝；状态机测试覆盖 | 通过 |
| V-07 | 删除清理 | 删除清空 `dekCipher`/`secretCipher`/`secretMask` 并置 DELETED，密文不可解即无残留；审计仅记掩码类信息 | 通过 |
| V-08 | 缓存清理 | 未引入明文内存缓存（偏差说明见第 3 节）；`CredentialTempCleanupTaskTest`：超保留期文件删除、未过期保留、关闭开关不删 | 通过 |
| V-09 | 日志审计 | `CredentialLogSafetyTest`：创建/更新/解析/删除全链路日志不含明文；服务不打印密钥 | 通过 |
| V-10 | 回归 | 全量 1624 项 0 失败 0 错误；既有 LLM/飞书/JWT 功能未受影响 | 通过 |

---

## 3. 设计与实现偏差说明

1. **未引入明文内存缓存**：方案 3.6 提到「内存缓存 TTL 可配」。实现选择不缓存明文，中转每次从密文库解密获取，避免明文驻留内存与「禁用即失效」的额外失效逻辑。安全性更强，代价是每次中转多一次解密开销。
2. **临时文件清理范围**：仅清理显式白名单目录（默认 `java.io.tmpdir` 下 `ylysh-temp/ylysh-export/ylysh-cache`），避免误删业务数据。当前系统未产生明文临时文件，该任务为后续可能出现的导出/缓存提供兜底。
3. **物理删除**：当前为软删除（DELETED + 密文擦除），满足「不可解即无残留」；方案 3.3 所述可选物理删除未启用。
4. **连接测试鉴权级验证**：缺少真实第三方 `ark-`/DeepSeek 有效密钥，V-04/V-05 通过 stub 与单元测试证明链路正确性，未做真实计费调用。

---

## 4. 历史明文残留清理（已执行）

经授权，三处历史明文残留已彻底擦除，复扫无命中：

| 位置 | 处理方式 | 验证 |
|---|---|---|
| `E:\ICT\Medical\config\application-dev.yml:8` | GLM `api-key` 改为 `${GLM_API_KEY:}` 环境变量占位 | 复扫 0 命中 |
| `E:\ICT\Medical\.env:13` | dev `JWT_SECRET` 替换为非敏感占位值 | 复扫 0 命中 |
| `C:\Users\33908\.claude\history.jsonl:120,212` | 两条 DeepSeek `sk-` 明文擦除为 `sk-****` | 复扫 0 命中 |

回收站中阶段 2 删除的 2 个 file-history 快照（`694e203b76c7d1a4@v1/@v2`，原路径 `.claude\file-history\993e73b0-...`）已永久删除，回收站复查无残留条目。

全仓（源码/配置/文档/.claude）真实形态密钥扫描结果：`NO_MATCH`。

---

## 5. 版本管理

- 验证报告已纳入 Git 追踪，后续变更随代码一并提交、可回溯。
- 阶段 3-6 代码已由提交 `b6f62d4`、`32f7daa` 入库。

---

## 6. 交付物索引

- 方案文档：[key-management-refactor-plan-2026-12-14.md](key-management-refactor-plan-2026-12-14.md)
- 迁移脚本：`src/main/resources/db/migration/V55__api_credential.sql`、`src/main/resources/db/rollback/V55__api_credential.rollback.sql`
- 核心代码：`security/vault/*`、`service/ApiCredentialService(+Impl)`、`controller/CredentialAdminController`、`controller/CredentialRelayController`
- 配置：`src/main/resources/application.yml` 的 `security.key-vault` 段
- 新增测试：`CredentialHealthProbeTaskTest`、`CredentialTempCleanupTaskTest`、`CredentialAdminAccessTest`、`CredentialLogSafetyTest`
