# V42（C-01 统一照护主体）变更评审报告

> 用途：变更评审与执行参考。覆盖 **工作流归属确认**、**风险分析**、**回滚方案** 三部分。
> 编制时间：2026-12-07　|　编制：Trae Agent　|　状态：**待评审（未执行生产变更）**

| 项 | 内容 |
| --- | --- |
| 变更编号 | V42 / C-01 |
| 变更对象 | 数据库 `ylysh_db` 新增表 `care_subject`；后端新增实体/Mapper/服务 |
| 变更类型 | 结构性新增（只新增，不修改 V1–V41，不 drop 旧字段） |
| 来源工作流 | Phase 2 架构性 P0 硬闭环 · 批 1（W1）· C-01 |
| 目标环境 | 本地 eval：`127.0.0.1:3307/ylysh_db`（当前 Flyway 版本 41）；**生产 47.110.73.0 不在本次范围** |
| 评审结论 | **有条件通过**：技术风险低，但「未提交即自动迁移」与「口径/方法名与方案稿不一致」两项须先闭环 |

---

## 1. 工作流归属确认报告

### 1.1 归属主体

| 项 | 内容 |
| --- | --- |
| 归属工作流 | Phase 2「架构性 P0 硬闭环」批 1（W1，12-07~12-13） |
| 来源缺口 | `docs/v2/P0_SECURITY_REMEDIATION_REPORT.md` 第 3 节 **C-01**：后端唯一照护主体是 `elder`，无 CareSubject / CareRelationship / CarePolicy |
| 变更内容 | `V42__care_subject.sql` + `CareSubject` 实体/Mapper/Service + 单元测试 + `FlywayMigrationTest` 表清单扩展 |
| 提出方 | 质量工程 / 架构（P0 安全整改遗留项） |
| 责任角色 | **后端负责人（待指派）** —— 方案稿中责任人均为角色，用户未指派具体人员 |
| 执行人 | Trae Agent（本地 eval 实施） |
| 监督/评审 | 架构 + 测试负责人（待指派）+ 用户 |
| 计划依据 | `PHASE_2_ARCHITECTURE_PLAN.md` §2.2/§5.1、`PHASE_2_IMPLEMENTATION_PLAN.md` P2-1 |

### 1.2 权责划分（RACI）

| 事项 | 后端负责人 | 测试负责人 | 架构 | 用户/评审 |
| --- | --- | --- | --- | --- |
| V42 SQL 内容与评审 | R/A | C | C | I |
| 实体/Mapper/Service 实现 | R/A | C | C | I |
| 迁移可执行性与回滚验证 | R | A | C | I |
| 旧 `elder_id` 路径回归 | C | R/A | C | I |
| 版本号与提交归属确认 | R | C | C | **A（确认）** |
| 口径统一（`ELDER` vs `elder`） | R/A | C | **A** | I |
| 生产变更窗口与发布 | C | C | C | **A（审批）** |

> R=执行 A=负责 C=咨询 I=知会。**当前所有 A 均落在「待指派角色」上，需用户指派到人后方可进入生产变更流程。**

### 1.3 关联依赖

**上游输入（本变更的依据）**

- `docs/v2/P0_SECURITY_REMEDIATION_REPORT.md`（C-01 缺口与过渡控制口径）
- `docs/v2/PHASE_2_BACKLOG_REGISTER.md`（A/B/C 三类归档与登记核对）
- `docs/v2/PHASE_2_ARCHITECTURE_PLAN.md`（验收判据、依赖图、W1 实施内容）
- `docs/v2/PHASE_2_IMPLEMENTATION_PLAN.md`（P2-0/P2-1 批次、回滚策略）
- `docs/v2/care-subject-domain.md`（领域口径，已入库 `04e8c3e`）

**下游依赖（谁依赖本变更）**

```text
C-01 care_subject（本变更）
 ├─→ C-04 照护人主体 + care_relationship（subject_id 外键）
 │     └─→ C-05 授权发放/撤销（guardian 可授权）
 ├─→ C-06 subject_consent（subject_id 外键）
 │     └─→ C-10 同意能力 + 代理同意（依赖同意记录）
 ├─→ C-02 人群策略（依赖 subject_type）
 ├─→ C-03 模式服务端化（依赖 subject_id）
 └─→ H-R2 孪生聚合（统一口径，弱依赖可并行）
```

