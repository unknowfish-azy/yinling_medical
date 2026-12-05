# KMS 资源开通申请单

> 模板版本：2026-12-05  
> 适用项目：银铃药守（yinling-medguard）  
> 关联文档：[KMS 接入设计](kms-integration-design-2026-12-05.md)、[P0 差距矩阵](../p0-baseline/P0-GAP-MATRIX.md)  
> **安全要求：本申请单任何位置不得填写密钥明文、AccessKey Secret、数据库密码。密钥值只在 KMS 控制台录入。**

## 一、申请信息

| 字段 | 填写内容 |
| --- | --- |
| 申请单编号 | KMS-2026-____ |
| 申请日期 | 2026-____-____ |
| 申请人 | |
| 所属团队 | |
| 联系方式 | |
| 申请类型 | ☐ 新开通　☐ 扩容　☐ 权限变更　☐ 轮换　☐ 撤销 |
| 期望完成时间 | 2026-____-____ |
| 变更窗口 | 2026-____-____ __:__ ～ __:__ |
| 关联变更单 | |

## 二、资源需求

| 项目 | 申请值 | 说明 |
| --- | --- | --- |
| 云厂商 | 阿里云 | 生产 ECS 所在云 |
| 地域 | `cn-<region>` | 必须与生产 ECS 同地域 |
| 产品 | 密钥管理服务 KMS / 凭据管家 Secrets Manager | 推荐 Secrets Manager |
| 实例/规格 | 按量或包年包月：______ | 3 个凭据、预计 20 QPS |
| 凭据数量 | 3 | JWT、数据库、LLM Key |
| 网络访问 | VPC 私网 Endpoint | 禁止公网访问 |
| 可用性 | 同地域多可用区 | 按云产品默认 |
| 审计 | ActionTrail + SLS | 保留 ≥180 天 |
| 标签 | `project=yinling`、`env=prod`、`owner=backend` | 便于计费与审计 |

## 三、凭据清单

| 序号 | 凭据名称 | 用途 | 消费方 | 初始值来源 | 轮换周期 | 负责人 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | `yinling/prod/jwt-secret` | JWT 签名 | `yinling-api` | 安全随机生成，控制台录入 | 90 天 | BE |
| 2 | `yinling/prod/db-password` | 数据库连接 | `yinling-api` | DBA 生成，控制台录入 | 90 天 | OPS |
| 3 | `yinling/prod/agent-llm-api-key` | 大模型调用 | `yinling-api` | 供应商签发，控制台录入 | 90 天 | BE |

填写规则：

- 名称必须使用 `yinling/<env>/<purpose>` 格式；
- 不允许把测试凭据与生产凭据放在同一路径；
- 每个凭据必须有唯一负责人和消费方；
- 轮换周期不得超过 90 天，数据库与 JWT 需支持双版本过渡。

## 四、RAM 角色与权限

### 4.1 角色

| 字段 | 申请值 |
| --- | --- |
| RAM 角色名称 | `yinling-prod-kms-reader` |
| 信任实体 | ECS 实例 RAM 角色（实例 ID：`i-________________`） |
| 允许的操作 | `kms:GetSecretValue` |
| 禁止的操作 | `ListSecrets`、`CreateSecret`、`PutSecretValue`、`DeleteSecret`、`ScheduleKeyDeletion`、`CreateKey` |
| 资源范围 | 仅下列三个凭据 ARN |
| 有效期 | 长期，按季度复核 |

### 4.2 最小权限策略

```json
{
  "Version": "1",
  "Statement": [
    {
      "Effect": "Allow",
      "Action": [
        "kms:GetSecretValue"
      ],
      "Resource": [
        "acs:kms:cn-<region>:<account-id>:secret/yinling/prod/jwt-secret",
        "acs:kms:cn-<region>:<account-id>:secret/yinling/prod/db-password",
        "acs:kms:cn-<region>:<account-id>:secret/yinling/prod/agent-llm-api-key"
      ]
    }
  ]
}
```

要求：

- 不使用 `*` 资源通配；
- 不授予 `kms:*`；
- 不允许角色被其他 ECS 实例复用；
- 角色与实例绑定关系需在开通交付物中记录。

## 五、网络与访问

| 项目 | 要求 |
| --- | --- |
| 访问方式 | VPC 私网 Endpoint，走内网 DNS |
| Endpoint | `kms-vpc.cn-<region>.aliyuncs.com`（以云厂商实际为准） |
| 端口 | 443 |
| 公网 | 禁止 |
| 安全组 | 仅允许 `yinling-api` 所在安全组访问 Endpoint |
| 凭证 | 仅使用实例 RAM 角色，不创建长期 AccessKey |
| 备用通道 | KMS Gateway 内网地址：`https://________________` |

