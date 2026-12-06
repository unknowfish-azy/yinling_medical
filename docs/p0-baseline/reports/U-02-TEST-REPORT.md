# U-02 操作撤销与接口幂等 测试报告

- 执行日期：2026-12-06
- 范围：老人端确认 / 跳过 / 撤销；写操作幂等；剂次台账一致性
- 结论：**通过（代码与自动化测试层面）**，生产数据库迁移尚未执行

## 1. 实现摘要

| 改造点 | 实现 |
|---|---|
| 幂等表 | Flyway `V34__operation_idempotency.sql`，唯一键 `(scope, actor_id, operation, target_id, idempotency_key)` |
| 幂等服务 | `IdempotencyService`：先占位 `PROCESSING`，成功写结果快照 `SUCCESS`，失败释放占位 |
| 确认接口 | `/api/voice/confirm`、`/api/voice/confirm-text` 接受 `idempotencyKey`；重复确认返回成功并标记 `idempotent=true` |
| 跳过接口 | `/api/elder/nurse/skip` 接受 `idempotencyKey`；重复提交返回同一成功结果；同步结算剂次台账 |
| 撤销接口 | 新增 `POST /api/voice/undo`，仅老人本人、确认后 2 分钟内、未被家属核验时允许 |
| 撤销语义 | 语音记录回到待确认、剂次回到待服；追加 `DOSE_CONFIRMATION_REVOKED` 纠正事件，不物理删除原确认事实 |
| 重复撤销 | 返回相同的成功结果（`status=0, revoked=true, alreadyRevoked=true`），不重复写事件 |
| 前端 | 确认/跳过/离线补传共用幂等键；确认成功页提供 2 分钟倒计时撤销入口 |

## 2. 关键业务约束核对

- 不替患者做诊疗决策：本次仅处理“记录是否确认”的更正，不涉及开药、改剂量、停药、换药。
- 用药事实只追加、不覆盖：撤销通过 `supersedesEventId` 指向原确认事件，原事件保留。
- 不破坏依从率口径：仅对“2 分钟内、未核验、仍由该记录结算”的已服剂次执行条件回退；其他状态一律拒绝。
- 无副作用残留：撤销与纠正事件在同一事务内；重复撤销不重复写事件。

## 3. 自动化测试结果

命令：`mvn -B test`

| 指标 | 结果 |
|---|---|
| 后端测试总数 | 944 |
| 失败 | 0 |
| 错误 | 0 |
| 跳过 | 2（既有跳过项） |
| 构建 | BUILD SUCCESS |

新增定向测试：

| 测试类 | 用例数 | 覆盖点 |
|---|---|---|
| `IdempotencyServiceTest` | 6 | 首次占位、唯一键冲突、空键、完成、释放、查询 |
| `DoseUndoServiceTest` | 6 | 2 分钟内撤销、超时拒绝、家属核验拒绝、重复撤销、非本人拒绝、无剂次台账 |
| `VoiceRecordControllerIdempotencyTest` | 3 | 重复确认成功一致、家属不可撤销、老人撤销成功 |

前端：`npm test` → **29 个测试文件、214 个用例全部通过**。

## 4. 验证结果

- 编译：`mvn -DskipTests compile` 通过。
- 打包：`mvn -B test` 通过。
- 前端构建：`npm run build` 通过。
- 未执行：MySQL/生产环境 Flyway V34 迁移、真实语音识别联调、真实离线弱网补传。

## 5. 边界与已知限制

1. 撤销时间窗以服务端 `voice_report.updated_at` 为准，客户端倒计时仅用于展示，绕过前端无法突破 2 分钟限制。
2. 家属已核验（`VERIFICATION_VERIFIED`）后不允许老人自行撤销，需家属协助处理。
3. 幂等记录当前无自动清理任务，后续需按保留周期归档或清理 `operation_idempotency`。
4. 未携带幂等键的旧客户端仍可通过“重复确认返回成功”获得基本幂等，但不具备跨重试结果回放能力。