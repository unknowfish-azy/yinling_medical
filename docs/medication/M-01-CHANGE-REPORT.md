# M-01 用药事实事件模型改造报告

- 任务：M-01（V33）
- 日期：2026-12-06
- 状态：代码、单元/服务集成测试完成；数据库迁移未在生产执行
- 影响范围：用药结算旁路事件记录、只读时间线接口
- 生产变更：**未执行**

## 一、改造范围

| 类型 | 文件 | 说明 |
| --- | --- | --- |
| 迁移 | `src/main/resources/db/migration/V33__medication_event.sql` | 新建 `medication_event`，只追加 |
| 回滚 | `docs/db/rollback/U33__medication_event_rollback.sql` | 删除事件表 |
| 实体 | `entity/MedicationEvent.java` | 事件模型与枚举常量 |
| Mapper | `mapper/MedicationEventMapper.java` | MyBatis-Plus |
| 服务 | `service/MedicationEventService.java` | 追加、查询、核验判断、纠正 |
| 控制器 | `controller/MedicationEventController.java` | 时间线、剂次回放、核验状态 |
| 改造 | `service/DoseTaskService.java` | 在结算/补记/取消/提醒节点写事件 |
| 测试 | `MedicationEventServiceTest` | 7 条 |
| 测试 | `MedicationEventStateMachineTest` | 5 条（只追加/纠正/回放） |
| 测试 | `MedicationEventSourceTest` | 5 条（五类来源/核验边界） |
| 测试 | `DoseTaskServiceMedicationEventTest` | 8 条 |
| 测试 | `MedicationEventControllerTest` | 7 条 |
| 文档 | `docs/medication/MEDICATION_EVENT_SPEC.md` | 模型与接口规范 |

### 1.1 任务清单核对

| 清单要求 | 实现与证据 | 状态 |
| --- | --- | --- |
| 新增实体/Mapper/服务/控制器/V33 | 对应文件均已落地，见上表 | 完成 |
| 新增 `MedicationEventStateMachineTest`、`MedicationEventSourceTest` | 两个测试类已补齐 | 完成 |
| `eventType` 九类 | `MedicationEvent` 常量 + 服务端白名单校验 | 完成 |
| `sourceType` 六类 | 常量 + 校验 + `MedicationEventSourceTest` | 完成 |
| `verificationStatus` 三类 | 常量 + 校验 + 默认 `UNVERIFIED` | 完成 |
| 保留 `sourceId/operatorId/confidence/createdAt` | 实体字段、表字段、测试断言 | 完成 |
| 只追加，纠正用 `supersedesEventId` | `correct()` 仅追加；状态机测试验证无 update/delete | 完成 |
| 五类来源分别可查 | 来源测试逐类写入并校验 `sourceType`；时间线接口返回 | 完成 |
| 同一剂次可回放 | `timelineOfDose()` + `/dose/{doseTaskId}` | 完成 |
| 自述未核验不得显示为“已服药” | `confirmedTaken()` 只认 VERIFIED 自述/家属确认 | 完成 |
| 设备开盒不得等同于吞服 | `DEVICE_OPENED` 即使 VERIFIED 仍返回 false | 完成 |
| V33 仅在 V32 生产验证后执行 | 写入上线注意事项与 P0 基线文档；生产未执行 | 受控 |
| 迁移必须有回滚脚本 | `docs/db/rollback/U33__medication_event_rollback.sql` | 完成 |

## 二、核心设计决策

### 决策 1：事件层是旁路，不替代 `dose_task`

`dose_task` 仍回答“这一顿现在算什么”，事件层回答“为什么这么算、谁基于什么证据认定”。

- 不改 `dose_task` 状态机；
- 不改依从率口径；
- 不追溯改写历史；
- 事件写入失败只 WARN，不阻断结算。

原因：直接改台账状态语义会影响现有报表、智能体和前端，风险大于收益。

### 决策 2：自述与确认分离

- 老人语音/照片确认 → `PATIENT_REPORTED_TAKEN/UNVERIFIED`；
- 家属人工补记 → `FAMILY_CONFIRMED/VERIFIED`；
- 设备开盒 → `DEVICE_OPENED/UNVERIFIED`，即使 `VERIFIED` 也不算吞服；
- `confirmedTaken()` 只认最新一条 `VERIFIED` 的自述确认/家属确认。

这样既保留现有“老人确认即记已服”的台账行为，又能在事件层明确标注“未核验”。

### 决策 3：只读接口，不开放 POST

事实由服务端在业务节点写入；开放 POST 会让客户端可以伪造“已服药”。控制器只提供查询。

