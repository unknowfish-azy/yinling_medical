# 用药事实事件模型规范（V33）

- 版本：1.0
- 日期：2026-12-06
- 迁移：`V33__medication_event.sql`
- 代码：`entity/MedicationEvent`、`service/MedicationEventService`、`controller/MedicationEventController`
- 回滚：`docs/db/rollback/U33__medication_event_rollback.sql`

## 一、定位

`medication_event` 不是 `dose_task` 的替代，而是它的**事实来源与核验轨迹**：

| 模型 | 回答的问题 | 是否可覆盖 |
| --- | --- | --- |
| `dose_task` | 这一顿现在算已服/漏服/跳过/取消？ | 可状态流转 |
| `medication_event` | 谁、何时、基于什么来源、把这一顿认定为什么？ | **只追加，不覆盖** |

同一剂次可以有多条事件，例如：

```text
REMINDER_SENT（系统）
→ PATIENT_REPORTED_TAKEN（老人自述，UNVERIFIED）
→ FAMILY_CONFIRMED（家属确认，VERIFIED）
```

## 二、事件类型

| 常量 | 含义 | 默认核验 |
| --- | --- | --- |
| `ORDER_CREATED` | 医嘱创建 | VERIFIED |
| `PLAN_CREATED` | 计划创建 | VERIFIED |
| `REMINDER_SENT` | 提醒已发送 | VERIFIED |
| `PATIENT_REPORTED_TAKEN` | 患者自述已服药 | **UNVERIFIED** |
| `FAMILY_CONFIRMED` | 家属/照护者确认已服药 | VERIFIED |
| `DEVICE_OPENED` | 设备开盒/取药 | **UNVERIFIED（不等于吞服）** |
| `MISSED_DOSE_CONFIRMED` | 漏服确认 | VERIFIED |
| `DOSE_SKIPPED` | 主动跳过 | 自述 UNVERIFIED / 家属 VERIFIED |
| `DOSE_CANCELLED` | 剂次取消 | VERIFIED |

## 三、来源类型

| 常量 | 含义 | 示例 `sourceId` |
| --- | --- | --- |
| `DOCTOR_ORDER` | 医生医嘱 | 医嘱 ID |
| `SYSTEM_PLAN` | 系统计划/提醒 | 计划 ID 或剂次 ID |
| `PATIENT_SELF_REPORT` | 患者自述 | 语音记录 ID |
| `FAMILY_CONFIRM` | 家属确认 | 家属用户 ID 或操作 ID |
| `DEVICE_EVENT` | 设备事件 | IoT 事件 ID |
| `CARE_WORKER` | 社区/照护人员 | 工单 ID |

## 四、核验规则

1. **自述不是已服**：`PATIENT_REPORTED_TAKEN` 默认 `UNVERIFIED`，`confirmedTaken()` 返回 false。
2. **家属确认才算已服**：`FAMILY_CONFIRMED` + `VERIFIED` 才返回 true。
3. **设备开盒不是吞服**：`DEVICE_OPENED` 即使 `VERIFIED` 也不返回 true。
4. **照片不是吞服**：照片确认仍记 `PATIENT_SELF_REPORT/UNVERIFIED`，置信度 0.80。
5. **系统漏服**：超时判定 `MISSED_DOSE_CONFIRMED/SYSTEM_PLAN/VERIFIED`。
6. **纠正不覆盖**：用 `supersedesEventId` 追加纠正事件，旧事件保留。
7. **事件写入失败不阻断结算**：`DoseTaskService` 捕获异常并打 WARN，台账主流程继续。

## 五、状态判断

```java
// 只有最新一条事件是 VERIFIED 且类型为自述确认/家属确认，才算已服
boolean confirmed = eventService.confirmedTaken(doseTaskId);

// 最新核验状态：UNVERIFIED / VERIFIED / REJECTED
String status = eventService.latestVerificationStatus(doseTaskId);
```

注意：`confirmedTaken` 取**最新一条事件**。如果最新事件是 `DOSE_SKIPPED` 或 `DOSE_CANCELLED`，返回 false。

## 六、接口

### 6.1 老人时间线

```http
GET /api/medication-events/timeline?elderId=1&from=2026-12-01T00:00:00&to=2026-12-07T00:00:00
```

- `from`/`to` 可省略，默认最近 30 天；
- 仅已绑定家属或管理员可读；
- 按 `eventTime`、`id` 升序。

### 6.2 单剂次回放

```http
GET /api/medication-events/dose/{doseTaskId}
```

返回该剂次完整事件序列，用于解释“为什么现在是已服/漏服”。

### 6.3 核验状态

```http
GET /api/medication-events/dose/{doseTaskId}/confirmation
```

```json
{
  "code": 0,
  "data": {
    "doseTaskId": 10,
    "confirmed": false,
    "verificationStatus": "UNVERIFIED"
  }
}
```

不提供 `POST`：事实由服务端在确认/漏服/取消节点写入，避免客户端伪造“已服药”。

## 七、数据表

关键字段：

| 字段 | 说明 |
| --- | --- |
| `event_id` | 业务事件号，唯一，`ME-yyyyMMdd-xxxxxxxx` |
| `elder_id` | 老人 ID，必填 |
| `plan_id` / `dose_task_id` | 来源计划/剂次，可空 |
| `event_type` / `source_type` | 事件与来源枚举 |
| `source_id` | 语音/照片/设备/工单 ID |
| `operator_id` / `operator_role` | 操作人 |
| `event_time` | 事实发生时间 |
| `confidence` | 0.000–1.000 |
| `verification_status` | UNVERIFIED/VERIFIED/REJECTED |
| `verified_by` / `verified_at` | 核验人与时间 |
| `supersedes_event_id` | 被纠正事件 |
| `detail` | 补充说明，禁止放密钥/完整病历 |

索引：老人+时间、剂次+时间、计划+时间、来源、被纠正事件。

## 八、接入点

| 业务节点 | 写入事件 | 核验状态 |
| --- | --- | --- |
| 提醒触发并关联记录 | `REMINDER_SENT` | VERIFIED |
| 老人语音/照片确认 | `PATIENT_REPORTED_TAKEN` | UNVERIFIED |
| 超时判定漏服 | `MISSED_DOSE_CONFIRMED` | VERIFIED |
| 老人主动跳过 | `DOSE_SKIPPED` | UNVERIFIED |
| 家属人工补记已服 | `FAMILY_CONFIRMED` | VERIFIED |
| 家属标记跳过 | `DOSE_SKIPPED` | VERIFIED |
| 计划停用/删除取消未来剂次 | `DOSE_CANCELLED` | VERIFIED |

## 九、非目标

- 不替代医嘱、处方或药师审核；
- 不根据事件自动改剂量、停药、换药；
- 不把设备开盒、照片、提醒发送当作已服药；
- 不对历史 `dose_task` 做事件回填：V33 上线后开始记录，历史时间线为空是预期行为。

## 十、验收

- 五类来源可分别查询；
- 同一剂次可回放完整事件序列；
- 自述未核验不显示为已服；
- 家属确认后 `confirmedTaken=true`；
- 设备开盒 `confirmedTaken=false`；
- 事件写入异常不影响 `dose_task` 结算；
- V33 在 V32 生产验证后执行。