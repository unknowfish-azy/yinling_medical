# 镜像仓库同步授权单（标准化模板）

> 模板版本：v1.0（2026-12-09）
> 适用范围：`origin`（atomgit 主仓库）→ 镜像仓库（github 异地镜像）的单向同步授权。
> 配套文件：[镜像同步审计日志模板](./mirror-sync-audit-log.md)、[整合规范与校验清单](../mirror-sync-templates-spec.md)
> 使用说明：复制"二、空白授权单（YAML）"到工单系统或 `docs/release/auth/` 下填写；字段约束以"三、字段定义与约束"为准。

---

## 一、填写总原则

1. 授权单号 `auth_id` 唯一，规则 `AUTH-YYYYMMDD-NNN`（当日序号，从 001 起）。
2. 同步方向仅允许 `origin_to_github`（单向），禁止反向回推。
3. 范围最小化：仅声明实际需要的仓库/分支/标签；排除项必须包含敏感文件与构建产物。
4. 有效期默认 90 天，最长 180 天；到期自动回收，禁止默认延期。
5. 申请人与审批人不得为同一人；权限生效、范围变更、回收须双人复核。
6. 凭据仅使用 deploy key 或细粒度 token（bot 账号），禁止个人账号 token。

---

## 二、空白授权单（YAML，可直接复制填写）

```yaml
# ===== 基本信息 =====
auth_id: AUTH-20261209-001            # 必填，唯一，规则 AUTH-YYYYMMDD-NNN
apply_time: "2026-12-09 10:00:00"      # 必填，格式 YYYY-MM-DD HH:mm:ss（Asia/Shanghai）
applicant_name: ""                    # 必填，申请人姓名
applicant_account: ""                 # 必填，申请人平台账号（非个人 token）
applicant_dept: ""                    # 必填，部门/团队
applicant_contact: ""                 # 必填，邮箱或企业 IM
business_reason: ""                   # 必填，业务必要性（≥20 字，说明灾备/协作场景）
urgency: normal                       # 必填，枚举：normal | urgent

# ===== 授权对象与范围 =====
source_repo: "git@atomgit.com:kAsi1111111/yinling-medguard.git"   # 必填
target_repo: "git@github.com:unknowfish-azy/yinling_medical.git" # 必填
sync_direction: origin_to_github      # 必填，枚举：origin_to_github（仅此一种）
branch_scope:                         # 必填，至少一项；禁止 dev/test/staging
  - main
tag_scope:                            # 必填，至少一项；禁止 hotfix-* 直推镜像
  - "release-*"
exclude_paths:                        # 必填，至少包含以下敏感项
  - ".env*"
  - "scripts/env*"
  - "target/"
  - "**/*.pem"
  - "**/*.key"
sync_frequency: on_demand             # 必填，枚举：on_demand | daily | weekly
trigger_mode: manual                  # 必填，枚举：manual | scheduled

# ===== 权限与凭据 =====
permission_level: push_scoped         # 必填，枚举：push_scoped（唯一允许值）
credential_type: deploy_key           # 必填，枚举：deploy_key | fine_grained_token
credential_fingerprint: ""            # 生效后必填，凭据指纹（非明文）
network_allowlist:                    # 必填，发布机出口 IP/内网网段
  - ""
sync_host: ""                         # 必填，执行同步的主机名/IP

# ===== 有效期与复核 =====
effective_time: "2026-12-09 12:00:00" # 必填，计划生效时间
expire_time: "2026-03-09 12:00:00"    # 必填，≤180 天；到期自动回收
review_cycle_days: 30                 # 必填，复核周期（天），固定 30
auto_revoke: true                     # 必填，固定 true

# ===== 审批流程 =====
tech_reviewer: ""                     # 必填，系统管理员
tech_review_time: ""                  # 技术审核完成时间
tech_review_opinion: ""               # 技术审核意见（通过/驳回+原因）
approver: ""                          # 必填，审批人（不得与申请人相同）
approve_time: ""                      # 审批完成时间
approve_opinion: ""                   # 审批意见（通过/驳回+原因）
reviewer_n2: ""                       # 双人复核人（生效/变更/回收时必填）

# ===== 签署信息 =====
applicant_signature: ""               # 必填，申请人签署（姓名+日期）
approver_signature: ""                # 必填，审批人签署（姓名+日期）
compliance_confirm: false             # 必填，合规确认（最小权限/凭据不入库/留痕）

# ===== 状态与变更 =====
status: draft                         # 枚举：draft|tech_reviewing|pending_approval|active|rejected|timed_out|frozen|expired|revoked
version: 1                            # 变更时递增，从 1 起
change_log: []                        # 变更记录：[{version, content, by, time}]
```