| 依赖项 | 依赖内容 | 破坏后果 |
| --- | --- | --- |
| C-04/C-05/C-06/C-10/C-02/C-03/H-R2 | `subject_id` 主键口径 | 新表无统一外键，授权/同意无法挂载 |
| P2-1 后续迁移 | 版本号 V42 已被占用 | 后续迁移若重复使用 V42 会导致 Flyway 启动失败 |

### 1.4 版本与提交状态（实测）

| 项 | 结论 | 证据 |
| --- | --- | --- |
| V1–V41 是否被修改 | **未修改** | `git status --porcelain src/main/resources/db/migration/` 仅显示 `?? V42__care_subject.sql` |
| 版本号是否重复 | **无重复**（42 个脚本，版本 1..42 唯一） | 版本号扫描：`39,40,41,42` |
| V42 脚本跟踪状态 | **未跟踪** | `git ls-files` 不含该文件 |
| 后端代码跟踪状态 | **未跟踪** | `CareSubject.java`、`CareSubjectMapper.java`、`CareSubjectService.java`、`CareSubjectServiceTest.java` 均 untracked |
| 关联计划文档 | **未跟踪** | `PHASE_2_ARCHITECTURE_PLAN.md`、`PHASE_2_BACKLOG_REGISTER.md`、`PHASE_2_M2_SCHEDULE.md` |
| `FlywayMigrationTest.java` | **已修改未提交** | `git status` 显示 ` M`；表清单已加入 `care_subject` |
| 当前库 Flyway 版本 | **41**（V42 处于 pending） | `flyway_schema_history` max(version)=41，共 41 条，失败 0 |

### 1.5 归属结论与待确认项

**结论**：V42 工作流归属清晰，为 Phase 2 · C-01 · 后端批次，属「架构性 P0 硬闭环」范畴，非 P2-0 迁移卫生范畴（P2-0 交付为 V41 与部署期望版本）。

**待确认项（阻塞项）**

1. V42 及相关代码、计划文档的**提交归属**未确认（当前全部未入库）。
2. `CareSubjectService` 方法名与方案稿不一致：方案稿为 `resolveOrNull/resolveElderSubject`，实际为 `find/findElder/registerIfAbsent`；`resolveElderSubject` 的「按需懒创建」被拆到 `registerIfAbsent`。语义等价，但需确认是否接受该实现偏差。
3. 口径不一致：方案稿 §5.1 验收写 `subject_type='elder'`（小写），V42 注释与实体常量为 `ELDER`（大写）。见风险 R3。

---

## 2. 变更内容基线

### 2.1 V42 SQL（原文）

```sql
-- Phase 2 C-01：统一照护主体层。
-- elder 作为 subject_type='ELDER' 的一种，ref_id 关联 elder.id（1:1）。
-- 不修改、不删除既有 elder/family_user/community_user 表；旧 elder_id 路径保持兼容。
CREATE TABLE IF NOT EXISTS care_subject (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    subject_type VARCHAR(16) NOT NULL COMMENT 'ELDER/FAMILY/COMMUNITY/GUARDIAN/DEVICE',
    ref_id BIGINT NULL COMMENT '关联既有表主键，如 elder.id/family_user.id',
    display_name VARCHAR(64) NULL,
    avatar VARCHAR(255) NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/INACTIVE',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_care_subject_type_ref (subject_type, ref_id),
    KEY idx_care_subject_ref (ref_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '统一照护主体';
```

**关键性质**：`CREATE TABLE IF NOT EXISTS` —— 幂等、只新增、无 `ALTER`、无 `DROP`、无数据回填、无默认数据写入。

### 2.2 代码改动清单

| 文件 | 职责 |
| --- | --- |
| `entity/CareSubject.java` | `@TableName("care_subject")`；常量 `TYPE_ELDER/FAMILY/COMMUNITY/GUARDIAN/DEVICE`、`STATUS_ACTIVE/INACTIVE` |
| `mapper/CareSubjectMapper.java` | 继承 `BaseMapper<CareSubject>`（MyBatis-Plus） |
| `service/CareSubjectService.java` | `find` / `findElder` / `subjectIdOfElder` / `registerIfAbsent`（幂等注册，重复不产生第二行） |
| `service/CareSubjectServiceTest.java` | 5 个纯 Mock 单测（不触库）：参数不完整返回 null、映射命中、缺失返回 null、注册写入、重复注册幂等 |
| `migration/FlywayMigrationTest.java` | 表清单加入 `care_subject`（Docker 环境实际执行断言） |

