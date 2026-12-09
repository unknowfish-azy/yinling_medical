# 镜像同步模板整合规范与校验清单

> 规范版本：v1.0（2026-12-09）
> 适用范围：镜像仓库同步授权单与审计日志两类模板的统一约束。
> 包含文件：
> - [授权单模板](./templates/mirror-sync-authorization-form.md)
> - [审计日志模板](./templates/mirror-sync-audit-log.md)

---

## 一、统一约束

### 1.1 命名

| 对象 | 规则 | 示例 |
| --- | --- | --- |
| 授权单号 `auth_id` | `^AUTH-\d{8}-\d{3}$` | `AUTH-20261209-001` |
| 日志号 `log_id` | `^LOG-\d{8}-\d{5}$` | `LOG-20261209-00001` |
| 链路号 `trace_id` | 32–64 位十六进制或 UUID | `3f1c8a9e7b2d4f6091a2c3d4e5f60718` |
| 字段名 | 一律 `snake_case` | `operation_type` |
| 仓库地址 | SSH 形式（`git@host:group/repo.git`） | `git@atomgit.com:...` |

### 1.2 时间格式

| 场景 | 格式 | 时区 |
| --- | --- | --- |
| 授权单字段（`apply_time` 等） | `YYYY-MM-DD HH:mm:ss` | Asia/Shanghai |
| 审计日志 `event_time` | ISO 8601：`YYYY-MM-DDTHH:mm:ss.sss+08:00` | Asia/Shanghai |
| 系统内部 | UTC 存储、展示层转 UTC+8 | — |

> 两类模板时间**语义一致**（同一时区），仅字符串格式不同；不得混用。

### 1.3 状态与枚举对齐

授权单 `status` ↔ 日志 `operation_type` / `operate_node`：

| 授权单 `status` | 日志 `operation_type` | 日志 `operate_node` |
| --- | --- | --- |
| `draft` | `apply` | `N1` |
| `tech_reviewing` | `validate` | `N2` |
| `pending_approval` | `approve` | `N5` |
| `active` | `activate` / `sync` | `N6` / `N7` |
| `rejected` | `validate` 或 `approve` | `N2` / `N5` |
| `timed_out` | `timeout_close` | `N9` |
| `frozen` | `freeze` | `N9` |
| `expired` / `revoked` | `revoke` | `N9` |

补充枚举对齐：

| 语义 | 授权单字段 | 日志字段 | 取值 |
| --- | --- | --- | --- |
| 同步方向 | `sync_direction` | `scope`（隐含） | 仅 `origin_to_github` |
| 分支范围 | `branch_scope` | `scope.branches` | 仅 `main` |
| 标签范围 | `tag_scope` | `scope.tags` | 仅 `release-*` |
| 排除项 | `exclude_paths` | `scope.exclude_paths` | 必含 `.env*`、`scripts/env*`、`target/` |
| 权限级别 | `permission_level` | — | 仅 `push_scoped` |
| 凭据形态 | `credential_type` | `credential_fingerprint` | `deploy_key` / `fine_grained_token`；仅指纹 |

---

## 二、字段冲突检查

| 易混字段 | 所属模板 | 差异说明 | 结论 |
| --- | --- | --- | --- |
| `approver` vs `operator`/`reviewer` | 授权单 / 日志 | 授权单记录审批责任主体；日志记录实际执行人与复核人 | 不冲突：审批动作日志中 `operator=approver`，`reviewer` 为 N2/N9 复核人 |
| `applicant_account` vs `operator` | 授权单 / 日志 | 前者为申请账号；后者为事件执行账号（可能是 `sync-bot`） | 不冲突：`operator` 可取值 `system` |
| `branch_scope`/`tag_scope` vs `scope` | 授权单 / 日志 | 授权单为声明范围；日志为实际执行范围 | 不冲突：日志 `scope` 不得超出授权单声明，否则命中 `out_of_scope` |
| `expire_time` vs `event_time` | 授权单 / 日志 | 前者为计划到期时间；后者为事件时间 | 不冲突：语义不同 |
| `tech_review_time`/`approve_time` vs `event_time` | 授权单 / 日志 | 授权单记录节点完成时间；日志记录事件发生时间 | 不冲突：同一动作以日志 `event_time` 为准 |
| `credential_type` vs `credential_fingerprint` | 授权单 / 日志 | 前者为形态；后者为具体凭据指纹 | 不冲突：同一凭据两者成对出现 |

**统一原则**：授权单字段描述"声明/责任"，日志字段描述"事实/执行"；同名语义必须一致，不同名语义不得互相覆盖。