---

## 三、字段定义与约束

### 3.1 基本信息

| 字段 | 类型 | 必填 | 约束规则 | 填写说明 |
| --- | --- | --- | --- | --- |
| `auth_id` | string | 是 | `^AUTH-\d{8}-\d{3}$`；全局唯一 | 系统生成或按规则填写，提交后不可修改 |
| `apply_time` | datetime | 是 | `YYYY-MM-DD HH:mm:ss`，Asia/Shanghai | 申请发起时间 |
| `applicant_name` | string | 是 | 2–50 字符 | 申请人真实姓名 |
| `applicant_account` | string | 是 | 平台账号格式；禁止填写个人 token | 用于身份校验与审计 |
| `applicant_dept` | string | 是 | 2–100 字符 | 部门/团队名称 |
| `applicant_contact` | string | 是 | 邮箱或企业 IM 标识 | 用于驳回/超时通知 |
| `business_reason` | string | 是 | ≥20 字符 | 说明灾备、协作或合规必要性 |
| `urgency` | enum | 是 | `normal` / `urgent` | `urgent` 需审批人书面说明 |

### 3.2 授权对象与范围

| 字段 | 类型 | 必填 | 约束规则 | 填写说明 |
| --- | --- | --- | --- | --- |
| `source_repo` | string | 是 | 必须是 `origin` 的 SSH 地址 | 固定 `git@atomgit.com:...` |
| `target_repo` | string | 是 | 必须是镜像仓库 SSH 地址 | 固定 github 镜像地址 |
| `sync_direction` | enum | 是 | 仅 `origin_to_github` | 禁止反向或双向 |
| `branch_scope` | list | 是 | 至少 1 项；仅允许 `main` | 禁止 `dev/test/staging/*` |
| `tag_scope` | list | 是 | 至少 1 项；仅允许 `release-*` | 禁止 `hotfix-*` 直推镜像 |
| `exclude_paths` | list | 是 | 必须含 `.env*`、`scripts/env*`、`target/` | 敏感文件与构建产物强制排除 |
| `sync_frequency` | enum | 是 | `on_demand` / `daily` / `weekly` | 与期限、业务量匹配 |
| `trigger_mode` | enum | 是 | `manual` / `scheduled` | `scheduled` 需在配置单中固化 |

### 3.3 权限、凭据与网络

| 字段 | 类型 | 必填 | 约束规则 | 填写说明 |
| --- | --- | --- | --- | --- |
| `permission_level` | enum | 是 | 仅 `push_scoped` | 禁止 `admin`/删除/设置权限 |
| `credential_type` | enum | 是 | `deploy_key` / `fine_grained_token` | 禁止个人 token |
| `credential_fingerprint` | string | 生效后必填 | 指纹格式（如 SHA256 前 16 位）；禁止明文 | 由运维方在 N6 写入 |
| `network_allowlist` | list | 是 | 至少 1 项；CIDR 或 IP | 仅允许发布机出口 IP/内网 |
| `sync_host` | string | 是 | 主机名或 IP | 执行同步的固定主机 |

### 3.4 有效期与复核

| 字段 | 类型 | 必填 | 约束规则 | 填写说明 |
| --- | --- | --- | --- | --- |
| `effective_time` | datetime | 是 | 晚于审批通过时间 | 计划生效时间 |
| `expire_time` | datetime | 是 | 与 `effective_time` 间隔 ≤180 天 | 到期自动回收 |
| `review_cycle_days` | int | 是 | 固定 30 | 每 30 天复核使用记录 |
| `auto_revoke` | bool | 是 | 固定 `true` | 禁止默认延期 |

### 3.5 审批流程与签署