**注意**：当前**没有任何 Controller/HTTP 调用方**，`CareSubjectService` 仅被单测引用。

### 2.3 实测证据（本地 scratch 库，用后已删除）

在 `127.0.0.1:3307` 临时库 `ylysh_v42_probe` 上执行 V42 原文：

- 执行无错误，`care_subject` 创建成功，`TABLE_ROWS=0`
- 实际结构：`subject_type varchar(16) NOT NULL`、`ref_id bigint(20) DEFAULT NULL`、`UNIQUE KEY uk_care_subject_type_ref (subject_type,ref_id)`、`KEY idx_care_subject_ref (ref_id)`、`ENGINE=InnoDB CHARSET=utf8mb4`，与脚本一致
- `DROP TABLE` 成功；scratch 库已删除（`information_schema.schemata` 计数 0）

---

## 3. 风险分析

> 影响程度：**高**=应用不可用/数据错误且不可自动恢复；**中**=功能降级或需人工介入可恢复；**低**=有限影响、易恢复。
> 发生概率：**高**=在当前状态下必然或极易发生；**中**=依赖后续操作触发；**低**=边缘条件。

### R1　未提交即被自动迁移（版本不可追溯）

- **触发条件**：`V42__care_subject.sql` 已存在于 `src/main/resources/db/migration`，应用（PID 72048，`dev,eval` profile）下次重启时 Flyway 检测到 pending 版本 42 并自动执行。
- **影响程度**：中。库被写入 V42 记录，但脚本与代码尚未入库；若后续提交内容变化，Flyway 校验和（validate-on-migrate=true）会因不匹配而**拒绝启动**。
- **发生概率**：高（重启即触发；当前库为 41，V42 必然 pending）。
- **缓解**：提交前冻结工作区；或提交后再重启；或在提交前先在目标库执行并保留记录。
- **残余风险**：中。这是当前最大的流程风险。

### R2　版本号冲突导致 Flyway 启动失败

- **触发条件**：P2-1 后续迁移（`care_subject_mode`、`subject_consent`）被编号为 V42 或与现有脚本重号。
- **影响程度**：高。Flyway 报 `Found more than one migration with version 42`，**应用无法启动**，属发布阻断。
- **发生概率**：中。方案稿中 C-06/C-10 建议 V43/V44，但 `PHASE_2_ARCHITECTURE_PLAN.md` 未对 V42 之后的编号做硬约定，且多工作流并行。
- **缓解**：明确 V42 已被 C-01 占用，后续从 V43 起；新增迁移前执行版本号唯一性扫描（本次已验证当前无重复）。

### R3　主体类型口径不一致

- **触发条件**：后续 C-04/C-06 按方案稿小写口径 `'elder'` 写入或查询。
- **影响程度**：中。`uk_care_subject_type_ref` 唯一键区分大小写（utf8mb4_0900_ai_ci 下 `elder` 与 `ELDER` 视为相等，但应用层字符串比较与跨库排序规则不一致时会出现「查不到主体」），导致 `subjectIdOfElder` 返回 null、新表外键挂空。
- **发生概率**：中。方案稿与实际代码已出现 `elder`/`ELDER` 两种写法。
- **缓解**：统一为实体常量 `TYPE_ELDER='ELDER'`；在 C-06 落地前修订方案稿与 P0 报告口径；加一层大小写归一化（`normalizeSubjectType`）。
- **残余风险**：低（若统一后）。

### R4　空表无回填，subject_id 解析恒为 null

- **触发条件**：V42 只建表不迁移既有 `elder` 数据。迁移后 `care_subject` 为空，`findElder(elderId)` 对所有既有老人返回 null，`subjectIdOfElder` 恒返回 null。
- **影响程度**：中。若 P2-1 直接以 `subjectIdOfElder` 作为新授权/同意表外键写入，会写入 null 或失败；旧 `/api/elder/**` 链路**不受影响**（无调用方）。
- **发生概率**：高（迁移后必然为空，直到回填或懒创建被触发）。
- **缓解**：写路径使用 `registerIfAbsent` 懒创建；或提供一次性回填脚本（`INSERT ... SELECT` 从 `elder` 生成 `ELDER` 主体）；回填前禁止把 `subject_id` 设为 NOT NULL。

