# 镜像仓库同步审计日志（标准化模板）

> 模板版本：v1.0（2026-12-09）
> 适用范围：`origin`（atomgit 主仓库）→ 镜像仓库（github 异地镜像）单向同步的全链路操作留痕。
> 配套文件：[镜像同步授权单模板](./mirror-sync-authorization-form.md)、[整合规范与校验清单](../mirror-sync-templates-spec.md)
> 使用说明：日志由同步系统/发布机自动产生，**禁止人工编辑**；字段约束以"三、字段定义与约束"为准，格式以"四、存储格式"为准。

---

## 一、记录总原则

1. **全程留痕**：N1~N9 每个节点至少产生一条日志，节点内部失败/重试同样记录。
2. **不可篡改**：日志 append-only，只增不改不删；如需更正，追加一条 `operation_type=change` 的更正记录。
3. **三 ID 串联**：`auth_id`（授权单）+ `log_id`（本条日志）+ `trace_id`（一次完整操作链路），任一 ID 可回溯到全链路。
4. **最小记录**：只记录与同步授权相关的操作，不记录无关系统事件；敏感信息只存指纹/脱敏值。
5. **关联可查**：可用 `commit_sha` / `tag` 反查对应授权单与同步批次。
6. **本地留存**：日志保留 ≥180 天，与授权单有效期上限一致；超期归档而非删除。

---

## 二、记录粒度

| 粒度 | 触发时机 | 说明 |
| --- | --- | --- |
| 节点事件 | 进入/完成 N1~N9 任一节点 | 每节点一条，状态变化即记录 |
| 同步批次 | 一次同步任务开始/结束 | 每批次一条主日志（`result` 为批次结论） |
| 差异明细 | 批次内每个 `commit_sha` / `tag` 推送 | 每条明细一行子日志，`parent_log_id` 指向批次日志 |
| 重试 | 同步失败后的每次重试 | 逐次记录，含 `attempt_no` 与失败原因 |
| 异常分支 | 驳回、超时、冻结、回收 | 旁路事件单独记录，`result=terminated` 或 `failed` |
| 权限变更 | 范围调整、延期、复核 | 记录变更前后值（`before` / `after`） |

---

## 三、字段定义与约束

### 3.1 标识与时间

| 字段 | 类型 | 必填 | 约束规则 | 说明 |
| --- | --- | --- | --- | --- |
| `log_id` | string | 是 | `^LOG-\d{8}-\d{5}$`；全局唯一 | 日志唯一标识，系统生成 |
| `auth_id` | string | 是 | `^AUTH-\d{8}-\d{3}$`；须存在于授权单 | 关联业务 ID（授权单号） |
| `trace_id` | string | 是 | 32–64 位十六进制或 UUID | 一次操作链路标识，同一链路相同 |
| `parent_log_id` | string | 否 | 须为本批次已存在的 `log_id` | 子日志（差异明细）指向批次主日志 |
| `event_time` | datetime | 是 | ISO 8601，`YYYY-MM-DDTHH:mm:ss.sss+08:00` | 事件发生时间（Asia/Shanghai） |
| `operate_node` | enum | 是 | `N1`~`N9` | 操作所属节点 |

### 3.2 操作主体

| 字段 | 类型 | 必填 | 约束规则 | 说明 |
| --- | --- | --- | --- | --- |
| `operator` | string | 是 | 账号或系统标识（`sync-bot`） | 实际执行人/系统 |
| `operator_role` | enum | 是 | `applicant` / `tech_reviewer` / `approver` / `sysadmin` / `mirror_ops` / `auditor` / `system` | 执行时角色 |
| `reviewer` | string | 否 | 双人复核场景必填，且 ≠ `operator` | 复核人账号 |

### 3.3 操作与对象

| 字段 | 类型 | 必填 | 约束规则 | 说明 |
| --- | --- | --- | --- | --- |
| `operation_type` | enum | 是 | 见下方枚举 | 操作类型 |
| `operation_content` | object | 是 | JSON 对象；含 `before`/`after`（变更场景） | 操作明细，结构不限但须可解析 |
| `source_repo` | string | 是 | 与授权单一致 | 源仓库地址 |
| `target_repo` | string | 是 | 与授权单一致 | 目标仓库地址 |
| `scope` | object | 是 | 含 `branches`、`tags`、`exclude_paths` 三个数组 | 本次操作实际范围 |
| `commit_sha` | string | 否 | 40 位十六进制 | 同步明细的提交号 |
| `tag` | string | 否 | 匹配授权单 `tag_scope` | 同步明细的标签 |
| `attempt_no` | int | 否 | ≥1 | 重试序号，首次为 1 |