| 字段 | 类型 | 必填 | 约束规则 | 填写说明 |
| --- | --- | --- | --- | --- |
| `tech_reviewer` | string | 是 | 系统管理员账号 | N2 责任主体 |
| `tech_review_time` | datetime | 条件必填 | N2 完成后填写 | 通过/驳回时间 |
| `tech_review_opinion` | string | 条件必填 | 通过或驳回+原因 | 驳回必须写明原因 |
| `approver` | string | 是 | 审批人账号；**不得等于 `applicant_account`** | N5 责任主体 |
| `approve_time` | datetime | 条件必填 | N5 完成后填写 | 审批时间 |
| `approve_opinion` | string | 条件必填 | 通过或驳回+原因 | 通过/驳回意见 |
| `reviewer_n2` | string | 条件必填 | 生效/变更/回收时必填，且不得为操作人 | 双人复核签字 |
| `applicant_signature` | string | 是 | 姓名+日期 | 承诺范围真实、必要性属实 |
| `approver_signature` | string | 是 | 姓名+日期 | 承诺已核验范围与期限 |
| `compliance_confirm` | bool | 是 | 必须 `true` 方可进入审批 | 确认最小权限、凭据不入库、操作留痕 |

### 3.6 状态与变更

| 字段 | 类型 | 必填 | 约束规则 | 填写说明 |
| --- | --- | --- | --- | --- |
| `status` | enum | 是 | 见下方状态枚举 | 由流程驱动，禁止手工跳转 |
| `version` | int | 是 | ≥1；变更时递增 | 变更授权单版本号 |
| `change_log` | list | 否 | 每项含 `version/content/by/time` | 范围变更、延期、冻结等均记录 |

状态枚举与流转：`draft → tech_reviewing → pending_approval → active → expired/revoked`；旁路：`rejected`（可修订重提）、`timed_out`（超时关闭）、`frozen`（安全冻结，转回收）。

---

## 四、提交前校验规则（模板级）

| 编号 | 校验项 | 规则 | 不通过处理 |
| --- | --- | --- | --- |
| A-01 | 必填完整 | 所有"必填"字段非空 | 禁止提交 |
| A-02 | 唯一性 | `auth_id` 全局唯一；同一需求无未关闭申请 | 退回 |
| A-03 | 方向与范围 | 仅 `origin_to_github`；分支/标签在允许集合内 | 退回并记录 |
| A-04 | 排除项 | 含 `.env*`、`scripts/env*`、`target/` | 禁止提交 |
| A-05 | 期限 | ≤180 天；`expire_time > effective_time` | 退回 |
| A-06 | 职责分离 | `approver != applicant_account`；`reviewer_n2` 非操作人 | 禁止进入审批 |
| A-07 | 凭据 | 凭据形态为 deploy_key/fine_grained_token；无明文 | 退回 |
| A-08 | 合规 | `compliance_confirm = true` | 禁止提交 |

---

## 五、填写示例

### 5.1 常规场景（按需手动同步，90 天有效期）

适用：日常灾备，人工触发，单一发布机。

```yaml
# ===== 基本信息 =====
auth_id: AUTH-20261209-001
apply_time: "2026-12-09 10:00:00"
applicant_name: "张三"
applicant_account: "zhangsan"
applicant_dept: "平台研发部"
applicant_contact: "zhangsan@example.com"
business_reason: "为防范主仓库不可用风险，需将 main 分支与 release 标签单向同步至异地镜像，保障灾备与团队协作。"
urgency: normal

# ===== 授权对象与范围 =====
source_repo: "git@atomgit.com:kAsi1111111/yinling-medguard.git"
target_repo: "git@github.com:unknowfish-azy/yinling_medical.git"
sync_direction: origin_to_github
branch_scope:
  - main
tag_scope:
  - "release-*"
exclude_paths:
  - ".env*"
  - "scripts/env*"
  - "target/"
  - "**/*.pem"
  - "**/*.key"
sync_frequency: on_demand
trigger_mode: manual

# ===== 权限与凭据 =====
permission_level: push_scoped
credential_type: deploy_key
credential_fingerprint: "a1b2c3d4e5f60718"
network_allowlist:
  - "10.20.30.40/32"
sync_host: "release-bot-01"

# ===== 有效期与复核 =====
effective_time: "2026-12-09 12:00:00"
expire_time: "2026-03-09 12:00:00"
review_cycle_days: 30
auto_revoke: true

# ===== 审批流程 =====
tech_reviewer: "lisi"
tech_review_time: "2026-12-09 11:00:00"
tech_review_opinion: "通过：范围最小化，敏感排除项齐全"
approver: "wangwu"
approve_time: "2026-12-09 11:30:00"
approve_opinion: "通过：灾备必要，期限合理"
reviewer_n2: "zhaoliu"

# ===== 签署信息 =====
applicant_signature: "张三 2026-12-09"
approver_signature: "王五 2026-12-09"
compliance_confirm: true

# ===== 状态与变更 =====
status: active
version: 1
change_log:
  - {version: 1, content: "首次提交并完成审批", by: "zhangsan", time: "2026-12-09 11:30:00"}
```

