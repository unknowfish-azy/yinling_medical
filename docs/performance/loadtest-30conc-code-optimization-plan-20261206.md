# 30 并发压测性能瓶颈代码优化方案

| 项目 | 内容 |
| --- | --- |
| 文档编号 | YL-PERF-LT-20261206-04 |
| 版本 | V1.0 |
| 密级 | 内部（含生产代码位置与实现细节；禁止外发） |
| 编制日期 | 2026-12-06 |
| 上游报告 | [30 并发用户压测结果报告](file:///e:/ICT/Medical/docs/performance/loadtest-30conc-report-20261206.md)（YL-PERF-LT-20261206-02）、[优化建议报告](file:///e:/ICT/Medical/docs/performance/loadtest-30conc-optimization-report-20261206.md)（YL-PERF-LT-20261206-03） |
| 代码基线 | `e:\ICT\Medical\src\main\java\com\example\ylysh`（对应生产 jar SHA256 `82837551…65e6b0`） |
| 报告用途 | 研发直接据此改代码、验证与回滚 |
| 编制人 | 运维/交付执行组（OPS 主笔） |
| 审核人 | 技术负责人（TL）、后端负责人（BE）、测试负责人（QA）、安全管理员（SEC） |

> 说明：本方案中「瓶颈数据」引自压测实测；「代码位置」为当前源码真实文件、类、方法与行号；「预期效果」为工程预估，需按第四章压测标准复测确认。所有改动须保持对外 JSON 契约与授权语义不变。

---

## 文档控制

### 修订记录

| 版本 | 日期 | 修订人 | 修订内容 | 审核 |
| --- | --- | --- | --- | --- |
| V1.0 | 2026-12-06 | OPS | 首次发布：7 项瓶颈的代码级优化方案、实施顺序、回滚与验证标准 | TL/BE/QA/SEC |

### 术语

| 术语 | 说明 |
| --- | --- |
| N+1 查询 | 循环内逐条查库，N 条数据产生 2N 次以上往返 |
| 批量预取 | 用 `IN` 一次取齐，再内存分组 |
| 特性开关 | 通过配置切换新旧实现，支持灰度与快速回退 |

---

## 一、方案总览

### 1.1 瓶颈 → 优化项映射

| 瓶颈（实测） | 代码位置 | 优化项 | 优先级 |
| --- | --- | --- | --- |
| 风险预测 22.6 ms | `RiskScoringService.trend` L447–476 | OPT-01 逐日应服改批量取数 | P1 |
| 风险预测 22.6 ms | `RiskScoringService.fusion` L326–378 | OPT-02 融合信号批量预取 | P1 |
| 应用 CPU 峰值 99.8% | `RiskFeatureExtractor.features` L143–262 | OPT-03 特征计算单次遍历合并 | P1 |
| 记录预警 9.1 ms | `RecordController.authorizedElderIds` L272–279 + `AuthorizationService.familyAllowed` L180–197 | OPT-04 授权批量判定 | P1 |
| `data_access_log` 线性增长 | `AuthorizationService.audit` L88–107 + `AuditLogServiceImpl.record` L42–61 | OPT-05 审计批量写入 | P1 |
| 内存余量有限 | `.deploy/server/docker-compose.yml` L72 | OPT-06 JVM/容器内存对齐 | P0 |
| 慢查询风险 | `iot_event` / `elder_location_point` / `dose_task` / `voice_record` / `caregiver_authorization` | OPT-07 索引补齐 | P1 |

### 1.2 实施顺序（依赖与收益）

| 顺序 | 优化项 | 依赖 | 预估收益 | 预估成本 |
| --- | --- | --- | --- | --- |
| 1 | OPT-06 JVM/容器内存对齐 | 无 | 消除 OOM 隐患 | 0.5 人日 |
| 2 | OPT-01 风险预测逐日应服批量 | 无 | risk 接口平均延迟下降约 40%–60% | 1 人日 |
| 3 | OPT-04 授权批量判定 | 无 | alerts 接口平均延迟下降约 40%–55% | 1.5 人日 |
| 4 | OPT-03 特征计算单次遍历 | 无 | CPU 峰值下降约 15%–25% | 1 人日 |
| 5 | OPT-02 融合信号批量预取 | OPT-01 稳定后 | risk 接口再降约 10%–20% | 1.5 人日 |
| 6 | OPT-07 索引补齐 | OPT-01/02/04 后评估 | 查询耗时下降、慢查询归零 | 1 人日 |
| 7 | OPT-05 审计批量写入 | SEC 审批 | 降低写放大与读接口耗时 | 2 人日 |

---

## 二、优化项详细方案

> 每项固定四模块：**瓶颈问题描述 / 优化代码示例 / 预期效果 / 验证方法**，并附兼容性风险与回滚。

### OPT-01 风险预测逐日应服改批量取数（P1）

#### 1) 瓶颈问题描述

- **实测**：风险预测接口平均 22.6 ms，为 15 个接口中最重（其余多在 4–7 ms）。
- **定位**：[RiskScoringService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/RiskScoringService.java#L447-L476) 的 `trend()` 在 14 天循环内逐日调用 `doseTaskService.dueOn(elderId, plans, day)`（L459–461）。
- `dueOn`（[DoseTaskService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/DoseTaskService.java#L497-L503)）每次调用 `tasksBetween`（L526–534）执行一次 `dose_task` 查询，**每位老人 14 次 DB 往返**。
- 叠加 `dueLastDays`（L88–92，1 次）与 `fusion`（3 次），单个老人在一次 `/api/risk/prediction` 中约产生 **18 次 DB 往返**，构成 22.6 ms 的主要来源。
- **影响范围**：只读接口 `/api/risk/prediction`，返回 JSON 结构不变。

#### 2) 优化代码示例

复用已有的批量方法 [`DoseTaskService.duePerDay`](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/DoseTaskService.java#L506-L517)（一次 `tasksBetween` 取 14 天台账，再内存切分），替换逐日 `dueOn`：

```java
// RiskScoringService.trend() 内，循环外先取一次
LocalDate today = LocalDate.now();
Map<LocalDate, DoseLedger.Due> dueByDay = (doseTaskService == null || elderId == null)
        ? Map.of()
        : doseTaskService.duePerDay(elderId, plans,
                today.minusDays(WINDOW_DAYS - 1L), today.plusDays(1));

for (int i = WINDOW_DAYS - 1; i >= 0; i--) {
    LocalDate day = today.minusDays(i);
    List<VoiceRecord> dayRecords = byDay.getOrDefault(day, List.of());
    DoseLedger.Due due = dueByDay.getOrDefault(day, new DoseLedger.Due(0, 0, 0));
    MedicationMetrics.Snapshot snapshot = MedicationMetrics.of(dayRecords, due.count());
    // ... 其余不变
}
```

> 语义等价性：`duePerDay` 与逐日 `dueOn` 都基于同一 `plans` 与同一台账窗口，`DoseLedger.dueBetween` 的推算口径一致；`plans` 为空时 `duePerDay` 返回空 Map，`getOrDefault` 回退为 0，与 `DoseLedger.dueOn(plans, List.of(), day)` 结果一致。

#### 3) 预期效果

- 每位老人 DB 往返：约 18 次 → 约 5 次（trend 由 14 次降为 1 次）。
- 风险预测平均延迟：22.6 ms → 预估 9–14 ms（下降约 40%–60%）。
- 高并发下先于其他接口触顶的问题显著缓解。

#### 4) 验证方法

- **功能**：对同一账号调用 `/api/risk/prediction`，逐字段比对改造前后 `trend` 数组（date/total/confirmed/missed/due/adherence）完全一致；无记录、无计划、跨月边界用例各 1 组。
- **性能**：30 并发 / 60 QPS / 600 s 复跑，对比 risk 接口 avg/P95；目标 avg <15 ms、P95 <60 ms。
- **数据库**：开启 Performance Schema / 慢查询日志，统计单次请求的 `dose_task` 查询次数，目标 ≤2 次/人。

#### 兼容性风险与回滚

- **风险**：低。仅替换取数方式，计算口径不变。
- **回滚**：代码回退到 `dueOn` 版本（保留原方法，不改 `DoseTaskService`）；或加特性开关 `risk.trend.batch-enabled` 灰度切换。

---

### OPT-02 风险预测融合信号批量预取（P1）

#### 1) 瓶颈问题描述

- **定位**：[RiskScoringService.fusion](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/RiskScoringService.java#L326-L378) 对每位老人执行 3 次查询：`iot_event` 两次 `selectCount`（L336–344）+ `elder_location_point` 一次 `selectList`（L358–361）。
- **影响**：N 位老人产生 3N 次查询；与 OPT-01 叠加放大往返。
- **影响范围**：只读，`fusion` 仅用于扣分与回传证据字段。

#### 2) 优化代码示例

在 `RiskController.prediction` 循环外一次取齐，传入 `analyze`：

```java
// RiskController.prediction()：循环前批量预取（聚合查询用 selectMaps）
LocalDateTime from = LocalDateTime.now().minusDays(7);
Map<Long, Integer> heartByElder = iotEventMapper.selectMaps(
        Wrappers.<IotEvent>query()
                .select("elder_id", "COUNT(*) AS cnt")
                .in("elder_id", elderIds)
                .eq("event_type", "heart_rate")
                .in("level", List.of("warning", "danger"))
                .ge("create_time", from)
                .groupBy("elder_id"))
        .stream().collect(Collectors.toMap(
                m -> ((Number) m.get("elder_id")).longValue(),
                m -> ((Number) m.get("cnt")).intValue(), (a, b) -> a));
// elder_location_point 同理一次 IN 查询后按 elderId 分组统计夜间天数
```

并在 `RiskScoringService` 增加重载 `analyze(elderId, name, records, plans, Fusion preloaded)`，原 `analyze` 委托新方法（默认走原 `fusion`），保证单老人调用（如其他入口）语义不变。

> 若 SELECT 聚合在 MyBatis-Plus 下不便，可用 `selectMaps(Wrappers.query().select("elder_id","COUNT(*) cnt")...groupBy("elder_id"))`，或用 `listMaps`。**注意**：原代码对查询异常做了「不可用」标记（`vitalsUnavailable`/`locationUnavailable`），批量版需保留该语义（整批失败时全部标记不可用），不可把失败当成 0。

#### 3) 预期效果

- DB 往返：每位老人 fusion 3 次 → 全局 2 次（iot + location 各 1）。
- 风险预测平均延迟在 OPT-01 基础上再降约 10%–20%。

#### 4) 验证方法

- **功能**：构造有/无 `iot_event`、有/无 `elder_location_point`、查询异常三类数据，验证 `fusion` 的 `heartAlerts7/falls7/nightOut7` 与「不可用」标记一致。
- **性能**：复跑压测，risk 接口 avg 目标 <12 ms。

#### 兼容性风险与回滚

- **风险**：中。聚合查询与分组统计需严格对齐原逻辑（尤其异常降级语义）。
- **回滚**：保留原 `fusion` 方法，通过开关决定是否走预取；或回退 jar。

---

### OPT-03 特征计算单次遍历合并（P1）

#### 1) 瓶颈问题描述

- **实测**：API 容器单核 CPU 峰值 99.8%（平均 23.3%），瞬时打满。
- **定位**：[RiskFeatureExtractor.features](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/ml/RiskFeatureExtractor.java#L143-L262) 对同一 `window14` 反复遍历：
  - `count(window7/window14, ...)` 4 次（L171–175）；
  - `confirmed3` / `missed3` 各 1 次 stream（L176–184）；
  - 时段/计划统计 1 次（L203–227）；
  - 连续漏服 1 次（L234–243）。
- `forecast()`（[RiskScoringService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/RiskScoringService.java#L486-L620)）对每个未来剂次调用 `features`，若模型已训练还会 `counterfactual` 再算一次（约 2× CPU）。
- **影响**：CPU 热点，无 DB 副作用，风险最低。

#### 2) 优化代码示例

将 L171–184 的 6 次遍历合并为 1 次（`window7` 列表保留，用于告警率分母）：

```java
long confirmed7 = 0, missed7 = 0, alert7 = 0;
long confirmed14 = 0, missed14 = 0, confirmed3 = 0, missed3 = 0;
for (VoiceRecord r : window14) {
    Integer st = r.getStatus();
    boolean isConfirmed = Integer.valueOf(VoiceRecord.STATUS_CONFIRMED).equals(st);
    boolean isMissed = Integer.valueOf(VoiceRecord.STATUS_SUSPECTED).equals(st)
            || Integer.valueOf(VoiceRecord.STATUS_SEVERE).equals(st);
    boolean in3 = !r.getCreatedAt().isBefore(day3);
    if (isConfirmed) confirmed14++;
    if (isMissed) missed14++;
    if (in3) {
        if (isConfirmed) confirmed3++;
        if (isMissed) missed3++;
    }
    if (!r.getCreatedAt().isBefore(day7)) {
        if (isConfirmed) confirmed7++;
        if (isMissed) missed7++;
        if (Integer.valueOf(VoiceRecord.STATUS_ALERT).equals(st)) alert7++;
    }
}
```

> `window7.isEmpty() ? 0 : clamp(alert7 * 1.0 / window7.size())` 分母仍取 `window7`，保持原口径。

进一步可在 `forecast()` 中缓存每个 `(planId, day)` 的 `features`，避免 `counterfactual` 重复计算同一基准特征。

#### 3) 预期效果

- `features` 遍历次数由 6–8 次降为 2 次（构建 window + 单次统计）。
- 应用单核峰值：99.8% → 预估 <80%；平均 CPU 小幅下降。

#### 4) 验证方法

- **功能**：对历史数据逐条比对 `features` 返回的 15 维特征值与改造前完全一致（重点：`missRate3/7/14`、`slotMissRate`、`planMissRate`、`streak`、`pendingBefore`、`alertRate7`）。
- **性能**：复跑压测，对比 API 容器 CPU 峰值与均值。

#### 兼容性风险与回滚

- **风险**：低。纯计算重构，无 IO 与状态变更。
- **回滚**：代码回退；无数据迁移。

---

### OPT-04 记录预警授权批量判定（P1）

#### 1) 瓶颈问题描述

- **实测**：记录预警接口平均 9.1 ms（15 接口中第二重）。
- **定位**：[RecordController.authorizedElderIds](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/controller/RecordController.java#L272-L279) 对每个老人调用 `authorizationService.canAccess(...)`；[AuthorizationService.familyAllowed](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/AuthorizationService.java#L180-L197) 内部执行 `bindingOf`（1 次 DB）+ `queryGrants`（1 次 DB），**每位老人 2 次 DB 往返**，N 位老人即 2N 次。
- `alerts()` 自身还有 3 次查询（count、DISTINCT elder_id、分页 list），但授权 N+1 是主因。
- **影响范围**：只读授权判定，必须保持判定结果与优先级不变。

#### 2) 优化代码示例

在 `AuthorizationService` 增加批量方法，两次查询取齐后在内存判定（保持 `canAccess` 的域/动作归一化、角色优先级、`hasValidGrant` 语义）：

```java
public List<Long> filterAllowedElders(Long actorId, String role, Collection<Long> elderIds,
                                      String domain, String action) {
    List<Long> ids = elderIds == null ? List.of() : elderIds.stream()
            .filter(Objects::nonNull).distinct().toList();
    if (ids.isEmpty() || actorId == null) return List.of();
    String safeDomain = normalizeDomain(domain);
    String safeAction = normalizeAction(action);
    if (safeDomain == null || safeAction == null) return List.of();

    if (UserContext.ROLE_ADMIN.equalsIgnoreCase(role)) return ids;
    if (UserContext.ROLE_ELDER.equalsIgnoreCase(role)) {
        return ids.stream().filter(actorId::equals).toList();
    }

    if (UserContext.ROLE_FAMILY.equalsIgnoreCase(role)) {
        List<FamilyElder> bindings = familyElderService.list(                  // 1 次
                Wrappers.<FamilyElder>lambdaQuery()
                        .eq(FamilyElder::getUserId, actorId)
                        .eq(FamilyElder::getStatus, FamilyElder.STATUS_ACTIVE));
        Map<Long, FamilyElder> bindingMap = bindings.stream()
                .filter(b -> FamilyElder.STATUS_ACTIVE.equals(b.getStatus()))
                .collect(Collectors.toMap(FamilyElder::getElderId, b -> b, (a, b) -> a));
        List<CaregiverAuthorization> grants = queryGrantsForUser(
                CaregiverAuthorization.TYPE_FAMILY, actorId, safeDomain);            // 1 次
        Map<Long, List<CaregiverAuthorization>> grantsByElder = grants.stream()
                .collect(Collectors.groupingBy(CaregiverAuthorization::getElderId));

        List<Long> allowed = new ArrayList<>();
        for (Long elderId : ids) {
            FamilyElder b = bindingMap.get(elderId);
            if (b == null) continue;
            List<CaregiverAuthorization> g = grantsByElder.getOrDefault(elderId, List.of());
            if (!g.isEmpty()) {
                if (hasValidGrant(g, safeDomain, safeAction)) allowed.add(elderId);
            } else if (CaregiverAuthorization.ACTION_WRITE.equals(safeAction)) {
                if (!FamilyElder.ROLE_VIEWER.equals(b.getRole())
                        && (CaregiverAuthorization.DOMAIN_MEDICATION.equals(safeDomain)
                         || CaregiverAuthorization.DOMAIN_RECORD.equals(safeDomain))) {
                    allowed.add(elderId);
                }
            } else {
                allowed.add(elderId);
            }
        }
        return allowed;
    }
    // community 分支：同理一次查 CommunityUser 与 Elder，内存判定
    return List.of();
}

/** 按授权人 + 数据域一次取齐，替代逐老人 queryGrants */
private List<CaregiverAuthorization> queryGrantsForUser(String granteeType, Long granteeId,
                                                        String domain) {
    return authorizationMapper.selectList(new QueryWrapper<CaregiverAuthorization>()
            .eq("grantee_type", granteeType)
            .eq("grantee_id", granteeId)
            .eq("data_domain", domain)
            .eq("status", CaregiverAuthorization.STATUS_ACTIVE));
}
```

`RecordController.authorizedElderIds` 改为：

```java
private List<Long> authorizedElderIds() {
    return authorizationService.filterAllowedElders(
            UserContext.getUserId(), UserContext.getRole(),
            familyElderService.elderIdsOf(UserContext.getUserId()),
            CaregiverAuthorization.DOMAIN_RECORD, CaregiverAuthorization.ACTION_READ);
}
```

#### 3) 预期效果

- 授权相关 DB 往返：2N 次 → 2 次。
- 记录预警平均延迟：9.1 ms → 预估 4–6 ms（下降约 40%–55%）。

#### 4) 验证方法

- **功能**：对绑定/未绑定、viewer 角色、显式授权有效/过期/撤销、跨域等组合，比对 `filterAllowedElders` 与逐条 `canAccess` 的结果集合完全一致；覆盖 `alerts`、`list`、`board`、`dose-task/*` 等所有调用 `authorizedElderIds` 的入口。
- **性能**：复跑压测，alerts 接口 avg 目标 <6 ms；授权查询次数 ≤2/请求。

#### 兼容性风险与回滚

- **风险**：中。授权是安全边界，必须保证判定优先级与有效期语义不变；`community` 分支的批量化需单独设计。
- **回滚**：保留 `canAccess` 原方法，`authorizedElderIds` 可切换回逐条调用（特性开关）。

---

### OPT-05 审计批量写入（P1，需 SEC 审批）

#### 1) 瓶颈问题描述

- **实测**：`data_access_log` 由 14 增至 16，仅只读压测即产生写入；`canAccessAndAudit` 每次敏感读取同步写一条审计。
- **定位**：[AuthorizationService.audit](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/AuthorizationService.java#L88-L107) 逐条 `insert`；[AuditLogServiceImpl.record](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/impl/AuditLogServiceImpl.java#L42-L61) 还会 `resolveUsername` 额外查一次用户表（L47–52），即**每条审计 2 次 DB 往返**。
- **影响**：读接口被审计写放大拖慢，且审计表随访问量线性膨胀。

#### 2) 优化代码示例

方案 A（保守，推荐）：**同请求聚合 + 定时批量 flush**，保留同步语义降级。

```java
// AuditLogServiceImpl：缓冲 + 定时批量落库
private final List<DataAccessLog> buffer = new ArrayList<>();

public void record(String action, String resourceType, Object resourceId,
                   String detail, Long elderId) {
    DataAccessLog entry = buildEntry(action, resourceType, resourceId, detail, elderId);
    synchronized (buffer) {
        buffer.add(entry);
        if (buffer.size() >= 100) flush();
    }
}

@Scheduled(fixedDelay = 1000)
public void flush() {
    List<DataAccessLog> batch;
    synchronized (buffer) {
        if (buffer.isEmpty()) return;
        batch = new ArrayList<>(buffer);
        buffer.clear();
    }
    try {
        accessLogMapper.insertBatchSomeColumn(batch);   // 需启用 MyBatis-Plus 批量注入器
    } catch (RuntimeException e) {
        log.warn("审计批量写入失败，降级逐条：{}", e.getMessage());
        batch.forEach(accessLogMapper::insert);
    }
}
```

方案 B：仅对「读授权通过」的审计异步，拒绝/敏感操作保持同步（写路径不变）。

> 关键约束：进程退出前需 flush（`@PreDestroy`）；审计丢失窗口必须经 SEC 评估确认可接受。

#### 3) 预期效果

- 每条审计 DB 往返：2 次 → 批量均摊（约 1/N 次）。
- 读接口耗时下降，审计表写压力与增长速率下降。

#### 4) 验证方法

- **功能**：对比改造前后 `data_access_log` 的 action/resource_type/resource_id/decision/reason/elder_id 一致性；异常路径（批量失败）降级逐条不丢。
- **数据完整性**：压测后核对审计条数与请求数比例符合预期；进程重启场景验证缓冲 flush。
- **性能**：复跑压测，观察读接口 avg 与 `data_access_log` 增量。

#### 兼容性风险与回滚

- **风险**：高（合规与审计完整性）。**必须经 SEC 审批**，并明确可接受的丢失窗口。
- **回滚**：开关切回同步逐条写入；代码不删原 `record` 同步路径。

---

### OPT-06 JVM / 容器内存对齐（P0）

#### 1) 瓶颈问题描述

- **实测**：API 内存 387.7→421.3 MiB（10 分钟 +33.6 MiB），宿主可用内存 546–608 MB，余量有限。
- **定位**：[docker-compose.yml](file:///e:/ICT/Medical/.deploy/server/docker-compose.yml#L72) 启动参数为 `java -Xms256m -Xmx384m`，但 `yinling-api` 服务**未设置 `mem_limit`**，堆上限与容器/宿主容量未形成硬约束，存在超限风险。

#### 2) 优化代码/配置示例

```yaml
# .deploy/server/docker-compose.yml（yinling-api 服务段）
mem_limit: 640m
mem_reservation: 448m
environment:
  JAVA_TOOL_OPTIONS: >-
    -Xms256m -Xmx384m
    -Xlog:gc*:file=/opt/yinling/logs/gc.log:time,uptime:filecount=5,filesize=10m
    -XX:+HeapDumpOnOutOfMemoryError
    -XX:HeapDumpPath=/opt/yinling/logs/heapdump.hprof
```

> 说明：`-Xmx384m` 已适配当前数据规模；核心是补齐容器内存硬上限与 GC/OOM 诊断日志，不盲目加堆。

#### 3) 预期效果

- 消除容器无上限超用风险；OOM 与 GC 有据可查；为 OPT-03 的峰值归因提供日志。

#### 4) 验证方法

- 压测复跑，观察容器内存曲线不触顶；`gc.log` 正常生成；`docker stats` 内存 ≤640 MiB。

#### 兼容性风险与回滚

- **风险**：低。`mem_limit` 设置过低会触发 OOMKilled，需按实测（峰值 421 MiB）留足余量。
- **回滚**：移除 `mem_limit`/环境变量即可。

---

### OPT-07 索引补齐（P1）

#### 1) 瓶颈问题描述

- 风险接口的查询字段组合缺少覆盖索引，数据量增长后存在慢查询与扫描放大风险（当前数据量小，未触发慢查询，故列为预防性 P1）。

#### 2) 优化 SQL 示例

```sql
-- iot_event：fusion 按 elder_id + event_type + create_time 计数
CREATE INDEX idx_iot_event_elder_type_time
    ON iot_event (elder_id, event_type, create_time);

-- elder_location_point：按 elder_id + record_time 取夜间位置
CREATE INDEX idx_location_elder_time
    ON elder_location_point (elder_id, record_time);

-- dose_task：按 elder_id + due_date 取台账
CREATE INDEX idx_dose_task_elder_date
    ON dose_task (elder_id, due_date);

-- voice_record：alerts/list 按 elder_id + status + created_at
CREATE INDEX idx_voice_record_elder_status_time
    ON voice_record (elder_id, status, created_at);

-- caregiver_authorization：OPT-04 批量按 grantee + domain + status
CREATE INDEX idx_auth_grantee_domain_status
    ON caregiver_authorization (grantee_type, grantee_id, data_domain, status);

-- data_access_log：按时间归档/清理
CREATE INDEX idx_access_log_created ON data_access_log (created_at);
```

> 以上索引须先与 `V1__baseline.sql`、`V11__dose_task.sql`、`V35__caregiver_authorization.sql` 等既有索引去重，避免重复创建。

#### 3) 预期效果

- 相关查询走索引，降低扫描与慢查询风险；为 OPT-01/02/04 的批量查询提供稳定执行计划。

#### 4) 验证方法

- 对每个索引执行 `EXPLAIN`，确认目标查询 `type` 为 `ref`/`range` 且命中新索引；对比创建前后查询耗时。

#### 兼容性风险与回滚

- **风险**：低。MySQL 8 在线 DDL（`INPLACE`）不锁写；但需避开业务高峰，逐条创建。
- **回滚**：`DROP INDEX`；索引不影响数据正确性。

---

## 三、实施顺序与回滚方案

### 3.1 推荐顺序

1. **OPT-06（P0）**：配置项，先行，零代码风险。
2. **OPT-01 → OPT-04 → OPT-03 → OPT-02 → OPT-07 → OPT-05**：按「收益/风险比」排序，前两项直接命中实测最重的两个接口；OPT-05 最后且需 SEC 审批。

### 3.2 通用回滚方案

| 层级 | 回滚手段 | 适用 |
| --- | --- | --- |
| 代码级 | 保留原方法，特性开关切换新旧实现 | OPT-01/02/03/04/05 |
| 版本级 | 回退 jar 与 dist（L1 应用回滚，≤30 s） | 任一优化引发回归 |
| 配置级 | 移除 `mem_limit`/`JAVA_TOOL_OPTIONS` | OPT-06 |
| 数据库级 | `DROP INDEX`（不影响数据） | OPT-07 |

> 所有优化均不修改表结构与写路径契约，无需结构回滚（L3）。

---

## 四、压测验证标准

### 4.1 统一压测口径（复用已验证方案）

| 参数 | 取值 |
| --- | --- |
| 并发 / 目标 QPS | 30 / 60 |
| 预热 / 正式时长 | 60 s / 600 s |
| 入口 | `http://127.0.0.1/backend` |
| 数据集 | 与本次压测一致 |
| 判定阈值 | 错误率 <0.5%、超时率 ≤5%、P95 ≤500 ms、无 OOM/重启、核心表不变 |

### 4.2 分项验收目标（基于本次实测）

| 优化项 | 观测指标 | 基线 | 目标 |
| --- | --- | --- | --- |
| OPT-01 | risk 接口 avg | 22.6 ms | <15 ms |
| OPT-02 | risk 接口 avg | 22.6 ms | 较 OPT-01 再降 ≥10% |
| OPT-03 | API 单核 CPU 峰值 | 99.8% | <80% |
| OPT-04 | alerts 接口 avg | 9.1 ms | <6 ms |
| OPT-05 | 读接口 avg / 审计增量 | 实测 | 下降且不丢审计 |
| OPT-06 | 容器内存 / GC 日志 | 421.3 MiB | ≤640 MiB 且日志可查 |
| OPT-07 | 慢查询数 | 0 | 保持 0 |

### 4.3 通过条件

- 全部 P0 项完成；P1 项至少 OPT-01、OPT-04 完成并复测达标。
- 功能断言不回归：`/api/risk/prediction`、`/api/record/alerts`、`/api/record/list`、`/api/dose-task/*` 的返回结构与授权行为与基线一致。
- 压测错误率 0、超时率 0、无 OOM、无长事务。

---

## 五、兼容性风险与功能影响范围汇总

| 优化项 | 对外契约影响 | 授权/安全影响 | 数据影响 | 风险等级 |
| --- | --- | --- | --- | --- |
| OPT-01 | 无（trend 字段不变） | 无 | 无 | 低 |
| OPT-02 | 无（fusion 字段不变） | 无 | 无 | 中（异常降级语义） |
| OPT-03 | 无（特征值不变） | 无 | 无 | 低 |
| OPT-04 | 无（过滤结果不变） | **高**（须逐组合比对） | 无 | 中 |
| OPT-05 | 无 | **高**（审计完整性，SEC 审批） | 写入时序变化 | 高 |
| OPT-06 | 无 | 无 | 无 | 低 |
| OPT-07 | 无 | 无 | 仅索引 | 低 |

**共同约束**：所有改动不得改变 `/api/risk/prediction`、`/api/record/alerts`、`/api/dose-task/*` 的 JSON 结构、HTTP 状态码与授权判定结果；不得引入写路径行为变化；灰度期间以特性开关控制，异常即回退。

---

## 附录：代码位置索引

| 文件 | 关键位置 |
| --- | --- |
| [RiskController.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/controller/RiskController.java#L60-L115) | `prediction()` L60–115（预取 L73–99，循环 L102–109） |
| [RiskScoringService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/RiskScoringService.java#L326-L378) | `fusion()` L326–378、`trend()` L447–476、`dueLastDays()` L88–92、`forecast()` L486–620 |
| [RiskFeatureExtractor.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/ml/RiskFeatureExtractor.java#L143-L262) | `features()` L143–262（多次遍历 L171–243） |
| [RecordController.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/controller/RecordController.java#L94-L148) | `alerts()` L94–148、`authorizedElderIds()` L272–279 |
| [AuthorizationService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/AuthorizationService.java#L180-L197) | `familyAllowed()` L180–197、`queryGrants()` L229–237、`audit()` L88–107 |
| [AuditLogServiceImpl.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/impl/AuditLogServiceImpl.java#L42-L61) | `record()` L42–61 |
| [DoseTaskService.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/service/DoseTaskService.java#L497-L534) | `dueOn()` L497–503、`duePerDay()` L506–517、`tasksBetween()` L526–534 |
| [docker-compose.yml](file:///e:/ICT/Medical/.deploy/server/docker-compose.yml#L72) | JVM 参数 L72 |