### 3.4 操作结果

| 字段 | 类型 | 必填 | 约束规则 | 说明 |
| --- | --- | --- | --- | --- |
| `result` | enum | 是 | `success` / `failed` / `partial` / `terminated` | 操作结论 |
| `error_code` | string | 条件必填 | `result` 为 `failed`/`partial` 时必填 | 机器可读错误码，如 `AUTH_EXPIRED` |
| `error_message` | string | 条件必填 | `result` 为 `failed`/`partial` 时必填 | 人类可读描述，禁止含敏感信息 |

### 3.5 追溯与安全

| 字段 | 类型 | 必填 | 约束规则 | 说明 |
| --- | --- | --- | --- | --- |
| `client_ip` | string | 是 | IPv4/IPv6；须在授权单 `network_allowlist` 内 | 发起端 IP |
| `credential_fingerprint` | string | 是 | 指纹（SHA256 前 16 位）；禁止明文 | 使用的凭据指纹 |
| `source_host` | string | 是 | 与授权单 `sync_host` 一致 | 执行主机 |
| `risk_flags` | list | 否 | 枚举：`ip_not_allowed` / `out_of_scope` / `credential_mismatch` / `expired` / `n2_missing` | 命中风险时追加 |

---

## 四、枚举定义

### 4.1 `operate_node`（节点）

| 节点 | 名称 | 关联 `operation_type` | 触发角色 |
| --- | --- | --- | --- |
| `N1` | 申请提交 | `apply` | 申请人 |
| `N2` | 技术审核 | `validate` | 系统管理员 |
| `N3` | 身份认证与凭据校验 | `authenticate` | 系统/运维 |
| `N4` | 同步范围配置 | `configure` | 系统管理员 |
| `N5` | 授权审批 | `approve` | 审批人 |
| `N6` | 权限生效 | `activate` | 系统/运维 |
| `N7` | 同步执行 | `sync` | 系统（`sync-bot`） |
| `N8` | 定期复核 | `review` | 审计员/运维 |
| `N9` | 冻结/回收/超时关闭 | `freeze` / `revoke` / `timeout_close` | 运维/系统 |

### 4.2 `operation_type`（操作类型）

| 值 | 说明 | 默认 `result` |
| --- | --- | --- |
| `apply` | 提交授权申请 | `success` |
| `validate` | 技术审核（通过/驳回） | `success` / `terminated` |
| `authenticate` | 凭据/身份校验 | `success` / `failed` |
| `configure` | 同步范围配置变更 | `success` |
| `approve` | 审批（通过/驳回） | `success` / `terminated` |
| `activate` | 权限生效 | `success` |
| `sync` | 执行同步（批次/明细） | `success` / `failed` / `partial` |
| `review` | 定期复核 | `success` |
| `freeze` | 安全冻结 | `terminated` |
| `revoke` | 主动回收 | `terminated` |
| `change` | 授权单变更/更正 | `success` |
| `timeout_close` | 超时关闭 | `terminated` |

### 4.3 与授权单状态映射

| 授权单 `status` | 触发日志 `operation_type` |
| --- | --- |
| `draft` | `apply` |
| `tech_reviewing` | `validate` |
| `pending_approval` | `approve` |
| `active` | `activate` / `sync` |
| `rejected` | `validate` 或 `approve`（`terminated`） |
| `timed_out` | `timeout_close` |
| `frozen` | `freeze` |
| `expired` / `revoked` | `revoke` |

---

## 五、存储格式

### 5.1 主格式：JSON Lines（`.jsonl`）

- 每行一条 JSON 对象，UTF-8（无 BOM），`snake_case` 字段名；
- 单行不超过 64 KB，超出时 `operation_content` 拆分为子日志；
- 文件按天滚动：`mirror-sync-YYYYMMDD.jsonl`；
- 禁止在 JSON 中保存凭据明文，仅保存 `credential_fingerprint`。