### 5.2 边界场景（最长 180 天 + 紧急 + 细粒度 token + 多网段）

适用：重大活动保障，需长期授权并加急审批。

```yaml
auth_id: AUTH-20261210-002
apply_time: "2026-12-10 09:00:00"
applicant_name: "李四"
applicant_account: "lisi"
applicant_dept: "运维保障部"
applicant_contact: "lisi@example.com"
business_reason: "重大活动期间需将发布产物持续同步至异地镜像，保障活动期间的代码灾备与快速回滚能力。"
urgency: urgent
source_repo: "git@atomgit.com:kAsi1111111/yinling-medguard.git"
target_repo: "git@github.com:unknowfish-azy/yinling_medical.git"
sync_direction: origin_to_github
branch_scope:
  - main
tag_scope:
  - "release-*"
exclude_paths:
  - ".env*"
  - "scripts/env*"
  - "target/"
sync_frequency: daily
trigger_mode: scheduled
permission_level: push_scoped
credential_type: fine_grained_token
credential_fingerprint: "b2c3d4e5f6071829"
network_allowlist:
  - "10.20.30.0/24"
  - "172.16.5.8/32"
sync_host: "release-bot-02"
effective_time: "2026-12-10 10:00:00"
expire_time: "2026-06-08 10:00:00"   # 距生效 180 天，上限值
review_cycle_days: 30
auto_revoke: true
tech_reviewer: "zhangsan"
tech_review_time: "2026-12-10 09:20:00"
tech_review_opinion: "通过：活动保障需要，排除项齐全"
approver: "wangwu"
approve_time: "2026-12-10 09:40:00"
approve_opinion: "通过：urgent 已书面说明（活动保障），同意 180 天上限"
reviewer_n2: "zhaoliu"
applicant_signature: "李四 2026-12-10"
approver_signature: "王五 2026-12-10"
compliance_confirm: true
status: active
version: 1
change_log:
  - {version: 1, content: "加急审批通过", by: "lisi", time: "2026-12-10 09:40:00"}
```

### 5.3 典型场景（范围变更与到期回收）

范围变更：`version` 递增并追加 `change_log`，重新走 N2→N5→N6。

```yaml
# 在 5.1 基础上变更
auth_id: AUTH-20261209-001
tag_scope:
  - "release-*"
version: 2
change_log:
  - {version: 1, content: "首次提交并完成审批", by: "zhangsan", time: "2026-12-09 11:30:00"}
  - {version: 2, content: "延期 30 天并复核通过", by: "zhangsan", time: "2026-12-15 10:00:00"}
status: active
```

> 范围/期限变更必须重新审批；禁止直接改 `expire_time` 而不递增 `version`。

到期回收：由系统将 `status` 置为 `expired`，并追加 `change_log`。

```yaml
change_log:
  - {version: 1, content: "首次提交并完成审批", by: "zhangsan", time: "2026-12-09 11:30:00"}
  - {version: 2, content: "到期自动回收（expire_time 到达）", by: "system", time: "2026-03-09 12:00:00"}
status: expired
```

---

## 六、逐字段校验规则说明

> "必填"列中"条件"表示仅在对应流程阶段或场景下必填；"非法值判定"为系统或审核人可执行的判定标准。

### 6.1 基本信息

| 字段 | 必填 | 类型 | 长度/格式 | 可选值 | 非法值判定标准 |
| --- | --- | --- | --- | --- | --- |
| `auth_id` | 是 | string | `^AUTH-\d{8}-\d{3}$`，16 字符 | — | 不匹配正则；含字母/空格；序号非 3 位；已被占用 |
| `apply_time` | 是 | datetime | `YYYY-MM-DD HH:mm:ss` | — | 含 `T` 或时区后缀；用 `/` 分隔；非法日期（如 `2026-13-09`）；晚于当前时间 |
| `applicant_name` | 是 | string | 2–50 字符 | — | 长度越界；纯数字；含 `<>&` 等特殊符号 |
| `applicant_account` | 是 | string | 平台账号格式，≤64 字符 | — | 填写 token/密钥；与 `approver` 相同；含空格 |
| `applicant_dept` | 是 | string | 2–100 字符 | — | 长度越界；含特殊符号 |
| `applicant_contact` | 是 | string | 邮箱或企业 IM 标识 | — | 不含 `@` 且非合法 IM 标识；明显占位符 |
| `business_reason` | 是 | string | ≥20 字符 | — | 少于 20 字符；仅"需要同步"等无信息量描述 |
| `urgency` | 是 | enum | — | `normal` / `urgent` | 其他取值；`urgent` 但 `approve_opinion` 未书面说明 |

