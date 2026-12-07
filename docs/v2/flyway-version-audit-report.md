# 线上 Flyway 数据库迁移版本核验报告

- 核验时间：2026-12-06（Asia/Shanghai）
- 核验方式：SSH 只读连接生产机 `47.110.73.0`，查询 MySQL 容器 `yinling-mysql` 与 `yinling-api` 日志；本地直连 eval(3307)/dev(3306)。
- 操作性质：**全程只读**。未执行任何 DDL/DML，未重启服务，未修改配置，未触碰业务数据。
- 结论先行：**线上库已处于 V40，与仓库脚本一致；此前文档口径 31 已过时。** eval 环境停在 V39，dev 环境因无凭证未能核验。

---

## 1. 线上执行日志（应用日志摘录）

来源：`docker logs yinling-api`（容器 `yinling-api`，镜像 `eclipse-temurin:17-jre`，Up 17h）。

| 时间 | Flyway 事件 |
| --- | --- |
| 2026-12-05 04:59:54 | `Successfully validated 32 migrations`；当前版本 31，up to date |
| 2026-12-05 10:51:00 | `Successfully validated 32 migrations`；当前版本 31，up to date |
| 2026-12-06 09:40:48 | 从 31 迁移到 32/33/34/35/36，`Successfully applied 5 migrations, now at v36` |
| 2026-12-06 09:43:56 | **WARN**：schema 版本 36 高于最新可用迁移 31（旧制品启动），仍 up to date |
| 2026-12-06 09:54:22 | 校验 37，当前 36，up to date |
| 2026-12-06 10:16:02 | 迁移 36 → 37，`now at v37` |
| 2026-12-06 15:38:17 | 迁移 37 → 38/39/40，`Successfully applied 3 migrations, now at v40` |

- `事实`：最后一次成功迁移在 2026-12-06 15:38，制品 `/opt/yinling/app/app.jar` 时间戳 Dec 6 15:37，二者吻合。
- `事实`：`Successfully validated` 计数（32/37/38/41）随制品内脚本数变化，最终 41（= 1 baseline + 40 SQL 的统计口径）。
- `风险`：09:43 的 WARN 表明**曾有不含 V32+ 的旧制品启动并连到已迁移的库**，虽被 Flyway 容忍，但属制品/库版本错位，需在发布流程中禁止。

## 2. 线上 `flyway_schema_history` 全量（42 行）

查询：`SELECT installed_rank,version,description,type,script,checksum,installed_by,installed_on,execution_time,success FROM ylysh_db.flyway_schema_history ORDER BY installed_rank;`