```json
{"log_id":"LOG-20261209-00001","auth_id":"AUTH-20261209-001","trace_id":"3f1c8a9e7b2d4f6091a2c3d4e5f60718","parent_log_id":null,"event_time":"2026-12-09T10:00:00.123+08:00","operate_node":"N1","operator":"zhangsan","operator_role":"applicant","reviewer":null,"operation_type":"apply","operation_content":{"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git","target_repo":"git@github.com:unknowfish-azy/yinling_medical.git"},"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git","target_repo":"git@github.com:unknowfish-azy/yinling_medical.git","scope":{"branches":["main"],"tags":["release-*"],"exclude_paths":[".env*","scripts/env*","target/"]},"commit_sha":null,"tag":null,"attempt_no":1,"result":"success","error_code":null,"error_message":null,"client_ip":"10.20.30.40","credential_fingerprint":"a1b2c3d4e5f60718","source_host":"release-bot-01","risk_flags":[]}
{"log_id":"LOG-20261209-00007","auth_id":"AUTH-20261209-001","trace_id":"3f1c8a9e7b2d4f6091a2c3d4e5f60718","parent_log_id":null,"event_time":"2026-12-09T12:05:11.450+08:00","operate_node":"N7","operator":"sync-bot","operator_role":"system","reviewer":null,"operation_type":"sync","operation_content":{"batch":"B20261209-01","total":3},"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git","target_repo":"git@github.com:unknowfish-azy/yinling_medical.git","scope":{"branches":["main"],"tags":["release-*"],"exclude_paths":[".env*","scripts/env*","target/"]},"commit_sha":null,"tag":null,"attempt_no":1,"result":"success","error_code":null,"error_message":null,"client_ip":"10.20.30.40","credential_fingerprint":"a1b2c3d4e5f60718","source_host":"release-bot-01","risk_flags":[]}
{"log_id":"LOG-20261209-00008","auth_id":"AUTH-20261209-001","trace_id":"3f1c8a9e7b2d4f6091a2c3d4e5f60718","parent_log_id":"LOG-20261209-00007","event_time":"2026-12-09T12:05:12.001+08:00","operate_node":"N7","operator":"sync-bot","operator_role":"system","reviewer":null,"operation_type":"sync","operation_content":{"pushed":"main"},"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git","target_repo":"git@github.com:unknowfish-azy/yinling_medical.git","scope":{"branches":["main"],"tags":["release-*"],"exclude_paths":[".env*","scripts/env*","target/"]},"commit_sha":"9f86d081884c7d659a2feaa0c55ad015a3bf4f1b","tag":null,"attempt_no":1,"result":"success","error_code":null,"error_message":null,"client_ip":"10.20.30.40","credential_fingerprint":"a1b2c3d4e5f60718","source_host":"release-bot-01","risk_flags":[]}
```

### 5.2 交换格式：CSV（`.csv`）

- 表头固定，字段顺序与本模板一致；
- `scope`、`operation_content`、`risk_flags` 以 JSON 字符串写入单元格，双引号转义；
- `NULL`/空值统一写为空字符串，禁止写 `null` 字面量；
- 仅用于导出、对账与审计交换，不作为主存储。

```csv
log_id,auth_id,trace_id,parent_log_id,event_time,operate_node,operator,operator_role,reviewer,operation_type,operation_content,source_repo,target_repo,scope,commit_sha,tag,attempt_no,result,error_code,error_message,client_ip,credential_fingerprint,source_host,risk_flags
LOG-20261209-00001,AUTH-20261209-001,3f1c8a9e7b2d4f6091a2c3d4e5f60718,,2026-12-09T10:00:00.123+08:00,N1,zhangsan,applicant,,apply,"{""source_repo"":""git@atomgit.com:kAsi1111111/yinling-medguard.git""}",git@atomgit.com:kAsi1111111/yinling-medguard.git,git@github.com:unknowfish-azy/yinling_medical.git,"{""branches"":[""main""],""tags"":[""release-*""],""exclude_paths"":["".env*"",""scripts/env*"",""target/""]}",,,1,success,,,,10.20.30.40,a1b2c3d4e5f60718,release-bot-01,[]
```

---

## 六、追溯规则

1. **正查**：由 `auth_id` 查全部日志，得到该授权的完整生命周期（N1→N9）。
2. **反查**：由 `commit_sha` 或 `tag` 查同步批次，再经 `auth_id` 定位授权单与范围声明。
3. **链路查**：由 `trace_id` 聚合一次操作的全部节点日志，用于故障定位。
4. **明细定位**：由 `parent_log_id` 找到批次主日志，核对 `result` 与明细汇总是否一致。
5. **一致性**：日志 `source_repo`/`target_repo`/`scope` 与授权单声明不一致时，必须命中 `risk_flags`（`out_of_scope`）。
6. **留存**：日志保留 ≥180 天；授权单归档后其日志仍须可查，不得随授权单删除而清除。