### 6.2 授权对象与范围

| 字段 | 必填 | 类型 | 长度/格式 | 可选值 | 非法值判定标准 |
| --- | --- | --- | --- | --- | --- |
| `source_repo` | 是 | string | SSH 地址 | 固定 origin 地址 | 非 `git@atomgit.com:` 前缀；使用 HTTPS |
| `target_repo` | 是 | string | SSH 地址 | 固定镜像地址 | 非 `git@github.com:` 前缀；指向非授权镜像 |
| `sync_direction` | 是 | enum | — | 仅 `origin_to_github` | 其他取值（含 `github_to_origin`、`bidirectional`） |
| `branch_scope` | 是 | list | ≥1 项 | 仅 `main` | 空数组；含 `dev` / `test` / `staging` / `feature/*` 等 |
| `tag_scope` | 是 | list | ≥1 项 | 仅 `release-*` | 空数组；含 `hotfix-*` 或具体版本号 |
| `exclude_paths` | 是 | list | ≥3 项，glob | — | 缺 `.env*`、`scripts/env*`、`target/` 任一 |
| `sync_frequency` | 是 | enum | — | `on_demand` / `daily` / `weekly` | 其他取值 |
| `trigger_mode` | 是 | enum | — | `manual` / `scheduled` | 其他取值；`scheduled` 未关联调度配置 |

### 6.3 权限、凭据与网络

| 字段 | 必填 | 类型 | 长度/格式 | 可选值 | 非法值判定标准 |
| --- | --- | --- | --- | --- | --- |
| `permission_level` | 是 | enum | — | 仅 `push_scoped` | `admin`、`delete`、`settings` 等 |
| `credential_type` | 是 | enum | — | `deploy_key` / `fine_grained_token` | 个人 token；SSH 明文私钥 |
| `credential_fingerprint` | 生效后必填 | string | SHA256 前 16 位十六进制 | — | 明文私钥/token；长度或字符不符；含 `-----BEGIN` |
| `network_allowlist` | 是 | list | ≥1 项，CIDR 或 IP | — | 空数组；非法 CIDR（如 `10.0.0.0/33`）；`0.0.0.0/0` |
| `sync_host` | 是 | string | 主机名或 IP，≤128 字符 | — | 空；与实际执行主机不符 |

### 6.4 有效期与复核

| 字段 | 必填 | 类型 | 长度/格式 | 可选值 | 非法值判定标准 |
| --- | --- | --- | --- | --- | --- |
| `effective_time` | 是 | datetime | `YYYY-MM-DD HH:mm:ss` | — | 早于或等于 `approve_time`；格式非法 |
| `expire_time` | 是 | datetime | `YYYY-MM-DD HH:mm:ss` | — | ≤`effective_time`；与 `effective_time` 间隔 >180 天 |
| `review_cycle_days` | 是 | int | 固定 30 | `30` | 其他数值 |
| `auto_revoke` | 是 | bool | 固定 `true` | `true` | `false` |

### 6.5 审批流程与签署

| 字段 | 必填 | 类型 | 长度/格式 | 可选值 | 非法值判定标准 |
| --- | --- | --- | --- | --- | --- |
| `tech_reviewer` | 是 | string | 账号，≤64 字符 | — | 空；等于 `applicant_account`；非系统管理员角色 |
| `tech_review_time` | 条件 | datetime | `YYYY-MM-DD HH:mm:ss` | — | N2 完成后仍为空；早于 `apply_time` |
| `tech_review_opinion` | 条件 | string | ≥4 字符 | 通过 / 驳回+原因 | 驳回未写原因；仅"同意"无核验说明 |
| `approver` | 是 | string | 账号，≤64 字符 | — | 空；等于 `applicant_account` |
| `approve_time` | 条件 | datetime | `YYYY-MM-DD HH:mm:ss` | — | N5 完成后仍为空；早于 `tech_review_time` |
| `approve_opinion` | 条件 | string | ≥4 字符 | 通过 / 驳回+原因 | 驳回未写原因；`urgent` 无书面说明 |
| `reviewer_n2` | 条件 | string | 账号，≤64 字符 | — | 生效/变更/回收时为空；等于当次操作人 |
| `applicant_signature` | 是 | string | 姓名+日期 | — | 空；无日期；与 `applicant_name` 不一致 |
| `approver_signature` | 是 | string | 姓名+日期 | — | 空；无日期；与 `approver` 姓名不一致 |
| `compliance_confirm` | 是 | bool | — | `true` | `false` 或空 |