---

## 三、校验清单

### 3.1 模板级校验（每次使用/变更时执行）

| 编号 | 校验项 | 规则 |
| --- | --- | --- |
| C-01 | 编号规则 | `auth_id`/`log_id` 正则匹配且唯一 |
| C-02 | 时间格式 | 授权单 `YYYY-MM-DD HH:mm:ss`；日志 ISO 8601；同一时区 |
| C-03 | 枚举一致 | 状态映射表一致，无未定义枚举值 |
| C-04 | 范围一致 | 日志 `scope` ⊆ 授权单 `branch_scope`/`tag_scope`/`exclude_paths` |
| C-05 | 凭据安全 | 无明文；`credential_fingerprint` 为 SHA256 前 16 位 |
| C-06 | 关联完整 | 每条日志 `auth_id` 可查；每个 `active` 授权单至少有 N1~N6、N7 日志 |

### 3.2 授权单校验（A 系列，详见授权单模板）

`A-01` 必填完整 → `A-02` 唯一性 → `A-03` 方向与范围 → `A-04` 排除项 → `A-05` 期限 → `A-06` 职责分离 → `A-07` 凭据 → `A-08` 合规。

### 3.3 审计日志校验（B 系列，详见审计日志模板）

`B-01` 必填完整 → `B-02` 关联存在 → `B-03` 格式 → `B-04` 结果一致 → `B-05` 安全 → `B-06` 不可篡改。

---

## 四、文件调用关系

```
docs/release/
├── mirror-sync-templates-spec.md            # 本规范（总纲）
└── templates/
    ├── mirror-sync-authorization-form.md    # 授权单模板（声明/责任）
    └── mirror-sync-audit-log.md             # 审计日志模板（事实/执行）
```

- 授权单模板：由申请人填写，进入 N1→N5 审批流；
- 审计日志模板：由系统在 N1~N9 自动生成，用于追溯与对账；
- 规范文件：约束两类模板的命名、时间、枚举与校验，任何模板变更须先更新本文件。

---

## 五、版本维护

1. 模板内容变更须递增模板版本（当前 v1.0），并在文件头更新版本与日期；
2. 变更须同步更新本规范的对齐表与校验清单，保持三文件一致；
3. 涉及枚举增减时，须同时评估历史日志/授权单的兼容性；
4. 本规范与两类模板同目录版本化，随发布产物归档。

---

## 六、模板协同填写示例

> 目标：用同一份授权数据，展示授权单与日志的字段如何对应，确保"声明"与"执行"一致。

### 6.1 授权单（节选，`auth_id=AUTH-20261209-001`）

```yaml
auth_id: AUTH-20261209-001
source_repo: "git@atomgit.com:kAsi1111111/yinling-medguard.git"
target_repo: "git@github.com:unknowfish-azy/yinling_medical.git"
branch_scope: [main]
tag_scope: ["release-*"]
exclude_paths: [".env*", "scripts/env*", "target/"]
credential_type: deploy_key
credential_fingerprint: "a1b2c3d4e5f60718"
sync_host: "release-bot-01"
network_allowlist: ["10.20.30.40/32"]
status: active
```

### 6.2 对应审计日志（同 `auth_id`，节选 2 条）

```json
{"log_id":"LOG-20261209-00001","auth_id":"AUTH-20261209-001","trace_id":"3f1c8a9e7b2d4f6091a2c3d4e5f60718","parent_log_id":null,"event_time":"2026-12-09T10:00:00.123+08:00","operate_node":"N1","operator":"zhangsan","operator_role":"applicant","reviewer":null,"operation_type":"apply","operation_content":{"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git"},"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git","target_repo":"git@github.com:unknowfish-azy/yinling_medical.git","scope":{"branches":["main"],"tags":["release-*"],"exclude_paths":[".env*","scripts/env*","target/"]},"commit_sha":null,"tag":null,"attempt_no":1,"result":"success","error_code":null,"error_message":null,"client_ip":"10.20.30.40","credential_fingerprint":"a1b2c3d4e5f60718","source_host":"release-bot-01","risk_flags":[]}
{"log_id":"LOG-20261209-00007","auth_id":"AUTH-20261209-001","trace_id":"3f1c8a9e7b2d4f6091a2c3d4e5f60718","parent_log_id":null,"event_time":"2026-12-09T12:05:11.450+08:00","operate_node":"N7","operator":"sync-bot","operator_role":"system","reviewer":null,"operation_type":"sync","operation_content":{"batch":"B20261209-01","total":1},"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git","target_repo":"git@github.com:unknowfish-azy/yinling_medical.git","scope":{"branches":["main"],"tags":["release-*"],"exclude_paths":[".env*","scripts/env*","target/"]},"commit_sha":null,"tag":null,"attempt_no":1,"result":"success","error_code":null,"error_message":null,"client_ip":"10.20.30.40","credential_fingerprint":"a1b2c3d4e5f60718","source_host":"release-bot-01","risk_flags":[]}
```

