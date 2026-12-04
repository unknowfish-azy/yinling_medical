# H1 用药计划生命周期模块技术方案

> 日期：2026-12-04
> 范围：用药计划的创建、编辑、暂停、恢复、完成、删除、历史追溯
> 关联：H2 用药方案分组模型、H4 重复校验、现有 `dose_task` 应服剂次台账
> 状态：设计稿，供评审后实施；本文不包含代码改动

---

## 一、背景与目标

### 1.1 现状

当前 `medication_plan` 一条记录表示“一位老人 + 一种药 + 一个提醒时间”：

- 实体：[MedicationPlan.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/entity/MedicationPlan.java#L14-L57)
- REST 只有新增与查询：[MedicationPlanController.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/controller/MedicationPlanController.java#L39-L74)
- 页面只能新增，列表与详情没有编辑/停用/删除入口：[PlanManage.vue](file:///e:/ICT/Medical/ylysh-web/src/views/PlanManage.vue#L602-L674)
- 智能体侧已有“修改/删除计划”的能力：[AgentFamilyToolCatalog.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/AgentFamilyToolCatalog.java#L1740-L1844)

结果是：家属在页面上无法完成“出院停药、剂量调整、疗程结束、误建删除”等高频动作，只能求助智能体或直接改库；不同入口的权限、审计、通知口径也不一致。

### 1.2 目标

1. 让用药计划具备完整生命周期：**创建 → 启用 → 暂停 → 恢复 → 完成 → 删除/恢复**。
2. 所有入口（页面、语音、智能体、MCP）走同一套领域服务和同一套校验。
3. 状态变化与应服剂次台账、通知、审计、缓存保持一致。
4. 历史数据不丢：停药/删除只影响未来剂次，不改写已发生的台账。
5. 支持并发安全、幂等和可回滚。

### 1.3 非目标

- 不在本模块内实现“处方/医嘱”审核流。
- 不替代医生判断，不输出调药建议。
- 不在本模块内改造药品主数据与相互作用规则库。

---

## 二、领域模型

### 2.1 生命周期节点

| 节点 | `status` | 含义 | 是否物化未来剂次 | 是否出现在“在服”列表 |
| --- | ---: | --- | --- | --- |
| 启用 ACTIVE | 1 | 正在执行，按提醒时间生成应服剂次 | 是 | 是 |
| 暂停 PAUSED | 0 | 家属主动暂停，保留历史，不再生成未来剂次 | 否 | 否（可在“已暂停”筛选） |
| 完成 COMPLETED | 2 | 到达疗程结束日期，系统自动完成 | 否 | 否（可在“已完成”筛选） |
| 删除 DELETED | 0 + `deleted=1` | 逻辑删除，默认列表不可见，保留历史与审计 | 否 | 否（仅“回收站”可见） |

> 说明：现有 UI 已出现 `status=2` 的“已完成”文案，但实体只定义了 0/1。本方案把 2 正式纳入状态机，避免前后端口径不一致。

### 2.2 新增字段

在 `medication_plan` 上增量增加，保持旧字段兼容：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `regimen_id` | BIGINT NULL | 所属用药方案，来自 H2；未迁移前为空 |
| `normalized_name` | VARCHAR(128) NULL | 药名归一化结果，用于重复校验与分组 |
| `start_date` | DATE NULL | 疗程开始日期；为空表示立即开始 |
| `end_date` | DATE NULL | 疗程结束日期；为空表示长期 |
| `version` | INT NOT NULL DEFAULT 0 | 乐观锁版本 |
| `stopped_reason` | VARCHAR(255) NULL | 暂停/删除原因，便于审计与复盘 |
| `deleted_at` | DATETIME NULL | 逻辑删除时间 |

索引：

- `idx_plan_elder_status (elder_id, status, deleted)`
- `idx_plan_elder_name_time (elder_id, normalized_name, remind_time)`
- `idx_plan_regimen (regimen_id)`

### 2.3 关联数据

| 数据 | 关系 | 生命周期规则 |
| --- | --- | --- |
| `dose_task` | `plan_id` 关联 | 暂停/完成/删除只取消**未来且仍为 PENDING** 的剂次；已服/漏服/跳过/取消不改写 |
| `voice_record` | `record_id` 关联剂次 | 不删除、不改写；保留证据链 |
| `medication_regimen` | `regimen_id` 关联 | 计划变更不自动改方案；方案变更通过 H2 的批量操作完成 |
| `audit_log` | 业务动作 | 每次状态变化写一条，包含操作人、入口、原因、前后状态 |
| `notify_log` | 通知去重 | 变更通知使用 `plan:{action}:{planId}:{version}` 作为业务键 |

---

## 三、状态流转规则

### 3.1 合法流转

| 当前状态 | 动作 | 目标状态 | 触发方 | 关键副作用 |
| --- | --- | --- | --- | --- |
| 无 | 创建 | ACTIVE | 页面/语音/智能体/MCP | 校验重复；写审计；通知其他家属；按 `start_date` 物化 |
| ACTIVE | 暂停 | PAUSED | 家属/智能体 | 取消未来 PENDING 剂次；写原因；通知；缓存失效 |
| PAUSED | 恢复 | ACTIVE | 家属/智能体 | 校验 `end_date`；重新物化未来 8 天；通知 |
| ACTIVE | 完成 | COMPLETED | 调度器/手动 | 到达 `end_date` 后自动；取消未来剂次；通知 |
| PAUSED | 完成 | COMPLETED | 手动 | 仅允许在已过 `end_date` 或明确结疗时 |
| ACTIVE/PAUSED/COMPLETED | 删除 | DELETED | 家属/智能体 | 逻辑删除；取消未来剂次；写原因；通知 |
| DELETED | 恢复 | PAUSED | 家属/管理员 | 30 天保留期内允许；恢复后不自动启用 |
| COMPLETED | 恢复 | ACTIVE | 家属 | 仅当延长 `end_date` 后允许 |

### 3.2 非法流转

以下情况必须拒绝，返回业务错误而不是静默成功：

- DELETED → ACTIVE 直接恢复（必须先恢复为 PAUSED，再显式启用）。
- COMPLETED → ACTIVE 但 `end_date` 仍早于今天。
- PAUSED → COMPLETED 但未到结束日期且未提供 `reason=doctor_stop`。
- 只读家庭成员发起任何写操作。
- 计划不属于当前账号绑定老人。
- `version` 不匹配（并发修改）。

### 3.3 状态机实现建议

在 `MedicationPlan` 上增加纯函数：

```java
public static boolean canTransit(Integer from, Integer to) { ... }
public static void assertCanTransit(Integer from, Integer to) { ... }
```

与 `DoseTask.canTransit` 保持同样的“只前进、不回退”原则：

- 终态：DELETED。
- COMPLETED 可通过“延长疗程 + 恢复”重新进入 ACTIVE。
- 复用 `DoseTask.isTerminal` 的思路，避免状态回退造成台账已取消又被算成应服。

---

## 四、接口设计

### 4.1 统一约定

- 所有写接口要求家属登录，且 `familyElderService.canWrite(userId, elderId) == true`。
- 写接口支持 `Idempotency-Key` 请求头；同一 key 在 24 小时内重复提交返回首次结果。
- 更新/状态变更必须携带 `version`；冲突返回 `40902`。
- 通知在事务提交后异步发送；通知失败不回滚主事务，但记录重试。
- 审计与主事务同库提交，保证可追溯。

### 4.2 接口清单

| 方法 | 路径 | 说明 | 主要参数 | 成功响应 |
| --- | --- | --- | --- | --- |
| POST | `/api/medication-plan` | 创建计划 | `elderId, medicineName, dosage, remindTime, stockQuantity, unitsPerDose, startDate, endDate, regimenId` | `{id, created, duplicate, version}` |
| PUT | `/api/medication-plan/{id}` | 编辑计划 | 可编辑字段 + `version` | `{id, version}` |
| PATCH | `/api/medication-plan/{id}/status` | 状态变更 | `action=enable|pause|complete, reason, version` | `{id, status, version, cancelledDoses}` |
| DELETE | `/api/medication-plan/{id}` | 逻辑删除 | `reason, version` | `{id, deleted, version, cancelledDoses}` |
| POST | `/api/medication-plan/{id}/restore` | 恢复删除 | `version` | `{id, status, version}` |
| GET | `/api/medication-plan/{id}` | 详情 | - | 计划 + 方案 + 最近变更 |
| GET | `/api/medication-plan/{id}/history` | 变更历史 | `limit` | `[{action, fromStatus, toStatus, reason, operator, createdAt}]` |
| GET | `/api/medication-plan/list` | 列表 | `elderId, status, page, size` | `{items, total}` |

### 4.3 创建接口

请求：

```json
{
  "elderId": 1,
  "medicineName": "二甲双胍",
  "dosage": "0.5g",
  "remindTime": "08:00:00",
  "stockQuantity": 60,
  "unitsPerDose": 1,
  "startDate": "2026-12-04",
  "endDate": null,
  "regimenId": null
}
```

响应：

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "id": 101,
    "created": true,
    "duplicate": false,
    "version": 0
  }
}
```

重复时：

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "id": 88,
    "created": false,
    "duplicate": true,
    "version": 3
  }
}
```

> 重复不返回错误码，而是返回已有计划 id，前端提示“该药品在该时间已有计划”，避免用户重复点击造成失败感。

### 4.4 状态变更接口

请求：

```json
{
  "action": "pause",
  "reason": "医生要求停药",
  "version": 3
}
```

响应：

```json
{
  "code": 0,
  "data": {
    "id": 101,
    "status": 0,
    "version": 4,
    "cancelledDoses": 6
  }
}
```

### 4.5 错误码

| 错误码 | HTTP | 场景 |
| --- | ---: | --- |
| 0 | 200 | 成功 |
| 40301 | 403 | 非绑定老人/只读成员 |
| 40401 | 404 | 计划不存在或已删除 |
| 40901 | 409 | 重复计划（仅严格模式使用） |
| 40902 | 409 | 版本冲突 |
| 42201 | 422 | 字段校验失败 |
| 42202 | 422 | 非法状态流转 |

---

## 五、边界与异常处理

### 5.1 删除/停用与台账

- 只取消 `due_date >= 今天` 且 `status = PENDING` 的剂次；当天已到点但未确认的剂次按业务规则处理：
  - 建议保留为 PENDING，让调度器按原规则判定漏服；
  - 若家属明确“从现在起停药”，可同时把当天未到点剂次取消。
- 已 `TAKEN/MISSED/SKIPPED` 的剂次不改写，保证历史依从率不变。
- `CANCELLED` 剂次不计入应服分母，与现有 `DoseTask.countsAsDue()` 保持一致。

### 5.2 并发

- 编辑/状态变更使用 `version` 乐观锁：`UPDATE ... WHERE id=? AND version=?`。
- 同一老人的创建使用分段锁或数据库唯一索引兜底，避免两个请求同时通过重复校验。
- 状态变更与剂次取消放在同一事务；通知在事务提交后发送。
- 若通知失败，使用 `notificationService` 的失败重试机制，不阻塞状态变更。

### 5.3 幂等

- 创建：`Idempotency-Key` + 唯一活跃槽位（`elder_id + normalized_name + remind_time`）。
- 状态变更：同一 `action + version` 重复提交返回首次结果。
- 删除：重复删除返回 `deleted=true`，不报错。

### 5.4 数据一致性

- 计划变更后失效相关缓存：Agent 工具结果缓存、风险评分缓存、首页概览缓存。
- 变更后按需重新物化未来 8 天剂次；物化本身已用唯一键幂等。
- 若状态更新成功但剂次取消失败，事务回滚；若事务提交后通知失败，进入通知重试队列。

### 5.5 权限与多角色

- 只读成员可以查看，不能编辑/停用/删除。
- 社区/管理员不能直接改家属计划；如需干预，走工单或建议，不越权写。
- 智能体/MCP 写操作必须二次确认；MCP 要求 `confirm=true`。

### 5.6 特殊场景

| 场景 | 处理 |
| --- | --- |
| 老人解绑 | 计划保留，家属失去访问；社区仍可按授权查看必要信息 |
| 计划关联语音记录 | 不删除记录，保留 `plan_id` 以便回溯 |
| 计划有库存 | 停用/删除不退库存；库存由 H5 扣减/回滚逻辑处理 |
| 跨天 00:00 | 物化与状态变更使用数据库时间；任务幂等，允许重复执行 |
| 疗程结束 | 调度器每日扫描 `end_date < today AND status=1`，自动置 COMPLETED |
| 计划改名 | 保留旧名快照到 `dose_task.medicine_name`，历史不跟着变 |
| 事务超时 | 返回 503/重试，不在客户端做“假成功” |

---

## 六、性能指标

| 指标 | 目标 | 说明 |
| --- | --- | --- |
| 创建/编辑 P95 | ≤ 300 ms | 不含异步通知 |
| 状态变更 P95 | ≤ 300 ms | 含取消未来 90 天剂次 |
| 详情/历史 P95 | ≤ 150 ms | 走主键/联合索引 |
| 列表 P95 | ≤ 300 ms | 单老人 ≤ 500 条计划 |
| 剂次取消吞吐 | ≥ 1000 条/秒 | 批量 `UPDATE`，避免逐条 |
| 重复校验 | ≤ 50 ms | 走 `(elder_id, normalized_name, remind_time)` 索引 |
| 写接口错误率 | < 0.1% | 不含用户输入错误 |

其他要求：

- 禁止在状态变更事务内做远程通知/大模型调用。
- 通知、审计、缓存失效与主事务解耦；审计可同事务，通知必须异步。
- 列表必须分页，默认 20 条，最大 100 条。
- 写接口按用户维度限流，建议 30 次/分钟。

---

## 七、审计、通知与可观测性

### 7.1 审计

每次写操作记录：

- `action`：`plan.create / plan.update / plan.pause / plan.resume / plan.complete / plan.delete / plan.restore`
- `targetType`：`medication_plan`
- `targetId`：计划 id
- `detail`：变更字段、原因、入口（page/voice/agent/mcp）、操作人
- `elderId`

### 7.2 通知

- 创建/编辑/暂停/恢复/完成/删除都通知同一老人的其他家属。
- 通知业务键：`plan:{action}:{planId}:{version}`，保证同一次变更不重复发。
- 通知内容包含药名、剂量、时间、变更原因、操作人。
- 紧急程度：普通变更 `warning`；删除/停药 `warning`；不升级为 `critical`。

### 7.3 指标

- `plan_create_total{duplicate}`
- `plan_status_change_total{from,to}`
- `plan_write_latency_seconds`
- `plan_dose_cancel_total`
- `plan_version_conflict_total`
- `plan_notify_fail_total`

告警建议：

- 版本冲突率 > 5% 持续 5 分钟。
- 状态变更失败率 > 1%。
- 剂次取消失败 > 0。

---

## 八、兼容性与灰度

1. **数据库增量**：只加字段和索引，旧代码可继续运行；`regimen_id` 允许为空。
2. **接口兼容**：保留 `POST /api/medication-plan` 的路径；响应从 `Long` 改为对象，前端同步升级；旧客户端可继续读取 `data.id` 的兼容字段（如需要）。
3. **功能开关**：`plan.lifecycle.v2`，默认关闭；打开后前端显示编辑/停用/删除入口。
4. **灰度**：先对内部账号/演示账号开放；观察审计、通知、剂次取消和错误率。
5. **回滚**：关闭开关即可恢复旧行为；新字段保留，不删除数据。

---

## 九、测试与验收

### 9.1 单元测试

- 状态机：所有合法/非法流转。
- 重复校验：同药同时间、不同时间、不同剂量、停用后重建。
- 权限：只读成员、非绑定老人、跨家庭。
- 并发：两个请求同时创建同一槽位，只成功一个。
- 幂等：同一 `Idempotency-Key` 重复提交返回同一 id。

### 9.2 集成测试

- 创建 → 暂停 → 恢复 → 完成 → 删除 → 恢复。
- 暂停后未来剂次为 CANCELLED，已服/漏服不变。
- 通知只发一次，审计每次都有。
- 版本冲突返回 40902。

### 9.3 E2E

- 家属在页面新增计划、编辑剂量、停药、恢复、删除。
- 老人端待确认列表随计划变化。
- 智能体/MCP 修改计划后，页面刷新可见且审计可查。

### 9.4 验收口径

- 所有状态流转在页面可操作，且与台账一致。
- 任一计划变更都能在审计中定位到操作人、时间、原因。
- 并发/重复提交不产生重复计划或重复通知。
- 全量后端测试、前端测试、构建通过。

---

## 十、实施顺序与依赖

1. 数据库增量字段与索引（本方案 + H2 迁移草案）。
2. 领域服务：状态机、重复校验、审计、通知。
3. REST 接口与前端操作入口。
4. 智能体/MCP 统一接入。
5. 调度器：疗程结束自动完成。
6. 灰度与回归。

依赖：

- H2 的 `regimen_id` 可为空，H1 可先独立上线。
- H4 的重复校验作为 H1 创建/编辑的前置守卫。
- H5 库存扣减在状态变更后按剂次结算处理，避免重复扣减。

---

## 十一、待确认问题

1. 医嘱停药是否算“主动跳过”并从依从率分母剔除？需要产品确认。
2. 删除保留期是否 30 天？是否需要管理员恢复入口？
3. 计划编辑是否允许修改 `remindTime` 后重算当天未到点剂次？
4. 多家属同时编辑时，是否需要在页面上提示“他人正在编辑”？
5. 社区医生是否应拥有“建议停药”的只读建议权，而不是直接改计划？