### 决策 4：不做历史回填

V33 上线后开始记录；历史 `dose_task` 没有事件时间线是预期行为。回填需要历史语音/照片/设备证据，当前不具备可靠性。

## 三、接入点

| 节点 | 方法 | 事件 |
| --- | --- | --- |
| 提醒触发并关联记录 | `DoseTaskService.linkRecord` | `REMINDER_SENT` |
| 老人确认/照片确认 | `DoseTaskService.settle` | `PATIENT_REPORTED_TAKEN` |
| 超时漏服 | `DoseTaskService.settle` | `MISSED_DOSE_CONFIRMED` |
| 主动跳过 | `DoseTaskService.settle` | `DOSE_SKIPPED` |
| 家属补记已服/跳过 | `DoseTaskService.markManual` | `FAMILY_CONFIRMED` / `DOSE_SKIPPED` |
| 计划停用取消未来剂次 | `cancelDisabled` / `cancelFuture` | `DOSE_CANCELLED` |

## 四、接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/medication-events/timeline?elderId=` | 老人事件时间线，默认 30 天 |
| GET | `/api/medication-events/dose/{doseTaskId}` | 单剂次回放 |
| GET | `/api/medication-events/dose/{doseTaskId}/confirmation` | 是否已核验服药 |

权限：已绑定家属或管理员；未绑定返回失败。

## 五、测试结果

### 5.1 定向测试

```text
MedicationEventControllerTest          7/7
MedicationEventSourceTest              5/5
MedicationEventStateMachineTest        5/5
DoseTaskServiceMedicationEventTest     8/8
MedicationEventServiceTest             7/7
合计                                  32/32
```

覆盖：

- 默认事件号/时间/核验状态；
- 非法老人、事件类型、来源、核验状态、置信度；
- 纠正事件 `supersedesEventId` 且不更新旧事件；
- 自述未核验 false、家属确认 true、设备开盒 false；
- 老人确认、照片确认、漏服、跳过、家属补记、取消未来剂次；
- 事件写入异常不阻断结算；
- 绑定/未绑定/管理员权限；
- 剂次不存在与未绑定。

### 5.2 全量回归

```text
Tests run: 894, Failures: 0, Errors: 0, Skipped: 2
BUILD SUCCESS
```

### 5.3 未执行的验证

- 未在 MySQL 8 上执行 V33（本地无可用数据库/容器）；
- 未做生产 Flyway `migrate/validate`；
- 未做真实语音/照片设备联调。

因此当前只能表述为“代码与单元/服务集成测试完成”，不能表述为“V33 已上线”。

## 六、问题与解决

| 问题 | 原因 | 解决 |
| --- | --- | --- |
| Mockito 编译歧义 | `BaseMapper.insert/updateById` 有集合重载 | 使用 `any(MedicationEvent.class)`、`any(DoseTask.class)` |
| 事件写入可能影响结算 | 事件是旁路 | `safeRecord` 捕获异常并 WARN |
| 现有台账把老人确认记为已服 | 旧语义 | 不改台账；事件层标 `UNVERIFIED`，新增确认接口 |
| 历史无事件 | 未回填 | 明确 V33 上线后开始记录 |
| 客户端伪造风险 | 开放写接口会被滥用 | 控制器只读 |

## 七、上线注意事项

1. **前置**：生产 V32 必须先完成验证；当前生产 schema=31，不能直接跳 V33。
2. **备份**：执行前全量备份 `ylysh_db`，校验备份非空。
3. **迁移**：由 Flyway 在应用启动时执行 V33；确认 `flyway_schema_history` 最大成功版本为 33。
4. **校验表**：

```sql
SHOW CREATE TABLE medication_event;
SELECT COUNT(*) FROM medication_event;
```

5. **无需回填**：历史时间线为空是预期，不要临时脚本伪造事件。
6. **监控**：关注 WARN `用药事实事件写入失败`；出现时先查表/权限，不影响结算但会丢轨迹。
7. **回滚**：
   - 只回退应用：保留 `medication_event` 表，不执行 U33；
   - 必须回退数据库：先备份事件表，再执行 `U33__medication_event_rollback.sql`。
8. **接口**：前端接入时间线前，先确认家属绑定与管理员权限；不要展示 `UNVERIFIED` 为“已服药”。

## 八、后续

- M-02：OCR 字段确认后，把确认结果写入 `medication_event` 或计划创建事件；
- 前端：用药时间线按来源分色，自述显示“待核验”；
- 评测：补真实 MySQL 集成测试与 V33 迁移测试；
- 生产：等 P0 关闭、V32 上线后再安排 V33 窗口。