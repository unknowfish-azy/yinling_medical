# 30 并发压测性能优化 · 代码修改记录

- 关联方案：[YL-PERF-LT-20261206-04 代码优化方案](./loadtest-30conc-code-optimization-plan-20261206.md)
- 关联报告：YL-PERF-LT-20261206-03 压测报告
- 执行日期：2026-12-06
- 执行范围：仅 OPT-01～OPT-07（Java 后端），不含 P0–P3 前端缺陷清单
- 验证方式：`mvn -o compile`、`mvn -o test`

---

## 一、变更文件与位置对照

### OPT-01 趋势线逐日台账批量化

| 文件 | 位置 | 变更 |
|---|---|---|
| [RiskScoringService.java](../src/main/java/com/example/ylysh/service/RiskScoringService.java#L561-L578) | `trend()` 循环外 L561-570 新增 `duePerDay(...)` 一次批量取 14 天台账；循环内 L574-576 改为 `dueByDay.getOrDefault(day, ...)` | 原实现每天调用 `doseTaskService.dueOn(...)`，一次评分固定打 14 次 DB；现压成 1 次查询 + 内存取值 |

### OPT-02 融合信号循环外批量预取

| 文件 | 位置 | 变更 |
|---|---|---|
| [RiskScoringService.java](../src/main/java/com/example/ylysh/service/RiskScoringService.java#L100-L127) | 原 `analyze(...)` 拆为 4 参入口 / 5 参批量入口 / `analyzeInternal(...)` | 4 参入口仍走 `fusion()` 逐人查询，语义不变；5 参入口接收预取结果 |
| [RiskScoringService.java](../src/main/java/com/example/ylysh/service/RiskScoringService.java#L409-L486) | 新增 `prefetchFusion(...)` 与 `fillCounts(...)`；`Fusion` 记录由 private 提升为 public | 2 次聚合查询（iot_event 心率异常/跌倒）+ 1 次位置查询分组统计夜间外出天数，替代每位老人 3 次查询；查询失败整批标记「不可用」，不把失败当 0 |
| [RiskController.java](../src/main/java/com/example/ylysh/controller/RiskController.java#L79-L86) | `prediction()` 循环前调用 `prefetchFusion(elderIds, now)`，循环内传 `fusionByElder.get(elderId)` | `/api/risk/prediction` 的 3N 次 DB 往返降为固定 3 次 |

### OPT-03 特征计数合并为单次遍历

| 文件 | 位置 | 变更 |
|---|---|---|
| [RiskFeatureExtractor.java](../src/main/java/com/example/ylysh/ml/RiskFeatureExtractor.java#L171-L211) | `features()` 中 6 段 stream 计数（confirmed7/missed7/alert7/confirmed14/missed14/confirmed3/missed3）合并为对 `window14` 的一次 `for` 遍历 | O(n) 时间不变，常数因子显著下降；`alertRate` 分母仍为 `window7.size()`，口径未变 |

### OPT-04 列表授权批量过滤

| 文件 | 位置 | 变更 |
|---|---|---|
| [AuthorizationService.java](../src/main/java/com/example/ylysh/service/AuthorizationService.java#L94-L196) | 新增 `filterAllowedElders(actorId, role, elderIds, domain, action)` | 绑定关系 1 次查询 + 授权 1 次查询，按 elderId 分组后在内存判定；管理员/老人分支保持无 DB；判定优先级与 `canAccess` 完全一致 |
| [AuthorizationService.java](../src/main/java/com/example/ylysh/service/AuthorizationService.java#L425-L433) | 新增私有 `queryGrantsForUser(...)`，按 grantee+domain 一次取齐生效授权 | 供批量过滤复用 |
| [RecordController.java](../src/main/java/com/example/ylysh/controller/RecordController.java#L272-L284) | `authorizedElderIds()` 由 `elderIdsOf(...).stream().filter(canAccess)` 改为调用 `filterAllowedElders` | `/api/record/list`、`/api/record/alerts` 的 2N 次查询降为 2 次；候选集与域/动作口径不变 |

### OPT-05 访问审计缓冲写入

| 文件 | 位置 | 变更 |
|---|---|---|
| [DataAccessLogMapper.java](../src/main/java/com/example/ylysh/mapper/DataAccessLogMapper.java#L14-L27) | 新增 `insertBatch(List<DataAccessLog>)`，复用 MyBatis-Plus 3.5.7 内置批量 `insert(Collection)` | 无需新增 XML；空列表返回 0 |
| [AuthorizationService.java](../src/main/java/com/example/ylysh/service/AuthorizationService.java#L60-L66) | 新增 `AUDIT_BUFFER_LIMIT=100` 与进程内 `auditBuffer` | 达到上限立即 flush |
| [AuthorizationService.java](../src/main/java/com/example/ylysh/service/AuthorizationService.java#L229-L290) | `audit()` 改为 `bufferAudit(entry)`；新增 `@Scheduled(fixedDelay=1000)` `flushAuditBuffer()` 与 `@PreDestroy` `flushAuditOnShutdown()` | 读接口审计由「每请求 1 次 insert」降为「每秒最多 1 批」；批量失败降级逐条并显式告警，不静默丢审计 |

### OPT-06 容器资源对齐

| 文件 | 位置 | 变更 |
|---|---|---|
| [.deploy/server/docker-compose.yml](../../.deploy/server/docker-compose.yml) | api 服务新增 `mem_limit: 640m`、`mem_reservation: 448m`；新增 `JAVA_TOOL_OPTIONS`（GC 日志 + OOM 堆转储至 `/data`） | 实测峰值 421.3 MiB，640m 留足余量；GC/OOM 日志落盘到已挂载的 `/data`，避免目录不存在导致 JVM 启动失败；`-Xms/-Xmx` 仍在启动命令中，避免重复定义 |

### OPT-07 数据库索引补齐

| 文件 | 位置 | 变更 |
|---|---|---|
| [V38__perf_bottleneck_indexes.sql](../src/main/resources/db/migration/V38__perf_bottleneck_indexes.sql) | 新增 4 个索引 | `idx_iot_event_elder_type_time`、`idx_voice_record_elder_status_time`、`idx_auth_grantee_domain_status`、`idx_access_log_created` |

去重结论（与方案示例的差异，均为避免重复索引）：

- `elder_location_point` 已有 `idx_elder_time(elder_id, record_time)`，不再新建 `idx_location_elder_time`；
- `dose_task` 已有 `idx_dose_elder_date(elder_id, due_date, status)`，已覆盖 `tasksBetween` 的查询组合，不再新建。

### 测试同步适配

| 文件 | 位置 | 原因 |
|---|---|---|
| [RecordControllerTest.java](../src/test/java/com/example/ylysh/controller/RecordControllerTest.java#L68-L74) | setUp 桩从 `canAccess` 改为 `filterAllowedElders` 批量接口 | 生产代码改用 OPT-04 批量接口 |
| [AuthorizationServiceTest.java](../src/test/java/com/example/ylysh/service/AuthorizationServiceTest.java#L146-L190) | 审计用例增加 `flushAuditBuffer()` 并校验 `insertBatch`；新增 2 个 `filterAllowedElders` 用例 | 生产代码改为 OPT-05 缓冲写入；补充 OPT-04 判定等价性覆盖 |

---

## 二、与方案的实现偏差说明

1. **OPT-05 真实落点**：方案示例假设审计由 `AuditLogServiceImpl.record` 写入且附带 `resolveUsername` 额外查询；真实代码中 `data_access_log` 由 `AuthorizationService.audit` 直接写入。本次按方案目标（降低审计写放大）落到真实位置，审计字段语义、失败只告警不影响主业务等约束保持不变。
2. **批量插入实现**：方案给出 `insertBatchSomeColumn`/XML 两种示例。项目当前无任何 mapper XML，且 MyBatis-Plus 3.5.7 的 `BaseMapper` 已内置批量 `insert(Collection)`，故在 mapper 中封装同名 `insertBatch`，避免引入新的 XML 模式与额外依赖配置。
3. **索引去重**：如上所述，方案列出的 6 个索引中 2 个已被既有索引前缀覆盖，最终新增 4 个。

---

## 三、验证结果

| 验证项 | 命令 | 结果 |
|---|---|---|
| 语法编译 | `mvn -o -DskipTests compile` | BUILD SUCCESS |
| 受影响单测 | `mvn -o -Dtest=RiskScoringServiceTest,RiskFeatureExtractorTest,AuthorizationServiceTest,RecordControllerTest,DoseTaskServiceMedicationEventTest,DoseLedgerTest test` | Tests run 39, Failures 0, Errors 0 |
| 全量单测 | `mvn -o test` | Tests run 951, Failures 0, Errors 0, Skipped 2 |

功能断言要点：
- `RiskScoringServiceTest` 通过，确认 OPT-01 批量台账后风险分/趋势输出不回归；
- `RiskFeatureExtractorTest`（7 例）通过，确认 OPT-03 合并计数后特征值不变；
- `AuthorizationServiceTest`（11 例，含新增 2 例）通过，确认 OPT-04 批量判定与逐条判定一致、OPT-05 flush 后审计可落库；
- `RecordControllerTest`（3 例）通过，确认 OPT-04 接入后列表分页/越权拦截行为不变。

---

## 四、待现场复核项（不属本次代码修改）

1. 在测试环境执行 Flyway V38 迁移，观察 MySQL 在线 DDL 耗时与是否出现 metadata lock；
2. 重新部署带 `mem_limit`/`JAVA_TOOL_OPTIONS` 的镜像，确认 GC 日志与堆转储路径可写；
3. 按方案验收标准执行 30 并发/60 QPS/600s 复测（risk avg < 15ms、alerts avg < 6ms、CPU 峰值 < 80%、错误率 0）。