### 6.6 状态与变更

| 字段 | 必填 | 类型 | 长度/格式 | 可选值 | 非法值判定标准 |
| --- | --- | --- | --- | --- | --- |
| `status` | 是 | enum | — | `draft` / `tech_reviewing` / `pending_approval` / `active` / `rejected` / `timed_out` / `frozen` / `expired` / `revoked` | 未定义值；无对应日志支撑的跳转（如 `draft` 直接 `active`） |
| `version` | 是 | int | ≥1 | — | <1；范围变更后未递增 |
| `change_log` | 否 | list | 每项含 `version` / `content` / `by` / `time` | — | 元素缺字段；`version` 与本单 `version` 无对应关系 |

---

## 七、常见填写错误与规避

| 常见错误 | 后果 | 规避方法 |
| --- | --- | --- |
| `auth_id` 手工编造、位数不足 | 唯一性校验失败，无法提交 | 按 `AUTH-YYYYMMDD-NNN` 生成，提交前查重 |
| 时间写成 `2026-12-09T10:00:00` | 格式校验失败 | 授权单统一 `YYYY-MM-DD HH:mm:ss` |
| `branch_scope` 填 `dev` 或 `feature/x` | 范围违规 | 仅 `main`；其他分支走正常开发流程 |
| `tag_scope` 填具体版本号 | 范围失控 | 使用 `release-*` 通配，不填单个 tag |
| `exclude_paths` 漏 `target/` | 构建产物入镜像 | 三项必含，建议再加 `**/*.pem`、`**/*.key` |
| `approver` 与申请人相同 | 职责分离校验失败 | 审批人独立设置；系统强制校验 |
| `expire_time` 超 180 天 | 期限校验失败 | 到期重新申请；禁止默认延期 |
| `credential_fingerprint` 填明文 | 安全校验失败 | 仅填 SHA256 前 16 位指纹 |
| `reviewer_n2` 填操作人本人 | 双人复核失效 | 复核人不得为当次操作人 |
| `urgency=urgent` 但审批意见未说明 | 审批不通过 | 在 `approve_opinion` 写明加急理由 |
| 范围变更未递增 `version` | 变更无法追溯 | 变更必递增版本并追加 `change_log` |
| `compliance_confirm` 未勾选即提交 | 禁止提交 | 提交前确认最小权限、凭据不入库、操作留痕 |

---

## 八、校验不通过处理指引

| 校验编号 | 典型不通过情形 | 处理动作 | 责任角色 | 是否可重新提交 |
| --- | --- | --- | --- | --- |
| A-01 | 必填字段为空 | 补齐字段；系统给出缺失清单 | 申请人 | 是 |
| A-02 | `auth_id` 重复 / 同需求未关闭 | 更换编号或关闭旧单 | 申请人 | 是 |
| A-03 | 方向 / 分支 / 标签越界 | 修正为允许集合；记录越界原因 | 申请人 | 是 |
| A-04 | 排除项缺失 | 补齐敏感排除项 | 申请人 | 是 |
| A-05 | 期限 >180 天或时间倒挂 | 调整 `expire_time` / `effective_time` | 申请人 | 是 |
| A-06 | 审批人=申请人、复核人=操作人 | 更换审批 / 复核人 | 申请人 + 系统管理员 | 是 |
| A-07 | 凭据为个人 token / 明文 | 改用 deploy_key 或细粒度 token 指纹 | 运维方 | 是 |
| A-08 | `compliance_confirm` 非 true | 重新确认合规承诺 | 申请人 | 是 |
| 流程类 | N2 / N5 驳回 | 按意见修订后重走 N2→N5；`status=rejected` | 申请人 | 是（修订重提） |
| 流程类 | 超时未审批 | 系统置 `timed_out`；需重新发起 | 系统 | 否（重新申请） |
| 流程类 | 安全事件冻结 | 置 `frozen`，转回收流程并调查 | 审计员 + 运维 | 否（调查后处置） |
