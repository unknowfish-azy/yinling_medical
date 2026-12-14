# 配置中心引入架构改动成本评估报告

- 版本：V1.0
- 日期：2026-12-14
- 评估对象：yinling-medguard（银铃药守）后端服务
- 评估基线：当前 HEAD `401fa9d`，分支 `fix/face-lip-sync`
- 结论摘要：**建议引入，但限定范围、分三阶段落地**；一次性投入约 **33–51 人天（中值 ≈42 人天）**、周期约 **6 周**，长期维护 **0.5–1 人天/月**。若唯一诉求只是 D1 的档位热更新，现有管理端接口已覆盖，引入配置中心 ROI 偏低（见 §7 决策结论）。

---

## 1. 现状基线（已核实）

### 1.1 运行与部署形态

| 项 | 现状 | 证据 |
|---|---|---|
| 运行时 | Java 17 / Spring Boot 3.3.5 | `pom.xml`（第 7 行 17、第 30 行 3.3.5） |
| 配置注入 | `application.yml` + profile（dev/prod/eval），占位符 `${ENV:默认值}` | `src/main/resources/application*.yml` |
| 部署（演示） | Docker Compose 单容器 | `Dockerfile`、`docker-compose.yml` |
| 部署（生产） | 华为云 CCE K8s；`ConfigMap ylysh-config` + `Secret ylysh-secret`，`SPRING_PROFILES_ACTIVE=prod`，API 2 副本 | `deploy/huawei-cloud/00-namespace-configmap.yaml`、`01-secret.example.yaml`、`02-api-deployment.yaml` |
| 密钥 | DB/JWT/AK/SK/LLM Key 走 Secret（建议 KMS/CSI，不落 etcd 明文） | `01-secret.example.yaml` 第 9 行 |

### 1.2 配置规模盘点

| 指标 | 数值 | 说明 |
|---|---|---|
| `@Value("${...}")` | **190 处 / 54 个类** | 覆盖智能体、RAG、图谱、多模态、安全、通知等 |
| `@ConfigurationProperties` | **4 个类** | `LlmProperties`（含 4 个嵌套类，约 25 字段）、`Sag2Properties`（约 30 字段）、`KmsSecretProperties`（5 字段）、`FeishuAcceptanceProperties`（5 字段） |
| 配置文件行数 | 479 + 41 + 114 + 50 = **684 行** | `application.yml` / `-dev` / `-prod` / `-eval` |
| `${...}` 占位符 | 187 + 9 + 45 + 2 = **243 个** | 其中环境变量可覆盖项约 200+ |
| K8s ConfigMap 键 | **20 个** | LLM 开关、EDA 调参、华为云端点、日志路径等 |
| K8s Secret 键 | **7 个** | DB、JWT、AK/SK、LLM API Key |

### 1.3 配置中心依赖现状（关键结论）

- `pom.xml` **无** `spring-cloud-*`、`nacos-*`、`apollo-*`、`spring-cloud-starter-bootstrap` 依赖（第 379–685 行依赖清单已核对）。
- 代码中**无** `@RefreshScope` / `ContextRefresher` / `bus-refresh`（全仓检索 0 命中）。
- `management.endpoints.web.exposure.include` 仅 `health,info,metrics,prometheus`，**未暴露 `/actuator/refresh`**。
- 本地 Maven 仓库无 `spring-cloud-context`（仅有 `spring-cloud-dependencies-parent`、`spring-cloud-function-dependencies`），离线环境无法直接拉取。

> 因此 D1 的「改配置文件即热更新」语义当前不可用；现网用管理端接口 `POST /api/admin/knowledge/graph/config/retrieval-gray` 实现等效的原子热更（见 §7）。

### 1.4 选型基线（本报告假设）

已确认方案按 **自托管 Nacos（Nacos Config，兼容 Spring Cloud Alibaba）** 评估；华为云 CCE 场景的等价替代为 **华为云 CSE**，社区替代为 **Apollo**。

| 维度 | Nacos（基线） | Apollo | 华为云 CSE |
|---|---|---|---|
| 接入成本 | 低（starter + `spring.config.import`） | 中（需 `apollo-client` + 元数据配置） | 中（需 CSE SDK/Agent） |
| 与现有 `${ENV:default}` 兼容 | 好（可保留兜底） | 好 | 好 |
| 热刷新 | `@RefreshScope` / `ConfigListener` | `@ApolloConfigChangeListener` | SDK 监听 |
| 服务发现 | 附带（二期可选） | 无 | 附带 |
| 结论 | **推荐（POC 基线）** | 备选（已有运维体系时） | 云原生绑定备选 |

> 三者接入点、工作量与风险基本等价；下文成本按 Nacos 口径给出，选型变化不改变量级。

---

## 2. 改造点清单与接入点分布

### 2.1 接入层（必须，一次性）