## 六、审计与监控

| 项目 | 要求 |
| --- | --- |
| 调用审计 | ActionTrail 记录 `GetSecretValue`，保留 ≥180 天 |
| 访问日志 | SLS 记录调用者、凭据名、结果、时间；不记录密钥值 |
| 告警 | 5 分钟内失败次数 >5、未授权访问、异常地域调用 |
| 通知 | 安全群 + 运维值班 |
| 复核 | 每季度复核角色、凭据、调用方 |

## 七、安全与合规约束

1. 申请单、聊天记录、工单中不得出现密钥明文。
2. 禁止将密钥写入镜像、Git、前端代码、日志、异常堆栈。
3. 生产容器环境变量中不得长期保留 `JWT_SECRET/DB_PASSWORD/AGENT_LLM_API_KEY`。
4. 轮换必须先新增版本、再切换、最后禁用旧版本。
5. 离职/转岗/项目结束时，24 小时内回收角色与凭据权限。
6. 发生疑似泄露时，立即禁用旧版本并启动应急轮换，不受 90 天周期限制。

## 八、验收标准

| 编号 | 验收项 | 通过标准 | 验证方式 |
| --- | --- | --- | --- |
| A-01 | 角色可用 | ECS 内可读取 3 个凭据 | 实例内调用 KMS API |
| A-02 | 最小权限 | 只能 `GetSecretValue`，不能 List/Create/Delete | RAM 策略模拟或实际调用拒绝 |
| A-03 | 无明文 | `docker inspect` 不含三类密钥 | 环境变量扫描 |
| A-04 | 应用可用 | `/actuator/health` UP，登录/DB/LLM 正常 | 生产冒烟 |
| A-05 | 审计 | ActionTrail/SLS 可查到调用记录 | 日志检索 |
| A-06 | 轮换 | 完成一次 JWT/DB/LLM 轮换演练 | 轮换记录 |
| A-07 | 回滚 | 关闭 KMS 开关后可恢复旧注入方式 | 回滚演练 |
| A-08 | 无公网 | Endpoint 不允许公网访问 | 网络探测 |

## 九、成本估算

| 项目 | 预估 | 备注 |
| --- | --- | --- |
| 凭据数量 | 3 | |
| 月调用量 | ______ 万次 | 按 20 QPS 峰值估算 |
| 月费用 | ¥______ | 以云厂商账单为准 |
| 预算归属 | | |
| 是否需财务审批 | ☐ 是　☐ 否 | |

## 十、审批

| 角色 | 姓名 | 意见 | 签字/日期 |
| --- | --- | --- | --- |
| 申请人 | | | |
| 后端负责人 | | | |
| 安全负责人 | | | |
| 运维负责人 | | | |
| 云账号管理员 | | | |
| 财务/预算负责人 | | | |

审批规则：

- 安全负责人必须确认最小权限与审计方案；
- 云账号管理员确认地域、VPC、角色绑定；
- 任一审批拒绝，申请退回并记录原因；
- 默认审批 SLA：1 个工作日；开通 SLA：2 个工作日。

## 十一、开通后交付物

云管理员开通后回填：

| 交付物 | 内容 |
| --- | --- |
| 凭据 ARN | 3 个完整 ARN |
| RAM 角色 ARN | `acs:ram::<account-id>:role/yinling-prod-kms-reader` |
| Endpoint | VPC 私网地址 |
| 审计位置 | ActionTrail/SLS 项目与日志库 |
| 绑定实例 | ECS 实例 ID |
| 验收记录 | A-01～A-08 结果 |
| 轮换责任人 | |

**交付物中不得包含密钥值。** 密钥值由负责人在 KMS 控制台录入或轮换。

## 十二、撤销与回滚

| 场景 | 操作 |
| --- | --- |
| 项目暂停 | 禁用 RAM 角色，保留凭据 7 天 |
| 密钥泄露 | 立即禁用旧版本，创建新版本，滚动重启 |
| 误开通 | 解绑实例角色，删除凭据前确认无调用方 |
| 应用故障 | 关闭 `security.kms.enabled`，临时恢复受控 `.env`，24 小时内重新切换 |
| 完全撤销 | 删除角色与凭据，更新 Release Manifest 与 P0 状态矩阵 |

撤销后必须更新：

- `docs/p0-baseline/RELEASE_MANIFEST.md`
- `docs/p0-baseline/FEATURE-STATUS.md`
- `docs/p0-baseline/S0-S1-EXECUTION-REPORT.md`

## 十三、附件

- [ ] KMS 接入设计文档
- [ ] 生产 ECS 实例清单
- [ ] 数据库账号与 Flyway 账号说明
- [ ] 密钥轮换演练方案
- [ ] 变更单
- [ ] 安全评审意见