### R5　唯一键在 `ref_id` 为 NULL 时不生效

- **触发条件**：写入 `ref_id` 为空的 `care_subject` 行。MySQL 唯一索引允许重复 NULL，`uk_care_subject_type_ref` 不约束。
- **影响程度**：低。可能产生同类型多行无关联主体，破坏 1:1 语义。
- **发生概率**：低。当前服务层 `registerIfAbsent` 要求 `refId` 非空语义（未强校验，但调用方均传 elderId）。
- **缓解**：服务层对 `refId` 做非空校验；或后续加部分索引/生成列。**本阶段不改表结构**（避免扩大变更面）。

### R6　旧链路业务中断风险

- **触发条件**：无。V42 不修改、不删除 `elder/family_user/community_user` 任何字段；无 HTTP 调用方；无定时任务读新表。
- **影响程度**：低（若 P2-1 双写实现不当则升为 **中**：授权判定读取 subject 失败可能误判无授权）。
- **发生概率**：低（本批次）；中（P2-1 双写阶段）。
- **缓解**：旧 `elder_id` 路径保留；契约测试锁旧接口；双写失败可补偿、以 subject 解析为准并记审计。

### R7　依赖组件兼容性

| 组件 | 兼容性 | 风险 |
| --- | --- | --- |
| MySQL 8.0（本地 8.0 / 生产 8.0.46） | `CREATE TABLE IF NOT EXISTS`、`utf8mb4`、`ON UPDATE CURRENT_TIMESTAMP` 均支持 | 低 |
| Flyway 10.10.0 | V1–V42 校验和已实测（V1–V41 字节未改，无重复版本） | 低 |
| MyBatis-Plus `BaseMapper` | `CareSubjectMapper` 无自定义 SQL，仅 CRUD | 低 |
| Spring 组件扫描 | `@Service`/`@Mapper` 与现有约定一致 | 低 |
| `IF NOT EXISTS` 结构漂移 | 若目标库已手工存在同名表，脚本跳过而不校验结构 | 低-中（生产需先查 `information_schema`） |

- **触发条件**：生产库存在同名 `care_subject`（历史手工建表）。
- **影响程度**：中。结构不符时新代码读写异常。
- **发生概率**：低。
- **缓解**：变更前置检查 `information_schema.tables`；若存在则先人工核对结构再决定是否改名/重建。

### R8　数据一致性（双写阶段）

- **触发条件**：P2-1 引入 `elder ↔ care_subject`、`旧同意字段 ↔ subject_consent` 双写。
- **影响程度**：中-高。不一致会导致授权/同意判定错误（合规风险）。
- **发生概率**：中（该阶段尚未开始，本批次无此风险）。
- **缓解**：以 subject 解析为准；双写失败可补偿；审计可追溯；提供对账脚本。**本批次不涉及**。

### R9　用户侧影响范围

- **本批次**：无 HTTP 接口、无前端改动、无消息推送。**终端用户不可见**，影响面为 0。
- **间接影响**：迁移期间若 Flyway 在应用启动时执行，启动耗时增加约 1s 级（建表），不改变可用性。
- **后续批次**：P2-1 起，若双写失败可能影响家属端授权/同意显示 —— 属 R8 范畴，需单独评审。

### R10　回滚数据不可逆

- **触发条件**：回滚执行 `DROP TABLE care_subject`。
- **影响程度**：中。若回滚前已有业务数据写入新表（本批次预期为空），将永久丢失。
- **发生概率**：低（当前表必然为空；但 P2-1 写入后概率上升）。
- **缓解**：回滚前必须先备份该表（`CREATE TABLE care_subject_bak AS SELECT *`）再 DROP。

### 风险矩阵汇总

| 编号 | 风险 | 影响 | 概率 | 处置 |
| --- | --- | --- | --- | --- |
| R1 | 未提交即自动迁移 | 中 | 高 | **提交前冻结；优先处理** |
| R2 | 版本号冲突 | 高 | 中 | 锁定 V42 占用，后续从 V43 起 |
| R3 | `ELDER`/`elder` 口径不一致 | 中 | 中 | 统一常量并修订文档 |
| R4 | 空表无回填 | 中 | 高 | 懒创建 / 回填脚本 |
| R5 | NULL 唯一键语义 | 低 | 低 | 服务层校验 |
| R6 | 旧链路中断 | 低 | 低 | 旧路径保留 + 契约测试 |
| R7 | 组件/结构漂移 | 低-中 | 低 | 前置检查 |
| R8 | 双写一致性 | 中-高 | 中 | P2-1 单独评审 |
| R9 | 用户侧影响 | 无（本批次） | — | 后续批次评审 |
| R10 | 回滚不可逆 | 中 | 低 | 回滚前备份 |