### 6.3 一致性核对要点

| 核对项 | 授权单 | 日志 | 判定 |
| --- | --- | --- | --- |
| 仓库 | `source_repo`/`target_repo` | 同字段 | 必须逐字符一致 |
| 范围 | `branch_scope`/`tag_scope`/`exclude_paths` | `scope.branches`/`tags`/`exclude_paths` | 日志 ⊆ 授权单 |
| 凭据 | `credential_fingerprint` | `credential_fingerprint` | 必须一致 |
| 主机 | `sync_host` | `source_host` | 必须一致 |
| 网络 | `network_allowlist` | `client_ip` | `client_ip` 必须落在白名单 |
| 状态 | `status=active` | 存在 N6 生效日志 | 无生效日志不得为 `active` |

---

## 七、逐项校验规则说明

### 7.1 命名与格式（C-01/C-02/C-05）

| 校验项 | 规则 | 非法值判定标准 | 处理 |
| --- | --- | --- | --- |
| 编号唯一 | `auth_id`/`log_id` 全局唯一且正则匹配 | 重复、位数/字符不符 | 拒绝入库/提交 |
| 时间格式 | 授权单 `YYYY-MM-DD HH:mm:ss`；日志 ISO 8601 `+08:00` | 混用格式、缺时区、非法日期 | 拒绝 |
| 凭据指纹 | SHA256 前 16 位十六进制 | 明文、长度/字符不符 | 拒绝并告警 |
| 字段命名 | 全部 `snake_case` | 出现 camelCase 或连字符 | 格式校验失败 |

### 7.2 枚举与映射（C-03/C-04/C-06）

| 校验项 | 规则 | 非法值判定标准 | 处理 |
| --- | --- | --- | --- |
| 状态映射 | 授权单 `status` 必须有对应 `operation_type`/`operate_node` | 无日志支撑的状态、越级跳转 | 告警并阻断 |
| 范围包含 | 日志 `scope` ⊆ 授权单声明 | 出现授权单未声明的分支/标签 | 标记 `out_of_scope` |
| 关联完整 | 每条日志 `auth_id` 可查；`active` 授权单含 N1~N6、N7 | 孤儿日志、缺节点日志 | 告警并补齐/核查 |
| 结果一致 | 批次 `result` 与明细汇总一致 | 明细有失败但批次 `success` | 改判 `partial` |

### 7.3 校验执行顺序

```
C-01 编号 → C-02 时间 → C-03 枚举映射 → C-04 范围一致 → C-05 凭据安全 → C-06 关联完整
```
任一项失败即停止后续校验并输出失败编号；全部通过方可入库/提交。

---

## 八、常见错误与处理指引

| 常见错误 | 影响 | 规避/处理 |
| --- | --- | --- |
| 两模板时间格式混用 | 对齐失败、检索错位 | 授权单用空格格式，日志用 ISO 8601 |
| 同名枚举取值不一致 | 状态映射断裂 | 以本规范对齐表为准，枚举只增不改 |
| 日志 `scope` 与授权单不符 | 越权风险 | 标记 `out_of_scope`，阻断并复核 |
| 授权单变更未同步日志 | 追溯断链 | 变更走 `change` 日志，保留 `before`/`after` |
| 字段语义混用（如 `approver` 与 `operator`） | 责任不清 | 遵循"声明/责任 vs 事实/执行"原则 |
| 校验只查单文件 | 跨文件不一致漏检 | 每次校验执行 6.3 一致性核对表 |
| 修改历史日志 | 审计失效 | append-only，更正用追加 |

| 校验编号 | 不通过处理 |
| --- | --- |
| C-01 | 拒绝入库/提交，重新生成编号 |
| C-02 | 拒绝，按对应模板格式修正 |
| C-03 | 阻断状态流转，补齐对应日志 |
| C-04 | 阻断同步，标记 `out_of_scope` 并复核 |
| C-05 | 拒绝入库并告警，核查凭据来源 |
| C-06 | 告警并补齐关联，必要时置 `frozen` |
