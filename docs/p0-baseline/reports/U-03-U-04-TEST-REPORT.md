# U-03 / U-04 授权逻辑 测试报告

- 执行日期：2026-12-06
- 范围：家属端（U-03）与社区端（U-04）的数据域授权、接口接入、访问审计
- 结论：**通过（代码与自动化测试层面）**，生产数据库迁移尚未执行

## 1. 实现摘要

| 能力 | 实现 |
|---|---|
| 授权模型 | Flyway `V35__caregiver_authorization.sql`：被授权人 + 老人 + 数据域 + 操作 + 有效期 |
| 数据域 | `MEDICATION / RECORD / LOCATION / PHOTO / HEALTH / RISK` |
| 操作 | `READ / WRITE` |
| 审计 | `data_access_log` 记录 `ALLOW/DENY`、资源类型与资源ID，不记录具体病历内容 |
| 授权服务 | `AuthorizationService`：显式授权优先，无显式授权时回退角色默认能力 |
| 家属默认能力 | 绑定生效可读；只读成员不可写；普通成员/主联系人可写用药与记录 |
| 社区默认能力 | 仅同社区可见；风险看板默认可读；医疗数据仅医生角色可读；照片、位置必须显式授权 |
| 接口接入 | 用药事件时间线/剂次回放/确认状态、应服台账读写、记录列表与照片、社区工单存证与位置 |

## 2. 授权规则明细

1. 管理员放行。
2. 老人只能访问 `elderId == 本人ID` 的数据。
3. 家属：
   - 绑定必须为 `ACTIVE`；
   - 存在显式授权时，按授权动作与有效期判定；
   - 无显式授权时，`viewer` 只读，其他角色可写 `MEDICATION/RECORD`。
4. 社区：
   - 社区必须与老人所属社区一致；
   - 显式授权优先；
   - 无显式授权时，`RISK` 可读；`PHOTO/LOCATION` 拒绝；`MEDICATION/HEALTH/RECORD` 仅医生可读。
5. 所有敏感读取（用药事件、照片、社区存证）写入访问审计。

## 3. 自动化测试结果

命令：`mvn -B "-Dtest=AuthorizationServiceTest,MedicationEventControllerTest,DoseTaskControllerPermissionTest,CommunityControllerTest,RecordControllerTest" test`

| 测试类 | 结果 | 覆盖点 |
|---|---|---|
| `AuthorizationServiceTest` | 9/9 通过 | 家属默认可读、只读成员禁写、授权过期、有效期授权、社区医生/网格员、跨社区拒绝、照片显式授权、老人本人、审计落库 |
| `MedicationEventControllerTest` | 通过 | 绑定家属可读、未绑定拒绝、管理员可读 |
| `DoseTaskControllerPermissionTest` | 通过 | 越权修改、只读成员修改、正常修改 |
| `CommunityControllerTest` | 通过 | 社区访问范围过滤后仍保持既有业务 |
| `RecordControllerTest` | 通过 | 记录列表与照片权限接入后行为不变 |

全量回归：`mvn -B test` → **944 个用例，0 失败 / 0 错误，2 跳过**。

## 4. 验证结果

- 编译与全量后端测试通过。
- 授权判断在无显式授权时保留角色默认能力，避免授权表为空导致现网业务中断。
- 未执行：MySQL/生产 Flyway V35 迁移、真实家属/社区账号联调、授权管理页 UI（本次仅落地服务端与接口接入）。

## 5. 边界与已知限制

1. 社区照片、位置默认拒绝，必须由授权管理流程写入 `caregiver_authorization` 后才能访问。
2. 当前未提供授权管理前端页面；授权写入通过服务层 `grant/revoke` 能力完成，后续需补管理入口。
3. 社区端“位置”按老人逐个过滤，老人数量较大时需要关注查询性能，可后续增加批量授权查询。
4. 审计表随访问量增长，需配置归档或分区策略。