| rank | version | script | type | checksum | installed_by | installed_on | exec(ms) | success |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | 1 | << Flyway Baseline >> | BASELINE | NULL | root | 2026-11-12 18:53:57 | 0 | 1 |
| 2 | 2 | V2__elder_nurse.sql | SQL | -2146129719 | root | 2026-11-13 08:18:03 | 312 | 1 |
| 3 | 3 | V3__family_care_upgrade.sql | SQL | 391282562 | root | 2026-11-13 09:04:45 | 788 | 1 |
| 4 | 4 | V4__community_enhance.sql | SQL | -9356538 | root | 2026-11-13 09:04:45 | 326 | 1 |
| 5 | 5 | V5__admin_user.sql | SQL | -203188451 | root | 2026-11-13 09:04:45 | 36 | 1 |
| 6 | 6 | V6__admin_ops.sql | SQL | -1642892924 | root | 2026-11-13 09:15:38 | 449 | 1 |
| 7 | 7 | V7__model_version.sql | SQL | 2011890042 | root | 2026-11-13 09:57:15 | 156 | 1 |
| 8 | 8 | V8__agent_pending_and_indexes.sql | SQL | 176708324 | root | 2026-11-13 15:14:52 | 216 | 1 |
| 9 | 9 | V9__agent_feedback.sql | SQL | 2102417420 | root | 2026-11-14 19:16:33 | 51 | 1 |
| 10 | 10 | V10__knowledge_gap.sql | SQL | 1431685422 | root | 2026-11-14 19:16:33 | 30 | 1 |
| 11 | 11 | V11__dose_task.sql | SQL | 1174703798 | root | 2026-11-14 19:16:33 | 34 | 1 |
| 12 | 12 | V12__drug_clinical.sql | SQL | 1736123323 | root | 2026-11-14 19:16:33 | 51 | 1 |
| 13 | 13 | V13__agent_proactive_dialog.sql | SQL | -1589264525 | root | 2026-11-14 19:31:30 | 42 | 1 |
| 16 | 16 | V16__care_knowledge_graph.sql | SQL | 757214871 | root | 2026-11-17 11:04:21 | 150 | 1 |
| 17 | 14 | V14__eda_task_runtime.sql | SQL | -1493700055 | root | 2026-11-17 11:06:16 | 32 | 1 |
| 18 | 15 | V15__eda_evolution.sql | SQL | -1762691681 | root | 2026-11-17 11:06:16 | 8 | 1 |
| 19 | 17 | V17__community_visit_and_care_message.sql | SQL | -180450560 | root | 2026-11-18 15:30:09 | 169 | 1 |
| 20 | 18 | V18__notify_governance.sql | SQL | -1472230664 | root | 2026-11-18 22:26:37 | 532 | 1 |
| 21 | 19 | V19__notify_hourly_budget.sql | SQL | -832890713 | root | 2026-11-18 22:26:38 | 158 | 1 |
| 22 | 20 | V20__platform_enhancements.sql | SQL | -1698662999 | root | 2026-11-18 22:26:38 | 84 | 1 |
| 23 | 21 | V21__rehearsal_live_room.sql | SQL | -1392928742 | root | 2026-11-18 22:35:39 | 145 | 1 |
| 24 | 22 | V22__drop_rehearsal_room.sql | SQL | 932295416 | root | 2026-11-18 22:45:08 | 40 | 1 |
| 25 | 23 | V23__elder_medical_case.sql | SQL | 1115128069 | root | 2026-11-19 13:20:30 | 140 | 1 |
| 26 | 24 | V24__agent_trajectory.sql | SQL | 119131088 | root | 2026-11-20 20:37:58 | 69 | 1 |
| 27 | 25 | V25__elder_agent_preference.sql | SQL | -1134078847 | root | 2026-11-20 20:37:58 | 43 | 1 |
| 28 | 26 | V26__agent_long_memory.sql | SQL | -1885009265 | root | 2026-11-21 21:54:31 | 97 | 1 |
| 29 | 27 | V27__community_admin_extension.sql | SQL | -2059211415 | root | 2026-11-21 21:54:31 | 498 | 1 |
| 30 | 28 | V28__family_care_extensions.sql | SQL | -1676034812 | root | 2026-11-21 21:56:52 | 219 | 1 |
| 31 | 29 | V29__agent_care_task.sql | SQL | 305740737 | root | 2026-11-21 22:08:54 | 75 | 1 |
| 32 | 30 | V30__agent_automation.sql | SQL | -1585951043 | root | 2026-11-28 21:20:42 | 113 | 1 |
| 33 | 31 | V31__emergency_client_event.sql | SQL | 834756006 | root | 2026-12-04 15:52:41 | 190 | 1 |
| 34 | 32 | V32__medication_plan_versioning.sql | SQL | -1783788029 | ylysh_app | 2026-12-06 09:40:48 | 155 | 1 |
| 35 | 33 | V33__medication_event.sql | SQL | 1776347136 | ylysh_app | 2026-12-06 09:40:48 | 65 | 1 |
| 36 | 34 | V34__operation_idempotency.sql | SQL | -304758108 | ylysh_app | 2026-12-06 09:40:48 | 45 | 1 |
| 37 | 35 | V35__caregiver_authorization.sql | SQL | 658306729 | ylysh_app | 2026-12-06 09:40:48 | 75 | 1 |
| 38 | 36 | V36__ocr_field_confirmation.sql | SQL | -1956136248 | ylysh_app | 2026-12-06 09:40:48 | 113 | 1 |
| 39 | 37 | V37__privacy_consent.sql | SQL | -269456562 | ylysh_app | 2026-12-06 10:16:02 | 71 | 1 |
| 40 | 38 | V38__perf_bottleneck_indexes.sql | SQL | -600380488 | ylysh_app | 2026-12-06 15:38:15 | 247 | 1 |
| 41 | 39 | V39__contact_relation_encoding_guard.sql | SQL | 1879918958 | ylysh_app | 2026-12-06 15:38:15 | 14 | 1 |
| 42 | 40 | V40__community_notify_dedupe.sql | SQL | 221566749 | ylysh_app | 2026-12-06 15:38:17 | 2184 | 1 |

补充统计：

- `type` 分布：`BASELINE=1`，`SQL=39`（共 40 个版本）。
- `success=0` 行：**0 条**（无失败迁移）。
- `MAX(version)=40`。
- 模式校验：最后一次 `Successfully validated 41 migrations`，无校验失败。
- `information_schema.tables`：`ylysh_db` 共 **81** 张表。
- `installed_by`：V1–V31 为 `root`（手工/baseline 期），V32–V40 为 `ylysh_app`（应用账号）。

### 2.1 历史异常点（需登记）

1. **乱序记录**：`installed_rank` 16/17/18 对应 version 16/14/15，即 **V16 先于 V14、V15 执行**（V16 于 11-17 11:04，V14/V15 于 11-17 11:06）。说明历史上存在 out-of-order 补跑，而当前配置未开启 `out-of-order`。
2. **baseline 行**：V1 为 `<< Flyway Baseline >>`（2026-11-12），说明库先有结构后纳入 Flyway 管理。
3. **重复执行者**：早期 `root`、后期 `ylysh_app`，权限口径曾变化。
4. **旧制品 WARN**：见 §1，09:43 出现「schema 36 newer than latest available migration 31」。

## 3. 本地 / 测试环境对比

### 3.1 eval 环境（127.0.0.1:3307，`application-eval.yml`）