---

## 七、脱敏与禁止项

| 字段 | 处理方式 |
| --- | --- |
| `credential_fingerprint` | 仅允许 SHA256 前 16 位指纹；禁止明文私钥/token |
| `client_ip` | 内网 IP 可保留；对外展示按需掩码末段 |
| `error_message` | 禁止包含 token、密码、密钥、完整路径外的敏感串 |
| `operation_content` | 禁止写入凭据明文；变更场景只记差异字段 |

**禁止项**：人工编辑日志、删除历史行、补写未发生的节点、用日志替代授权单审批记录。

---

## 八、入库前校验规则（模板级）

| 编号 | 校验项 | 规则 | 不通过处理 |
| --- | --- | --- | --- |
| B-01 | 必填完整 | 所有"必填"字段非空 | 拒绝入库并告警 |
| B-02 | 关联存在 | `auth_id` 存在于授权单 | 拒绝入库并告警 |
| B-03 | 格式 | 时间/ID/枚举/JSON 结构符合本模板 | 拒绝入库 |
| B-04 | 结果一致 | 存在明细时，批次 `result` 与明细汇总一致 | 标记 `partial` 并告警 |
| B-05 | 安全 | `client_ip` 在 `network_allowlist`；凭据为指纹 | 命中则追加 `risk_flags` |
| B-06 | 不可篡改 | 已入库日志只允许追加，禁止 UPDATE/DELETE | 由存储层强制 |

---

## 九、填写示例（JSON Lines）

> 日志由系统自动生成，以下示例用于对接开发与格式核对。`auth_id` 均关联 [授权单模板](./mirror-sync-authorization-form.md)。

### 9.1 常规场景（申请 → 审批 → 生效 → 按需同步成功）