| 改造点 | 内容 | 影响面 |
|---|---|---|
| C1 依赖与版本对齐 | 引入 `spring-cloud-dependencies`（2023.0.x/2023.1.x）+ `spring-cloud-starter-alibaba-nacos-config`，核对与 Boot 3.3.5 的兼容矩阵 | 全工程构建 |
| C2 bootstrap 配置 | 改为 `spring.config.import=nacos:...` 或 `bootstrap.yml`，配置 `server-addr/namespace/group/data-id` | 启动链路 |
| C3 本地开发配置 | 本地/CI 增加 Nacos（或 `spring.config.import=optional:` 降级），保留 `application.yml` 默认值兜底 | 开发/CI |
| C4 配置优先级规范 | 明确 **环境变量 > Nacos > 本地默认**，消除现有 `${ENV:default}` 与 Nacos 的优先级歧义 | 全量配置 |

### 2.2 配置分层与迁移（243 个占位符）

按「是否动态 / 是否敏感」四分：

| 分类 | 典型项 | 数量级 | 处理方式 |
|---|---|---|---|
| 动态非敏感 | `agent.llm.*`、`care.rag.*`（含图谱检索灰度）、限流/熔断阈值、日志级别、EDA 调参 | ≈60–80 | 迁入 Nacos，支持热更 |
| 静态非敏感 | `server.port`、端点地址、`spring.profiles.active`、`cache.type` | ≈80–100 | 保留本地/ConfigMap，不迁 |
| 敏感 | DB、JWT、AK/SK、LLM Key | 7（Secret） | **不迁**，保留 Secret/KMS |
| 环境相关 | 华为云端点/region、日志路径、开关类 | ≈40–60 | 保留 ConfigMap（按环境注入） |

> 真正需要「配置中心」承载的是第一类（≈60–80 项），其余保留原通道，避免过度迁移。

### 2.3 代码热更改造（核心）

`@Value` 字段本身**不支持**运行时刷新，需改造为可刷新形态：

| 改造项 | 现状 | 目标 |
|---|---|---|
| `GraphRetriever.retrievalGrayPercent/Whitelist/Exclude` | `@Value` + `volatile` 手工热更 | 改由 Nacos 监听/`@RefreshScope` 驱动，保留 D1 管理端接口 |
| `LlmProperties`（嵌套 4 类） | `@ConfigurationProperties` | 加 `@RefreshScope` 或监听器，实现档位/开关热更 |
| `Sag2Properties` | `@ConfigurationProperties` | 同上（注意 `lruMaxEntries` 等缓存类字段刷新语义） |
| 其余需动态的 `@Value` | 散落在 54 个类 | 收敛到 `@ConfigurationProperties` + 监听，按核心/非核心分批 |
| 缓存型字段 | 手工 `volatile`/`Atomic` 状态 | 明确刷新时是否重建（如检索器缓存、限流器） |

### 2.4 部署与运维改造

| 改造点 | 内容 |
|---|---|
| K8s 配置拆分 | ConfigMap 瘦身：动态项移交 Nacos，仅保留环境/静态项；Secret 不动 |
| Nacos 集群 | 生产 3 节点 + 持久化（内嵌 Derby 仅供 POC；生产建议 MySQL），跨可用区、TLS、ACL |
| 网络与安全 | 安全组放行 Nacos 端口；命名空间/环境隔离；配置变更审计 |
| CI/CD | 构建不再打包动态配置；发布流程增加「配置变更评审 + 版本回滚」 |
| 监控告警 | Nacos 可用性、配置拉取失败/延迟、变更审计、回滚演练 |

---

## 3. 成本量化（人/天）

> 估算口径：1 名熟练后端为主，测试/运维配合；含自测与文档，不含需求澄清与跨团队协调等待。

### 3.1 开发改造

| 编号 | 工作项 | 低 | 高 | 中值 |
|---|---|---|---|---|
| A1 | 依赖/版本对齐、bootstrap、本地开发环境打通、POC | 2 | 3 | 2.5 |
| A2 | 配置四分与迁移规范（243 占位符梳理、dataId 模板、默认值） | 3 | 4 | 3.5 |
| A3 | 动态刷新改造（核心 `@ConfigurationProperties`/`@RefreshScope`/监听，约 40 字段、10 类） | 4 | 6 | 5 |
| A4 | 运行时热更接口与配置中心联动（D1 接口写回/审计一致性） | 1 | 2 | 1.5 |
| A5 | 配置校验与防漂移（启动校验、schema、与 ConfigMap 冲突检查） | 2 | 3 | 2.5 |
| | **小计** | **12** | **18** | **15** |

### 3.2 测试验证