- 结果：**39 行，最大版本 39**，全部 `success=1`，`installed_by=root`。
- 与线上共同版本（V2–V39）的 **checksum 完全一致**（逐一比对无差异），可推断本地工作区脚本与线上为同一份文件，未被本地修改。
- **缺失**：`V40__community_notify_dedupe.sql`（本地仓库存在，eval 库未执行）。
- 时间线：V1–V30 于 2026-12-04 00:33 批量；V31 于 12-04 15:53；V32–V37 于 12-06 11:42；V38 于 12:43；V39 于 13:52。

### 3.2 dev 环境（localhost:3306，`application-dev.yml`）

- 端口在监听，但 root 空密码被拒（`ERROR 1045 Access denied`），本地无可用凭证。
- **待补证**：dev 库 Flyway 版本与脚本状态，需提供 dev 凭证或由本地开发者执行 §5 的自查脚本。

### 3.3 本地仓库脚本清单

- `src/main/resources/db/migration/`：**40 个 SQL**（V1–V40），与线上版本集合一一对应。
- `事实`：无 `U{n}__*.sql` 回滚脚本；无 `out-of-order` 配置。

### 3.4 差异汇总表

| 项 | 线上 | eval(3307) | dev(3306) | 本地仓库 |
| --- | --- | --- | --- | --- |
| 已应用最高版本 | **40** | **39** | 待补证 | 40（脚本） |
| 迁移行数 | 42（含 baseline） | 39（含 baseline） | 待补证 | — |
| 失败行 | 0 | 0 | 待补证 | — |
| 缺失脚本 | 无 | **缺 V40** | 待补证 | — |
| checksum 一致性 | 基准 | 与线上一致 | 待补证 | 同一份 |
| 冲突脚本 | 无 | 无 | 待补证 | — |
| 乱序执行 | 有（V16 先于 V14/15） | 顺序正常 | 待补证 | — |
| 表数量 | 81 | 待补证 | 待补证 | — |

## 4. 风险与影响

| 级别 | 发现 | 影响 |
| --- | --- | --- |
| 高 | `r1_deploy.sh` 硬编码 `EXPECTED_FLYWAY=31` | 下次部署 preflight 必然 `FAIL`（实际 40 ≠ 31），阻断发布或诱导绕过检查 |
| 高 | 旧制品启动产生 Flyway WARN（36 > 31） | 制品与库版本错位，可能出现「新库跑旧代码」的隐性故障 |
| 中 | eval 停在 V39 | 补跑评估会漏掉 V40 的行为（社区通知去重） |
| 中 | 线上历史乱序（V16 先于 V14/15） | 未来新增脚本若依赖严格顺序假设，存在隐患；当前 validate 通过 |
| 低 | dev 无凭证 | 开发环境无法自证一致性 |
| 低 | V1 为 baseline | 老库结构不受 V1 脚本约束，重构需额外核对 |

## 5. 复核命令（可重复执行）

```bash
# 线上
ssh -i .deploy/id_ed25519 root@47.110.73.0
db_pw=$(grep '^DB_ROOT_PASSWORD=' /opt/yinling/.env | cut -d= -f2-)
docker exec yinling-mysql mysql -uroot -p"$db_pw" -N -e \
 "SELECT installed_rank,version,script,checksum,installed_by,installed_on,execution_time,success \
  FROM ylysh_db.flyway_schema_history ORDER BY installed_rank;"
docker logs --since 720h yinling-api 2>&1 | grep -iE "Migrating schema|Successfully applied|Successfully validated"

# eval
release/yinling-medguard-portable/mysql/bin/mysql.exe \
  --host=127.0.0.1 --port=3307 --user=root --password= -N -e \
 "SELECT COUNT(*),MAX(CAST(version AS UNSIGNED)) FROM ylysh_db.flyway_schema_history;"
```

## 6. 处置建议（按优先级）

1. **立即**：把 `.deploy/server/r1_deploy.sh` 的 `EXPECTED_FLYWAY` 从 31 更新为 40（并在 PR 中说明依据本报告）。否则下一次部署会被误判为 FAIL。
2. **立即**：同步所有生产文档口径至 V40，删除「Flyway 版本 31」表述。
3. **短期**：将 eval(3307) 补跑 V40（本地可执行，不影响线上），使评估环境与线上一致。
4. **短期**：为 dev 环境建立可读凭证或提供自查脚本，补齐三方对比。
5. **中期**：发布流程增加「制品内迁移脚本数 ≥ 线上版本」检查，杜绝旧制品连新库。
6. **中期**：登记乱序历史为已知项；后续迁移保持严格递增，不再 out-of-order。
7. **长期**：为关键迁移补 U 回滚脚本与演练。

## 7. 待补证清单

- dev(3306) 的 Flyway 版本与 checksum。
- 线上 jar 内实际打包的迁移脚本数量（日志与历史表已间接证明含 V40，建议再用 `jar tf` 复核一次）。
- `emergency_event` 之外，V31 幂等键在生产数据的命中情况（用于 SOS 方案的风险量化）。
- 服务器 `yinling-web`（nginx）当前静态资源对应的构建版本。