```json
{"log_id":"LOG-20261209-00001","auth_id":"AUTH-20261209-001","trace_id":"3f1c8a9e7b2d4f6091a2c3d4e5f60718","parent_log_id":null,"event_time":"2026-12-09T10:00:00.123+08:00","operate_node":"N1","operator":"zhangsan","operator_role":"applicant","reviewer":null,"operation_type":"apply","operation_content":{"business_reason":"灾备单向同步"},"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git","target_repo":"git@github.com:unknowfish-azy/yinling_medical.git","scope":{"branches":["main"],"tags":["release-*"],"exclude_paths":[".env*","scripts/env*","target/"]},"commit_sha":null,"tag":null,"attempt_no":1,"result":"success","error_code":null,"error_message":null,"client_ip":"10.20.30.40","credential_fingerprint":"a1b2c3d4e5f60718","source_host":"release-bot-01","risk_flags":[]}
{"log_id":"LOG-20261209-00002","auth_id":"AUTH-20261209-001","trace_id":"3f1c8a9e7b2d4f6091a2c3d4e5f60718","parent_log_id":null,"event_time":"2026-12-09T10:45:00.010+08:00","operate_node":"N2","operator":"lisi","operator_role":"tech_reviewer","reviewer":"zhaoliu","operation_type":"validate","operation_content":{"opinion":"通过：范围最小化"},"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git","target_repo":"git@github.com:unknowfish-azy/yinling_medical.git","scope":{"branches":["main"],"tags":["release-*"],"exclude_paths":[".env*","scripts/env*","target/"]},"commit_sha":null,"tag":null,"attempt_no":1,"result":"success","error_code":null,"error_message":null,"client_ip":"10.20.30.41","credential_fingerprint":"a1b2c3d4e5f60718","source_host":"release-bot-01","risk_flags":[]}
{"log_id":"LOG-20261209-00003","auth_id":"AUTH-20261209-001","trace_id":"3f1c8a9e7b2d4f6091a2c3d4e5f60718","parent_log_id":null,"event_time":"2026-12-09T11:30:00.500+08:00","operate_node":"N5","operator":"wangwu","operator_role":"approver","reviewer":"zhaoliu","operation_type":"approve","operation_content":{"opinion":"通过：期限合理"},"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git","target_repo":"git@github.com:unknowfish-azy/yinling_medical.git","scope":{"branches":["main"],"tags":["release-*"],"exclude_paths":[".env*","scripts/env*","target/"]},"commit_sha":null,"tag":null,"attempt_no":1,"result":"success","error_code":null,"error_message":null,"client_ip":"10.20.30.42","credential_fingerprint":"a1b2c3d4e5f60718","source_host":"release-bot-01","risk_flags":[]}
{"log_id":"LOG-20261209-00004","auth_id":"AUTH-20261209-001","trace_id":"3f1c8a9e7b2d4f6091a2c3d4e5f60718","parent_log_id":null,"event_time":"2026-12-09T12:00:00.000+08:00","operate_node":"N6","operator":"sync-bot","operator_role":"system","reviewer":"lisi","operation_type":"activate","operation_content":{"effective_time":"2026-12-09 12:00:00"},"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git","target_repo":"git@github.com:unknowfish-azy/yinling_medical.git","scope":{"branches":["main"],"tags":["release-*"],"exclude_paths":[".env*","scripts/env*","target/"]},"commit_sha":null,"tag":null,"attempt_no":1,"result":"success","error_code":null,"error_message":null,"client_ip":"10.20.30.40","credential_fingerprint":"a1b2c3d4e5f60718","source_host":"release-bot-01","risk_flags":[]}
{"log_id":"LOG-20261209-00005","auth_id":"AUTH-20261209-001","trace_id":"3f1c8a9e7b2d4f6091a2c3d4e5f60718","parent_log_id":null,"event_time":"2026-12-09T12:05:11.450+08:00","operate_node":"N7","operator":"sync-bot","operator_role":"system","reviewer":null,"operation_type":"sync","operation_content":{"batch":"B20261209-01","total":2},"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git","target_repo":"git@github.com:unknowfish-azy/yinling_medical.git","scope":{"branches":["main"],"tags":["release-*"],"exclude_paths":[".env*","scripts/env*","target/"]},"commit_sha":null,"tag":null,"attempt_no":1,"result":"success","error_code":null,"error_message":null,"client_ip":"10.20.30.40","credential_fingerprint":"a1b2c3d4e5f60718","source_host":"release-bot-01","risk_flags":[]}
{"log_id":"LOG-20261209-00006","auth_id":"AUTH-20261209-001","trace_id":"3f1c8a9e7b2d4f6091a2c3d4e5f60718","parent_log_id":"LOG-20261209-00005","event_time":"2026-12-09T12:05:12.001+08:00","operate_node":"N7","operator":"sync-bot","operator_role":"system","reviewer":null,"operation_type":"sync","operation_content":{"pushed":"main"},"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git","target_repo":"git@github.com:unknowfish-azy/yinling_medical.git","scope":{"branches":["main"],"tags":["release-*"],"exclude_paths":[".env*","scripts/env*","target/"]},"commit_sha":"9f86d081884c7d659a2feaa0c55ad015a3bf4f1b","tag":null,"attempt_no":1,"result":"success","error_code":null,"error_message":null,"client_ip":"10.20.30.40","credential_fingerprint":"a1b2c3d4e5f60718","source_host":"release-bot-01","risk_flags":[]}
{"log_id":"LOG-20261209-00007","auth_id":"AUTH-20261209-001","trace_id":"3f1c8a9e7b2d4f6091a2c3d4e5f60718","parent_log_id":"LOG-20261209-00005","event_time":"2026-12-09T12:05:12.500+08:00","operate_node":"N7","operator":"sync-bot","operator_role":"system","reviewer":null,"operation_type":"sync","operation_content":{"pushed":"release-2026.12.09-v1.2"},"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git","target_repo":"git@github.com:unknowfish-azy/yinling_medical.git","scope":{"branches":["main"],"tags":["release-*"],"exclude_paths":[".env*","scripts/env*","target/"]},"commit_sha":null,"tag":"release-2026.12.09-v1.2","attempt_no":1,"result":"success","error_code":null,"error_message":null,"client_ip":"10.20.30.40","credential_fingerprint":"a1b2c3d4e5f60718","source_host":"release-bot-01","risk_flags":[]}
```

### 9.2 边界场景（同步失败 + 重试 + IP 不在白名单）

