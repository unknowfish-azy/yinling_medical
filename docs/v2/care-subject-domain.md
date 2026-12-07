# Phase 0 · CareSubject 统一主体域草图

> 目标：为「双空间」给出可落地的统一主体数据模型草图，作为后端改造的输入。
> 本文件是**设计草图**，不是定稿；落地前需与线上数据核对（见 §6 待补证）。

## 1. 为什么需要 CareSubject

- `事实`：后端唯一照护主体是 `elder`，老人端 token 的 subject 即 `elder.id`（`AuthController.java:155`、`AuthInterceptor.java:74`）。
- `事实`：家属/社区权限通过 `family_elder` + `caregiver_authorization` 表达，主体仍是 `family`/`community`，无法自然表达「照护人代理老人」。
- `事实`：前端 `GuardianSpace.vue` 直接依赖 `getElderUser()` 与 `elderId`（`:31,39,221` 等），没有主体抽象。
- `结论`：V2.0 需要一个统一主体层，把「谁在操作、操作的是哪个对象、以什么身份」解耦。

## 2. ER 草图（逻辑模型）

```
care_subject                        主体（统一抽象）
  id
  subject_type   elder | family | community | guardian | device
  display_name
  avatar
  status
  created_at / updated_at
       │
       ├── elder_profile       subject_id → elder.id（1:1，兼容现有 elder 表）
       ├── family_profile      subject_id → family_user.id
       ├── community_profile   subject_id → community_user.id
       └── guardian_profile    subject_id → guardian_account.id（新增，可选）

care_relationship                   主体间关系（替代/扩展 family_elder）
  id
  from_subject_id
  to_subject_id
  relation_type   bind | guardianship | care_team | device_owner
  role            viewer | caregiver | owner
  status
  source          elder_app | family_app | community | admin

care_subject_grant                  数据域授权（对齐 caregiver_authorization）
  subject_id
  grantee_subject_id
  domain          medication | record | location | photo | health | risk
  action          read | write
  valid_from / valid_to

care_subject_mode                   服务端守护模式（替代 localStorage careModes）
  subject_id
  mode_key
  mode_value
  updated_by_subject_id
  updated_at

care_subject_device                 设备绑定
  subject_id
  device_sn
  platform
  status
  last_seen_at
```

- `care_relationship` 是 `family_elder` 的泛化，但不破坏原表；过渡期双写。
- `care_subject_grant` 与 `caregiver_authorization` 字段语义对齐，降低迁移成本。

## 3. 与现有表的映射

| 新模型 | 现有表 | 映射方式 |
| --- | --- | --- |
| `care_subject(subject_type=elder)` | `elder` | `elder.id = subject_id`，1:1 只读视图 |
| `care_subject(subject_type=family)` | `family_user` | 同上 |
| `care_subject(subject_type=community)` | `community_user` | 同上 |
| `care_relationship` | `family_elder` | 过渡期由 `family_elder` 同步生成 |
| `care_subject_grant` | `caregiver_authorization` | 字段映射，过渡期双写 |
| `care_subject_mode` | 无（localStorage `guardian-care-mode:*`） | 全新 |
| `care_subject_device` | `device`（IotController 用） | 视设备表结构再定 |

## 4. 兼容性策略（关键）

1. **不 drop、不改语义**：现有 `elder`/`family_user`/`community_user` 表保持不变，CareSubject 先作为**只读视图 + 新写入**的双轨层。
2. **主体解析兼容**：现有老人端 token 解析后，主体层应把 `subjectId = elder.id`、`subjectType = elder`；家属端同理。
3. **授权兼容**：`AuthorizationService.canAccess` 增加主体层入口，但保留旧 `familyAllowed`/`communityAllowed` 直到新授权表验证完成。
4. **模式兼容**：`careModes.js` 保留 localStorage 读取作为兜底，服务端配置优先；key 不变。
5. **接口兼容**：现有 `/api/elder/**`、`/api/record/pending` 路径不变，服务端内部改走主体解析。
6. **迁移版本**：新增 `V41+`，禁止修改 V1–V40。

## 5. 分阶段落地建议

| 阶段 | 内容 | 风险 |
| --- | --- | --- |
| P0 | 仅设计，不改库 | 低 |
| P1 | 前端主体抽象层（不改后端） | 低，可独立灰度 |
| P2 | 后端 `care_subject` 视图 + 模式接口（双写） | 中，需数据校验 |
| P3 | 关系/授权迁移，旧字段逐步下线 | 高，需回滚演练 |

## 6. 待补证

- `elder` 表主键类型与 `family_user`/`community_user` 是否一致（Long）。
- `device` 表结构是否已有 `subject` 概念。
- `caregiver_authorization` 的 `grantee_type` 是否已支持非 `family`。
- 线上各表数据量，决定双写/迁移窗口。
- 是否需要 `guardian` 独立账号体系，还是复用 `family_user` + 新关系类型。