| 编号 | 工作项 | 低 | 高 | 中值 |
|---|---|---|---|---|
| B1 | 单测/集成：刷新监听、默认值兜底、断网降级、并发刷新 | 3 | 4 | 3.5 |
| B2 | 全量回归（1546 例 + 问答/RAG/图谱/EDA 关键链路） | 3 | 5 | 4 |
| B3 | 性能与稳定性（Nacos 拉取、启动耗时、长轮询连接数） | 2 | 3 | 2.5 |
| B4 | 联调与缺陷修复缓冲 | 2 | 3 | 2.5 |
| | **小计** | **10** | **15** | **12.5** |

### 3.3 部署上线

| 编号 | 工作项 | 低 | 高 | 中值 |
|---|---|---|---|---|
| C1 | Nacos 集群搭建（3 节点 + MySQL 持久化 + 网络/安全组） | 2 | 3 | 2.5 |
| C2 | K8s 改造（ConfigMap 瘦身、启动参数、命名空间权限） | 1 | 2 | 1.5 |
| C3 | 灰度/回滚方案与上线演练 | 1 | 2 | 1.5 |
| C4 | 敏感项迁移复核（保留 Secret/KMS，验证不落盘） | 1 | 2 | 1.5 |
| | **小计** | **5** | **9** | **7** |

### 3.4 运维适配（一次性）

| 编号 | 工作项 | 低 | 高 | 中值 |
|---|---|---|---|---|
| D1 | 监控告警（Nacos 可用性、拉取失败、变更审计） | 2 | 3 | 2.5 |
| D2 | 权限/命名空间/环境隔离与密钥管理流程 | 2 | 3 | 2.5 |
| D3 | 备份/容灾/版本回滚预案与运维文档 | 2 | 3 | 2.5 |
| | **小计** | **6** | **9** | **7.5** |
| D4 | 长期维护（配置评审、版本治理、清理、巡检） | 0.5/月 | 1/月 | 0.75/月 |

### 3.5 汇总

| 类别 | 低 | 高 | 中值 |
|---|---|---|---|
| 开发改造 | 12 | 18 | 15 |
| 测试验证 | 10 | 15 | 12.5 |
| 部署上线 | 5 | 9 | 7 |
| 运维适配（一次性） | 6 | 9 | 7.5 |
| **一次性合计** | **33** | **51** | **≈42** |
| 长期维护 | — | — | **0.5–1 人天/月** |

---

## 4. 风险识别与规避

| 编号 | 风险 | 类型 | 影响 | 规避方案 |
|---|---|---|---|---|
| R1 | 配置中心单点/网络分区导致启动失败或读到旧值 | 技术 | 启动失败、配置漂移 | 多节点集群 + 客户端本地快照；`optional:` 降级；启动不强依赖 |
| R2 | Spring Boot 3.3.5 与 Spring Cloud/Alibaba 版本错配 | 技术/兼容 | 启动报错、刷新失效 | 先 POC 锁定 BOM 版本；CI 加依赖收敛检查 |
| R3 | `@Value` 无法热更、缓存字段刷新语义不一致 | 技术 | 「改了没生效」 | 动态项统一收敛到 `@ConfigurationProperties` + 监听；刷新时显式重建缓存 |
| R4 | 环境变量/Nacos/本地默认优先级冲突 | 兼容 | 误覆盖、排障困难 | 发布配置优先级规范；启动打印生效来源（参考现有 `retrievalGraySource` 设计） |
| R5 | 错误配置瞬时全量生效（LLM 开关、灰度档位、限流） | 业务 | 线上事故 | 变更审批 + 分批灰度 + 审计；危险项保留开关与一键回滚 |
| R6 | 敏感信息进入配置中心 | 安全 | 泄露 | 敏感项一律保留 Secret/KMS；Nacos 仅非敏感；TLS + ACL + 审计 |
| R7 | 与现有 D1 运行时接口双写不一致 | 技术/业务 | 档位/名单状态分歧 | 明确单一事实来源：运行时接口仅临时覆盖，配置中心为版本基线；stats 暴露来源 |
| R8 | 配置项持续膨胀、环境漂移 | 长期 | 维护成本上升 | 配置台账 + 定期清理；变更走评审与版本标签 |

---

## 5. 优先级与分阶段实施路径

### 5.1 改造优先级

**P0 核心业务链路（必须动态、先迁）**
- `agent.llm.*`（LLM 开关、provider、档位、预算）
- `care.rag.*`（含 `care.rag.graph.retrieval-*` 检索灰度、`enrich-token-daily-budget`）
- 限流/熔断阈值、`spring.security` 登录守卫、JWT 相关非密钥参数

**P1 重要非核心（次批）**
- EDA 调参（`eda.worker.*`、`eda.max-*`）、评测开关
- 图谱构建/增强参数、`cache.type`、向量检索参数

**P2 可延后/保持静态**
- 端点地址、region、端口、profile、日志路径
- OCR/TTS 开关、飞书验收通知、SAG2 参数