```json
{"log_id":"LOG-20261210-00008","auth_id":"AUTH-20261210-002","trace_id":"7a2b3c4d5e6f708192a3b4c5d6e7f8091","parent_log_id":null,"event_time":"2026-12-10T09:05:00.000+08:00","operate_node":"N7","operator":"sync-bot","operator_role":"system","reviewer":null,"operation_type":"sync","operation_content":{"batch":"B20261210-01","total":1},"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git","target_repo":"git@github.com:unknowfish-azy/yinling_medical.git","scope":{"branches":["main"],"tags":["release-*"],"exclude_paths":[".env*","scripts/env*","target/"]},"commit_sha":null,"tag":null,"attempt_no":1,"result":"failed","error_code":"AUTH_EXPIRED","error_message":"授权已过期或凭据无效","client_ip":"10.20.30.40","credential_fingerprint":"b2c3d4e5f6071829","source_host":"release-bot-02","risk_flags":["expired"]}
{"log_id":"LOG-20261210-00009","auth_id":"AUTH-20261210-002","trace_id":"7a2b3c4d5e6f708192a3b4c5d6e7f8091","parent_log_id":"LOG-20261210-00008","event_time":"2026-12-10T09:05:30.000+08:00","operate_node":"N7","operator":"sync-bot","operator_role":"system","reviewer":null,"operation_type":"sync","operation_content":{"batch":"B20261210-01","retry_of":"LOG-20261210-00008"},"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git","target_repo":"git@github.com:unknowfish-azy/yinling_medical.git","scope":{"branches":["main"],"tags":["release-*"],"exclude_paths":[".env*","scripts/env*","target/"]},"commit_sha":null,"tag":null,"attempt_no":2,"result":"success","error_code":null,"error_message":null,"client_ip":"172.16.5.8","credential_fingerprint":"b2c3d4e5f6071829","source_host":"release-bot-02","risk_flags":[]}
{"log_id":"LOG-20261210-00010","auth_id":"AUTH-20261210-002","trace_id":"7a2b3c4d5e6f708192a3b4c5d6e7f8091","parent_log_id":null,"event_time":"2026-12-10T09:10:00.000+08:00","operate_node":"N7","operator":"sync-bot","operator_role":"system","reviewer":null,"operation_type":"sync","operation_content":{"batch":"B20261210-02","total":1,"refused":"main"},"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git","target_repo":"git@github.com:unknowfish-azy/yinling_medical.git","scope":{"branches":["main"],"tags":["release-*"],"exclude_paths":[".env*","scripts/env*","target/"]},"commit_sha":null,"tag":null,"attempt_no":1,"result":"terminated","error_code":"IP_NOT_ALLOWED","error_message":"来源 IP 不在授权白名单","client_ip":"203.0.113.9","credential_fingerprint":"b2c3d4e5f6071829","source_host":"release-bot-02","risk_flags":["ip_not_allowed"]}
```

### 9.3 典型场景（范围变更 + 冻结回收 + 超时关闭）

```json
{"log_id":"LOG-20261215-00011","auth_id":"AUTH-20261209-001","trace_id":"aa11bb22cc33dd44ee55ff6677889900","parent_log_id":null,"event_time":"2026-12-15T10:00:00.000+08:00","operate_node":"N4","operator":"lisi","operator_role":"sysadmin","reviewer":"zhaoliu","operation_type":"change","operation_content":{"field":"expire_time","before":"2026-03-09 12:00:00","after":"2026-04-08 12:00:00","version":2},"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git","target_repo":"git@github.com:unknowfish-azy/yinling_medical.git","scope":{"branches":["main"],"tags":["release-*"],"exclude_paths":[".env*","scripts/env*","target/"]},"commit_sha":null,"tag":null,"attempt_no":1,"result":"success","error_code":null,"error_message":null,"client_ip":"10.20.30.41","credential_fingerprint":"a1b2c3d4e5f60718","source_host":"release-bot-01","risk_flags":[]}
{"log_id":"LOG-20261216-00012","auth_id":"AUTH-20261209-001","trace_id":"bb22cc33dd44ee55ff6677889900aa11","parent_log_id":null,"event_time":"2026-12-16T02:00:00.000+08:00","operate_node":"N9","operator":"system","operator_role":"system","reviewer":"zhaoliu","operation_type":"freeze","operation_content":{"reason":"检测到异常推送，安全冻结"},"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git","target_repo":"git@github.com:unknowfish-azy/yinling_medical.git","scope":{"branches":["main"],"tags":["release-*"],"exclude_paths":[".env*","scripts/env*","target/"]},"commit_sha":null,"tag":null,"attempt_no":1,"result":"terminated","error_code":null,"error_message":null,"client_ip":"10.20.30.40","credential_fingerprint":"a1b2c3d4e5f60718","source_host":"release-bot-01","risk_flags":["n2_missing"]}
{"log_id":"LOG-20261220-00013","auth_id":"AUTH-20261211-003","trace_id":"cc33dd44ee55ff6677889900aa11bb22","parent_log_id":null,"event_time":"2026-12-20T00:00:00.000+08:00","operate_node":"N9","operator":"system","operator_role":"system","reviewer":null,"operation_type":"timeout_close","operation_content":{"reason":"审批超时未处理"},"source_repo":"git@atomgit.com:kAsi1111111/yinling-medguard.git","target_repo":"git@github.com:unknowfish-azy/yinling_medical.git","scope":{"branches":["main"],"tags":["release-*"],"exclude_paths":[".env*","scripts/env*","target/"]},"commit_sha":null,"tag":null,"attempt_no":1,"result":"terminated","error_code":null,"error_message":null,"client_ip":"10.20.30.40","credential_fingerprint":null,"source_host":"release-bot-01","risk_flags":[]}
```