---

## 4. 回滚方案

### 4.1 回滚触发条件

**必须回滚（任一命中即启动）**

1. V42 执行后应用启动失败或 Flyway 校验失败。
2. `care_subject` 结构与预期不符（字段/索引缺失或类型错误）。
3. 旧 `elder_id` 路径出现回归（接口行为变化、授权判定异常）。
4. 回滚演练或评审判定本批次不应进入目标环境。

**建议回滚**

5. 版本号冲突（R2）无法在窗口内解决。
6. 发现口径不一致（R3）且下游批次已按错误口径开发。

### 4.2 回滚原则

- Flyway **社区版无 undo 迁移**，不得依赖 `flyway undo`；回滚为**手工脚本 + 代码回退**。
- 顺序：**先代码、后数据**。代码先回退可避免新代码继续依赖已回滚的表。
- 回滚前必须备份待删对象，保证可反向恢复。
- 目标库为本地 eval（3307）；生产回滚需以同样脚本在变更窗口内执行，且须先通过评审。

### 4.3 前置准备

| 步 | 动作 | 判据 |
| --- | --- | --- |
| P1 | 记录当前 Flyway 版本与 V42 历史行 | `select version,success,installed_on from flyway_schema_history where version='42'` |
| P2 | 备份 `care_subject` 结构与数据 | 见 4.4 步 S2 |
| P3 | 确认无业务流量依赖新表 | 本批次无 HTTP 调用方，确认无新增代码读该表 |
| P4 | 冻结并行写入 | 确认无其他工作流在操作同一库 |

### 4.4 分步执行流程

**S1　代码回退**

```bash
# 移除新增代码（若已提交则用 git revert <commit>）
git rm -f src/main/java/com/example/ylysh/entity/CareSubject.java \
         src/main/java/com/example/ylysh/mapper/CareSubjectMapper.java \
         src/main/java/com/example/ylysh/service/CareSubjectService.java \
         src/test/java/com/example/ylysh/service/CareSubjectServiceTest.java
git checkout -- src/test/java/com/example/ylysh/migration/FlywayMigrationTest.java   # 还原表清单
git rm -f src/main/resources/db/migration/V42__care_subject.sql
```

**S2　数据备份（回滚可逆的保证）**

```sql
CREATE TABLE IF NOT EXISTS care_subject_bak_20261207 AS SELECT * FROM ylysh_db.care_subject;
-- 校验备份行数与源表一致
SELECT (SELECT COUNT(*) FROM ylysh_db.care_subject)      AS src_rows,
       (SELECT COUNT(*) FROM ylysh_db.care_subject_bak_20261207) AS bak_rows;
```

**S3　删除新表**

```sql
DROP TABLE IF EXISTS ylysh_db.care_subject;
```

**S4　清理 Flyway 历史（否则版本 42 仍被标记为已应用）**

```sql
DELETE FROM ylysh_db.flyway_schema_history
 WHERE version = '42' AND script = 'V42__care_subject.sql';
```

> 若 S4 执行后 V42 脚本仍留在 classpath，Flyway 会认为 42 为 pending 并重新执行。因此 **S1（移除脚本）必须先于或与 S4 同时完成**。

**S5　恢复旧版本标记（可选，仅当需要回退到 41 语义时）**

```sql
-- 无需额外操作：删除 42 后，当前版本自动回到 41（max(success=1)）
SELECT MAX(CAST(version AS UNSIGNED)) FROM ylysh_db.flyway_schema_history WHERE success = 1;
```

### 4.5 回滚验证标准

| 编号 | 判据 | 通过标准 |
| --- | --- | --- |
| V1 | 表已删除 | `information_schema.tables` 中 `care_subject` 计数 = 0 |
| V2 | Flyway 版本回退 | `max(version where success=1)` = 41；无 `success=0` 残留 |
| V3 | 应用可启动 | `/actuator/health` 返回 `status=UP`、`components.db.status=UP` |
| V4 | 旧链路无回归 | `/api/elder/**`、`/api/record/pending` 行为与基线一致；后端 `mvn -B test` 无新增失败 |
| V5 | 备份完整 | `care_subject_bak_20261207` 行数 = 回滚前源表行数 |
| V6 | 工作区干净 | `git status` 中 V42 相关文件已移除/还原 |

