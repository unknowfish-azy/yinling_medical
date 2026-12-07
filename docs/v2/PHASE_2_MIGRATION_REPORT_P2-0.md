# P2-0 数据库迁移结果报告

- 报告时间：2026-12-07 15:54
- 执行人：Trae Agent（本地 eval 环境）
- 结论：**迁移成功，数据完整性与服务可用性验证通过**

---

## 1. 执行范围

| 项 | 值 |
| --- | --- |
| 目标库 | `ylysh_db` @ `127.0.0.1:3307`（本地 eval，MySQL 8.0） |
| 迁移工具 | Flyway 10.10.0（独立 classpath 运行，未走应用启动） |
| 迁移脚本来源 | `src/main/resources/db/migration` 字节级复制的隔离副本 V1–V41 |
| 迁移前版本 | 40 |
| 迁移后版本 | 41 |
| 本次应用脚本 | `V41__emergency_delivery_status.sql` |
| 生产库 | **未触碰**（47.110.73.0 无凭证、无操作） |

> 说明：工作区存在并行进程新增的 `V42__care_subject.sql`（未提交、未跟踪）。
> 本次迁移使用隔离副本，仅执行 V1–V41，**V42 未纳入本次迁移**。

## 2. 前置授权配置（对应要求 1）

- `.deploy/server/r1_deploy.sh` 已纳管，`EXPECTED_FLYWAY` 由 40 更新为 **41**（提交 `089b6e5`）。
- `.deploy/id_ed25519` 仍被 `.gitignore:44` 忽略，`git check-ignore` 复核通过，私钥未入库。

## 3. 备份（可回滚）

| 项 | 值 |
| --- | --- |
| 路径 | `C:\Users\33908\AppData\Local\Temp\ylysh_pre_v41_20261207_154753.sql` |
| 大小 | 315,408 bytes |
| 完成标记 | 文件尾部 `Dump completed on 2026-12-07 15:47:55` |
| 内容校验 | 含 `CREATE TABLE emergency_event` 1 处、`INSERT INTO emergency_event` 1 处 |

## 4. 迁移执行日志（关键行）

日志文件：`C:\Users\33908\AppData\Local\Temp\ylysh_fw41\flyway_v41.log`

```
15:51:42.682 INFO  FlywayExecutor - Database: jdbc:mysql://127.0.0.1:3307/ylysh_db (MySQL 8.0)
15:51:44.187 INFO  DbValidate     - Successfully validated 41 migrations (execution time 00:00.044s)
15:51:44.212 INFO  DbMigrate      - Current version of schema `ylysh_db`: 40
15:51:44.248 INFO  DbMigrate      - Migrating schema `ylysh_db` to version "41 - emergency delivery status"
15:51:44.944 INFO  DbMigrate      - Successfully applied 1 migration to schema `ylysh_db`, now at version v41 (execution time 00:00.618s)
```

- 校验：41 条迁移全部通过（`validate-on-migrate`）
- 执行：1 条，耗时 618ms
- 异常：无

## 5. 数据完整性验证

### 5.1 Flyway 历史

| 指标 | 值 |
| --- | --- |
| 当前版本 | 41 |
| 历史总条数 | 41 |
| 失败条数 | 0 |
| 最新一条 | version 41 / `emergency delivery status` / `V41__emergency_delivery_status.sql` / success=1 |

### 5.2 表结构与行数

| 表 | 行数 | 说明 |
| --- | --- | --- |
| `emergency_event` | 3 | 与迁移前一致，原 3 行（id 57/58/59）完整 |
| `medication_plan` | 3 | 无变化 |
| `dose_task` | 72 | 无变化 |
| `elder` | 3 | 无变化 |
| `agent_pending_action` | 0 | 无变化 |

### 5.3 V41 新增列（均已存在，类型正确）

| 列 | 类型 |
| --- | --- |
| `notify_status` | varchar(16) |
| `work_order_status` | varchar(16) |
| `work_order_no` | varchar(64) |
| `delivery_fail_reason` | varchar(255) |

## 6. 服务可用性验证

应用进程：PID 72048，`com.example.ylysh.YlyshApplication --spring.profiles.active=dev,eval --server.port=8080`，启动于 2026-12-06 13:52:30。

`GET http://127.0.0.1:8080/actuator/health`：

```json
{"status":"UP","components":{"db":{"status":"UP","details":{"database":"MySQL","validationQuery":"isValid()"}},"diskSpace":{"status":"UP", ...},"ping":{"status":"UP"}}}
```

- 应用存活、进程未重启、未因迁移中断。
- `db` 组件 UP，说明数据源连接与校验正常。
- 备注：首次探测 `/actuator/health` 曾返回空响应，本次复核稳定返回 UP，判定为瞬时抖动，非迁移影响。

## 7. 风险与遗留项

1. **并行进程未提交产物**：`V42__care_subject.sql`、`CareSubject*.java`、`CareSubjectServiceTest.java`、`docs/v2/PHASE_2_ARCHITECTURE_PLAN.md`、`PHASE_2_BACKLOG_REGISTER.md`、`PHASE_2_M2_SCHEDULE.md`、`docs/evaluation/*`、`FlywayMigrationTest.java` 均为未提交/未跟踪状态，工作区未真正冻结。
2. **V42 将被自动套用**：V42 已存在于 `src/main/resources/db/migration`。下次应用启动时 Flyway 会自动执行 V42（当前库为 41，V42 处于 pending）。需先确认该迁移脚本与 `FlywayMigrationTest.java` 改动的归属，否则可能出现非预期变更。
3. 全部提交仅本地，**未 push、未部署生产**。
4. `.gitignore` 第 43 行注释「本产地产物」为笔误，应为「本地」，建议后续修正。

## 8. 结论

P2-0 迁移在本地 eval 库（3307）完成 V40 → V41，脚本校验、结构变更、数据行数、服务健康四项验证全部通过，无异常。未触发要求 5 的「异常终止」条件。后续重启应用前需先处理并行进程的 V42。