---

## 十、逐字段校验规则说明

> "必填"列中"条件"表示仅在对应场景下必填；系统自动生成时由程序保证，人工核对时按下表判定。

### 10.1 标识与时间

| 字段 | 必填 | 类型 | 长度/格式 | 可选值 | 非法值判定标准 |
| --- | --- | --- | --- | --- | --- |
| `log_id` | 是 | string | `^LOG-\d{8}-\d{5}$` | — | 正则不匹配；日期段与 `event_time` 不一致；重复 |
| `auth_id` | 是 | string | `^AUTH-\d{8}-\d{3}$` | — | 正则不匹配；授权单不存在；与 `scope` 明显矛盾 |
| `trace_id` | 是 | string | 32–64 位十六进制或 UUID | — | 长度越界；含非十六进制字符；同一链路内不一致 |
| `parent_log_id` | 条件 | string | 同 `log_id` 格式 | — | 指向不存在的日志；指向非批次主日志；自我引用 |
| `event_time` | 是 | datetime | ISO 8601，`YYYY-MM-DDTHH:mm:ss.sss+08:00` | — | 使用 ` ` 分隔或缺毫秒；无 `+08:00`；晚于当前时间超阈值；早于 `apply_time` |
| `operate_node` | 是 | enum | — | `N1`~`N9` | 未定义节点；与 `operation_type` 不匹配（如 `N5` 记 `sync`） |

### 10.2 操作主体

| 字段 | 必填 | 类型 | 长度/格式 | 可选值 | 非法值判定标准 |
| --- | --- | --- | --- | --- | --- |
| `operator` | 是 | string | 账号或系统标识，≤64 字符 | — | 空；与 `operator_role` 明显不符（如 `system` 角色却填个人账号） |
| `operator_role` | 是 | enum | — | `applicant` / `tech_reviewer` / `approver` / `sysadmin` / `mirror_ops` / `auditor` / `system` | 未定义角色 |
| `reviewer` | 条件 | string | 账号，≤64 字符 | — | 双人复核场景为空；等于 `operator`；非授权单 `reviewer_n2` |

### 10.3 操作与对象

| 字段 | 必填 | 类型 | 长度/格式 | 可选值 | 非法值判定标准 |
| --- | --- | --- | --- | --- | --- |
| `operation_type` | 是 | enum | — | `apply`/`validate`/`authenticate`/`configure`/`approve`/`activate`/`sync`/`review`/`freeze`/`revoke`/`change`/`timeout_close` | 未定义类型；与 `operate_node` 不匹配 |
| `operation_content` | 是 | object | JSON 对象，≤64 KB | — | 非对象（数组/字符串）；不可解析；变更场景缺 `before`/`after` |
| `source_repo` | 是 | string | SSH 地址 | 与授权单一致 | 与授权单声明不一致；非 SSH 形式 |
| `target_repo` | 是 | string | SSH 地址 | 与授权单一致 | 与授权单声明不一致；非 SSH 形式 |
| `scope` | 是 | object | 含 `branches`/`tags`/`exclude_paths` 三数组 | — | 缺任一数组；超出授权单声明范围；`exclude_paths` 缺强制项 |
| `commit_sha` | 条件 | string | 40 位小写十六进制 | — | 长度/字符不符（非 0-9a-f）；同步明细为空 |
| `tag` | 条件 | string | 匹配 `tag_scope` | `release-*` | 不匹配授权单 `tag_scope`；同步明细为空 |
| `attempt_no` | 否 | int | ≥1 | — | <1；非重试却 >1；重试未递增 |