### 4.6 回滚耗时预估

| 阶段 | 预估耗时 | 说明 |
| --- | --- | --- |
| 前置检查与备份 | 分钟级 | 单表备份，行数预期为 0 |
| 代码回退 | 分钟级 | 文件删除/还原 |
| 数据回滚（DROP + 历史清理） | **< 1 秒**（纯 DDL/DML，表为空） | 实测同规模 DDL 为毫秒级 |
| 应用重启与健康检查 | 1–3 分钟 | 取决于启动加载 |
| 回归验证 | 分钟级（以后端全量 990 项为基准，实际以当次运行为准） | 不编造精确值 |
| **合计** | **分钟级** | 主要耗时在重启与回归，不在数据操作 |

> 生产环境若表内已有数据（P2-1 之后），DROP 前备份与验证时间随数据量线性上升，需重新评估。

### 4.7 回滚过程中的业务保障措施

1. **窗口选择**：选择低峰窗口；本批次无用户可见功能，业务影响为 0。
2. **只读/降级**：回滚期间若应用仍需服务，保持旧代码运行（旧代码不依赖新表）；确认无新代码读表后再 DROP。
3. **可逆优先**：S2 备份未完成不得执行 S3。
4. **双人复核**：DROP 与 `DELETE FROM flyway_schema_history` 属高危操作，需第二人复核语句与目标库。
5. **回滚失败应急**：若 DROP 后应用异常且备份表存在，执行反向恢复
   ```sql
   RENAME TABLE ylysh_db.care_subject_bak_20261207 TO ylysh_db.care_subject;
   ```
   并重新插入 `flyway_schema_history` 的 42 记录（需按原字段回填，含 `success=1`）。
6. **监控与沟通**：回滚前后各采集一次健康检查与错误日志计数（`docker logs --since 10m | grep -cE 'ERROR|Exception'`），异常立即上报。

---

## 5. 生产变更管理符合性检查表

| 检查项 | 要求 | 当前状态 |
| --- | --- | --- |
| 变更方案书面化 | 有方案、有验收标准 | ✅ `PHASE_2_ARCHITECTURE_PLAN.md` §5.1 |
| 归属与责任人 | 有明确到人 | ⚠️ 仅到角色，**待指派** |
| 影响面评估 | 业务中断/数据/兼容性/用户侧 | ✅ 本报告 §3 |
| 回滚方案 | 触发条件、步骤、验证、耗时 | ✅ 本报告 §4 |
| 备份 | 变更前备份 | ✅ 迁移前全库备份（V41 阶段 315,408 B）；V42 回滚前需备份新表 |
| 灰度/预发演练 | 先在非生产验证 | ✅ scratch 库实测（§2.3） |
| 版本与提交 | 变更可追溯到提交 | ⚠️ **V42 及代码未入库** |
| 窗口与沟通 | 明确窗口、知会相关方 | ⚠️ 待排期 |
| 评审结论 | 书面结论 | ✅ 有条件通过（§1.5 三项待确认） |

---

## 6. 结论与评审请求

**结论**：V42 属低技术风险的纯新增变更（幂等建表、无回填、无旧表修改、无 HTTP 调用方、用户侧零影响），**技术上可执行、可回滚**（scratch 库已验证建表与 DROP）。

**进入下一阶段前须闭环的 3 项**：

1. **提交归属**：确认 V42 及相关代码、计划文档的提交归属与提交时机（消除 R1）。
2. **口径统一**：确认 `subject_type` 采用 `ELDER`（实体常量）并修订方案稿/P0 报告（消除 R3）。
3. **版本占用**：确认 V42 已被 C-01 独占，P2-1 后续迁移从 V43 起（消除 R2）。

**未执行的动作**：未在生产库执行任何操作；未 push；未提交本报告文件；`care_subject` 尚未在目标库创建。

---

## 变更记录

| 日期 | 变更 | 说明 |
| --- | --- | --- |
| 2026-12-07 | 建立报告 | 归属确认 + 10 项风险 + 回滚方案 + 符合性检查；结论「有条件通过」 |