**不迁移**：所有密钥（DB/JWT/AK/SK/LLM Key）。

### 5.2 分阶段路径（约 6 周）

| 阶段 | 周期 | 目标 | 交付物 | 退出条件 |
|---|---|---|---|---|
| 阶段 0：POC | 第 1 周 | 选型落地、版本对齐、本地 Nacos、刷新验证 | POC 报告、依赖 BOM、刷新 DEMO | 刷新在 dev 环境端到端生效，断网降级可用 |
| 阶段 1：非核心迁移 | 第 2–3 周 | 配置四分规范、P1/P2 迁移、ConfigMap 瘦身、校验 | 配置台账、迁移脚本、单测 | 非核心链路无回归，配置来源可追踪 |
| 阶段 2：核心迁移 | 第 4–5 周 | P0 动态化、D1 接口与配置中心联动、回归压测 | 热更链路、压测报告 | 核心链路热更生效，回滚 < 5 分钟 |
| 阶段 3：上线 | 第 6 周 | Nacos 生产集群、监控告警、灰度发布、文档培训 | 运维手册、演练记录 | 灰度期间无 P0 事故，监控全覆盖 |

---

## 6. 改动后架构边界与数据流

### 6.1 配置来源分层（新边界）

```
密钥/连接（不可动态）  → K8s Secret / KMS（最高优先）
环境/静态参数          → K8s ConfigMap（按环境注入）
动态非敏感配置          → Nacos（dataId + group + namespace，按环境隔离）
本地默认值              → application.yml（兜底，随镜像分发）
```

**边界原则**：配置中心只承载「非敏感 + 可动态」；密钥永不进 Nacos；服务发现是否引入（Nacos Registry / CSE）留待二期，本期只做配置面。

### 6.2 数据流

```
Nacos Server（配置版本/审计）
   │ 长轮询 / SDK 推送
   ▼
客户端 Environment / @RefreshScope Bean / ConfigListener
   │
   ├─► 业务读取（LLM 档位、RAG 灰度、限流阈值…）
   └─► stats 暴露生效来源与版本（沿用 retrievalGraySource/UpdatedAt 设计）

D1 管理端接口（临时覆盖） ──写回/记审计──► Nacos（可选，保持单一事实来源）
```

### 6.3 长期维护成本

- 固定：**0.5–1 人天/月**（配置评审、版本治理、容量/巡检、清理）。
- 容量：配置项按 60–80 动态项规模，Nacos 单集群可支撑；无需专职 DBA（内嵌/MySQL 视部署选型）。
- 治理：配置变更必须走评审与标签，保留版本快照与一键回滚。

---

## 7. 决策结论

1. **技术上可行且可控**：改造点集中在接入层与配置分层，不动业务代码主干；风险集中在版本对齐与优先级规范，可通过 POC 前置消化。
2. **成本**：一次性 **33–51 人天（中值 ≈42）**、周期 **≈6 周**；长期 **0.5–1 人天/月**。
3. **范围建议**：只迁「动态非敏感」≈60–80 项，密钥与静态项保留现有通道，避免过度迁移。
4. **替代方案对比**：
   - 若**唯一目标**是 D1 的档位热更新 → 现有管理端接口 `POST /graph/config/retrieval-gray`（已实现、已上线）已满足，**无需引入配置中心**，可节省全部投入。
   - 若目标是**全局动态配置治理**（多环境一致性、版本指针回滚、审计）——现有文档已多处假设配置中心存在（如 `docs/prompts/04` 的提示词版本切换、`docs/prompts/07` 的意图/知识版本指针）——则建议按本报告分三阶段引入。
5. **建议决策**：先执行阶段 0 POC（约 1 周），以 POC 结果确认版本兼容与降级策略，再决定是否全量铺开。

---

## 附录 A：本报告引用证据

- `pom.xml`（第 7/30 行 Java/Boot 版本；第 379–685 行依赖清单，无 spring-cloud/nacos/apollo）
- `src/main/resources/application.yml` / `-dev` / `-prod` / `-eval`（684 行、243 占位符）
- `src/main/java/com/example/ylysh/service/LlmProperties.java`、`.../rag/sag2/Sag2Properties.java`、`.../security/kms/KmsSecretProperties.java`、`.../config/FeishuAcceptanceProperties.java`
- `Dockerfile`、`docker-compose.yml`
- `deploy/huawei-cloud/00-namespace-configmap.yaml`、`01-secret.example.yaml`、`02-api-deployment.yaml`
- `src/main/java/com/example/ylysh/controller/KnowledgeGraphAdminController.java`（D1 运行时热更接口）
- `src/main/java/com/example/ylysh/service/knowledge/graph/GraphRetriever.java`（`retrievalGraySource/UpdatedAt` 来源留痕设计）