### 10.4 操作结果

| 字段 | 必填 | 类型 | 长度/格式 | 可选值 | 非法值判定标准 |
| --- | --- | --- | --- | --- | --- |
| `result` | 是 | enum | — | `success` / `failed` / `partial` / `terminated` | 未定义值；成功却带 `error_code`；失败却无 `error_code` |
| `error_code` | 条件 | string | 大写下划线，≤64 字符 | 系统错误码表 | `failed`/`partial` 时为空；含小写或空格 |
| `error_message` | 条件 | string | ≤500 字符 | — | `failed`/`partial` 时为空；含 token/密钥/密码明文 |

### 10.5 追溯与安全

| 字段 | 必填 | 类型 | 长度/格式 | 可选值 | 非法值判定标准 |
| --- | --- | --- | --- | --- | --- |
| `client_ip` | 是 | string | IPv4/IPv6 | — | 格式非法；不在 `network_allowlist`（须命中 `ip_not_allowed`）；`127.0.0.1` 但 `sync_host` 为远端 |
| `credential_fingerprint` | 是（生效后） | string | SHA256 前 16 位十六进制 | — | 明文；长度/字符不符；与授权单指纹不一致 |
| `source_host` | 是 | string | 主机名/IP，≤128 字符 | 与授权单 `sync_host` 一致 | 与授权单不一致；空 |
| `risk_flags` | 否 | list | 枚举子集 | `ip_not_allowed`/`out_of_scope`/`credential_mismatch`/`expired`/`n2_missing` | 未定义标志；命中条件不成立却标记 |

---

## 十一、常见填写错误与规避

| 常见错误 | 后果 | 规避方法 |
| --- | --- | --- |
| `event_time` 用空格分隔、缺 `+08:00` | 格式校验失败，无法入库 | 严格 ISO 8601 毫秒 + 时区 |
| `log_id` 日期段与事件日期不符 | 追溯与按天滚动错乱 | 由系统按 `event_time` 生成 |
| 明细日志 `parent_log_id` 指向错误 | 批次与明细对不上 | 明细生成时回填批次主日志 `log_id` |
| `scope` 超出授权单声明 | 越权重推风险 | 日志 `scope` 取自授权单快照，禁止运行时放大 |
| `commit_sha` 大写或带空格 | 反查失败 | 统一小写 40 位 |
| `result=success` 却带 `error_code` | 结果一致性校验失败 | 成功时 `error_code`/`error_message` 置空 |
| `failed` 未填错误码 | 无法定位原因 | 强制填 `error_code` + `error_message` |
| `client_ip` 不在白名单 | 安全告警 | 追加 `risk_flags=ip_not_allowed`，并阻断同步 |
| `credential_fingerprint` 填明文 | 泄密风险 | 只填指纹，明文由 KMS/Vault 保管 |
| 人工补写/修改历史日志 | 审计失效 | append-only，更正用 `change` 追加 |
| 同一 `trace_id` 混用不同链路 | 链路追踪污染 | 一次操作生成唯一 `trace_id` |

---

## 十二、校验不通过处理指引

| 校验编号 | 典型不通过情形 | 处理动作 | 是否可入库 |
| --- | --- | --- | --- |
| B-01 | 必填字段为空 | 系统自动补齐；补齐失败则丢弃并告警 | 否 |
| B-02 | `auth_id` 不存在 | 丢弃并告警，通知运维核查来源 | 否 |
| B-03 | 时间/ID/枚举/JSON 非法 | 丢弃并告警；程序缺陷需修复 | 否 |
| B-04 | 批次结果与明细不一致 | 强制改判 `partial` 并告警 | 是（改判后） |
| B-05 | IP/凭据/范围越界 | 保留日志并追加 `risk_flags`，同时阻断操作并告警 | 是（标记后） |
| B-06 | 尝试 UPDATE/DELETE | 存储层拒绝；触发安全事件 | — |
| 关联类 | 日志 `scope` 与授权单不符 | 以授权单为准；差异写入 `out_of_scope` 并复核 | 是（标记后） |
| 关联类 | `tag`/`commit_sha` 无法反查授权单 | 告警并核查同步范围是否被篡改 | 是（待核查） |
