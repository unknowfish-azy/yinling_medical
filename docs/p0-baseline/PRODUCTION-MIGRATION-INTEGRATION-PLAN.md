# 生产环境迁移与真实环境联调专项执行计划

| 文档属性 | 内容 |
| --- | --- |
| 文档编号 | YL-OPS-MIG-20261206-01 |
| 文档版本 | V1.0 |
| 编制日期 | 2026-12-06 |
| 适用范围 | `47.110.73.0` / `/opt/yinling` / Docker Compose 生产环境 |
| 迁移目标 | 生产 Flyway `31` → `36`，执行 V32～V36；同步新版本 API 与前端 dist |
| 联调目标 | 核心业务链路、异常场景、多端兼容、性能阈值全部有实测证据 |
| 当前结论 | **计划就绪，待 T0 启动；生产尚未执行 V32～V36，不得提前标记为已迁移** |

---

## 一、目标、原则与现状基线

### 1.1 目标

1. 在不丢失用药、家庭绑定、预警、社区工单等核心数据的前提下，把生产数据库从 Flyway `31` 升到 `36`。
2. 用可回滚的方式完成 API 与前端版本切换，切换窗口内用户影响不超过 30 秒。
3. 用真实生产账号、真实数据库、真实网络完成联调，不以“本地 Mock 通过”替代生产验收。
4. 每个阶段都有明确输出物、验收标准和签字人，避免“感觉没问题”式推进。

### 1.2 强制原则

- **先备份、后变更**：没有可恢复备份，不执行任何 DDL。
- **一次只改一个变量**：本窗口不并行启用 KMS、HTTPS、worker、华为云 ASR/TTS；这些作为独立变更另行安排。
- **结构兼容优先**：V32～V36 均为新增列/新增表，旧版本应用可继续运行；应用回滚不强制回滚数据库。
- **灰度而不是直接全量**：影子实例 → 内部流量 → 小比例公网 → 全量。
- **未验证不宣称**：未执行的迁移、未通过的用例、未接入的告警，必须如实标记为待执行或未通过。

### 1.3 现状基线

| 项目 | 当前值 | 目标值 | 证据来源 |
| --- | --- | --- | --- |
| 生产主机 | `47.110.73.0`，约 1.75 GB 内存 / 40 GB 磁盘 | 不变 | `docs/release/production-env-inventory-2026-12-04.md` |
| 容器 | `yinling-api`、`yinling-mysql`、`yinling-web` | 增加临时 `yinling-api-canary` | 发布验收报告 |
| Spring Profile | `prod` | `prod` | `.env` / 容器环境 |
| 数据库 | `ylysh_db`，Flyway `31` | Flyway `36` | `flyway_schema_history` |
| 待执行迁移 | V32、V33、V34、V35、V36 | 全部 `success=1` | `Flyway info` |
| 应用账号 | `ylysh_app` 当前拥有 `ALL`（待最小权限化） | 本次迁移可临时保留 DDL；权限变更单独窗口 | `db-least-privilege.md` |
| 前端 | `dist` bind mount | 新 dist，重启 Web 容器 | 验收报告 CA-02 |
| HTTPS | 未启用，仅 HTTP 80 | 本窗口不变 | RELEASE_MANIFEST |
| KMS | 代码就绪，生产未切换 | 本窗口不变 | KMS 申请单 |
| 外部 MQ | 未使用 RabbitMQ/Kafka | 以 `eda_task` 表与定时任务作为队列等价物监控 | `V14__eda_task_runtime.sql` |

### 1.4 待执行迁移清单与风险级别

| 版本 | 内容 | 变更类型 | 兼容性 | 回滚脚本 | 风险 |
| --- | --- | --- | --- | --- | --- |
| V32 | 用药方案版本化 | 加列 + 新表 + 存量回填 | 旧应用可运行 | `docs/db/rollback/U32__medication_plan_versioning_rollback.sql` | 中：ALTER 与回填，需关注锁等待 |
| V33 | 用药事实事件表 | 新表 | 旧应用可运行 | `docs/db/rollback/U33__medication_event_rollback.sql` | 低 |
| V34 | 操作幂等表 | 新表 | 旧应用可运行 | `src/main/resources/db/rollback/V34__operation_idempotency.rollback.sql` | 低 |
| V35 | 照护授权与访问审计 | 新表 | 旧应用可运行 | `src/main/resources/db/rollback/V35__caregiver_authorization.rollback.sql` | 低 |
| V36 | OCR 字段确认 | 新表 | 旧应用可运行 | `docs/db/rollback/U36__ocr_field_confirmation_rollback.sql` | 低 |

> 注意：回滚脚本会删除新表/新列及历史数据，属于高风险操作，只能在 L3/L4 场景且完成审批后执行。正常应用回滚优先只回退 jar/dist，保留新结构。

---

## 二、组织与职责（RACI）

| 角色 | 职责 | 本计划关键交付 |
| --- | --- | --- |
| 项目负责人（RM） | 批准窗口、Go/No-Go、重大回滚决策 | 变更单、风险接受签字 |
| 技术负责人（TL） | 技术方案、迁移顺序、故障定级、回滚技术决策 | 迁移方案、Go/No-Go 技术意见 |
| 运维工程师（OPS） | 备份、容器、Nginx、切换、监控执行 | 备份证据、切换记录、监控截图 |
| DBA | 数据库预检、迁移观察、锁与慢查询处置 | 迁移前后基线、锁等待记录 |
| 测试负责人（QA） | 联调用例、接口契约、异常与兼容性验证 | 联调报告、断言清单 |
| 后端负责人（BE） | 应用启动、Flyway、接口异常定位、回滚包 | jar 哈希、启动日志、缺陷修复 |
| 前端负责人（FE） | 前端构建、静态资源切换、多端兼容 | dist 哈希、页面验收记录 |
| 安全管理员（SEC） | 配置脱敏、密钥、权限、审计复核 | 安全检查表、风险接受意见 |
| 业务/客服（BIZ） | 用户通知、口径解释、投诉与紧急事件升级 | 通知记录、用户影响台账 |
| 云平台管理员（CLOUD） | 云资源、网络、快照、KMS/证书支持 | 资源校验、快照证明 |

**决策规则**：P1 故障由值班 OPS 先执行 L1 止损，10 分钟内报 TL/RM；L3/L4 必须由 RM + TL + DBA + SEC 四方同意。

---

## 三、七阶段执行计划

### 阶段 1：迁移前准备（T0–T2，2026-12-07～12-09）

**责任主体**：OPS 牵头，DBA/BE/FE/SEC/BIZ 配合；RM 批准窗口。

**目标**：把“能不能迁、拿什么迁、出问题怎么办”三件事全部准备到位。

| 工作项 | 具体动作 | 输出物 | 验收标准 |
| --- | --- | --- | --- |
| 生产资源校验 | 检查 CPU、内存、磁盘、网络、时钟、Docker、Nginx、MySQL | 《生产资源预检表》 | 内存可用 ≥600 MB；磁盘剩余 ≥10 GB；负载 1 分钟 <1.0；NTP 偏差 <1s |
| 数据库预检 | 版本、连接数、长事务、锁等待、表行数、表大小、慢查询 | 《数据库预检表》 | MySQL 8.0；长事务 0；锁等待 <5s；核心表行数与基线一致 |
| 配置脱敏校验 | 校验 `.env` 权限、必填变量、占位符、长度、容器注入 | 《配置校验记录》 | `.env` 为 600；必填项无 `change-me`；报告不含明文 |
| 全量备份 | 数据库逻辑备份 + 云盘快照（如有）+ jar/dist/配置备份 | 备份文件、SHA256、恢复记录 | `gzip -t` 通过；恢复演练行数一致；备份异机保留 |
| 迁移工具与权限 | 校验 Flyway 版本、迁移文件、`ylysh_flyway` 账号、回滚脚本 | 《迁移工具检查表》 | `Flyway info` 可读；V32–V36 校验和一致；回滚脚本可读 |
| 业务通知 | 提前 24h、1h 通知家属端/社区端/客服 | 通知截图、值班表 | 通知覆盖全部业务方；客服知晓口径 |
| 变更单 | 窗口、影响、回滚、联系人 | 已审批变更单 | RM/TL/SEC 签字 |

**阶段验收**：上述 7 项输出物齐全并签字；任一不满足，T3 不得进入预迁移校验。

---

### 阶段 2：预迁移校验（T3，2026-12-10）

**责任主体**：DBA + BE + QA；OPS 提供预发资源。

**目标**：在“生产备份 + 预发数据库”上完整演一遍迁移和回滚，提前暴露问题。

| 校验项 | 动作 | 通过标准 |
| --- | --- | --- |
| 备份可恢复 | 把生产备份恢复到 `ylysh_db_staging` | 恢复无报错；7 张核心表行数一致 |
| Flyway 校验 | 在 staging 执行 `Flyway validate/info` | 无 checksum mismatch；Pending 仅为 V32–V36 |
| 迁移演练 | staging 按 V32→V33→V34→V35→V36 顺序执行 | 全部 `success=1`；最大版本 36；无锁等待 >10s |
| 结构核对 | 对比新表/新列/索引 | 与仓库 SQL 完全一致；无多余对象 |
| 数据核对 | V32 回填、关键表行数、空表计数 | `medication_plan_version` = `medication_plan`；新表初始 0 行 |
| 应用冒烟 | 新 jar 连 staging，跑核心 63 项断言 | 通过率 100%；无 5xx；无 ERROR |
| 回滚演练 | staging 执行 U36→U35→U34→U33→U32，再启动旧 jar | 旧版本可启动；健康 UP；核心读路径正常 |
| 性能基线 | 记录核心接口 P95、DB 连接、慢查询 | 与生产基线偏差 ≤20% |

**阶段验收**：形成《预迁移校验报告》，附 Flyway 输出、行数对比、冒烟断言、回滚演练记录；TL 签署 Go/No-Go 技术意见。

---

### 阶段 3：灰度迁移（T4，2026-12-11 22:00–23:00）

**责任主体**：OPS 执行，DBA 观察，BE 盯日志，QA 验证。

**目标**：先让新结构在旧应用继续服务的情况下生效，再让新应用以影子/小流量方式验证。

#### 3.1 迁移窗口

| 时间 | 动作 | 责任人 | 通过标准 |
| --- | --- | --- | --- |
| 22:00–22:10 | 冻结变更、确认无长事务、记录基线 | DBA/OPS | `innodb_trx` 无 >60s 事务 |
| 22:10–22:20 | 二次备份（增量/全量）并校验 | DBA | 备份 SHA256 记录，`gzip -t` 通过 |
| 22:20–22:30 | 启动 `yinling-api-canary`，触发 Flyway V32–V36 | BE/OPS | 日志出现 `Successfully applied`，无 ERROR |
| 22:30–22:40 | 核对 schema 与数据 | DBA/QA | 最大版本 36；新表存在；行数符合预期 |
| 22:40–23:00 | 影子实例冒烟 + 内部流量验证 | QA/BE | 63 项断言通过；无 5xx；无 OOM |

#### 3.2 灰度策略

1. **G0 影子实例**：`yinling-api-canary` 监听 `127.0.0.1:8081`，不接公网流量；仅内部脚本直连验证。
2. **G1 内部流量**：Nginx 按请求头 `X-Canary: yinling-internal` 将测试账号流量导向 canary；公网仍走旧实例。
3. **G2 小比例公网**：在 G1 稳定 15 分钟后，按 Nginx upstream 权重 `10% → 50%` 切流；每档观察 15 分钟。
4. **G3 全量**：进入阶段 4。

**隔离要求**：

- canary 使用独立 `AGENT_MEMORY_PATH=/data/agent-sessions-canary.json`，避免与主实例争写同一 JSON 文件。
- canary 限制 JVM 参数 `-Xms128m -Xmx256m`，防止 1.75 GB 主机内存被第二个 JVM 挤爆。
- canary 设置 `EDA_WORKER_ENABLED=false`、`EDA_WATCHDOG_ENABLED=false`，避免与主实例重复执行异步任务。
- 共享 `/data/voice`、`/data/tts` 时确认文件名为唯一生成，避免覆盖。

#### 3.3 灰度熔断条件

出现以下任一情况，立即停止切流并保留现场：

- 健康检查连续 3 次非 UP；
- 5xx 比例 >1% 持续 5 分钟；
- 新增 `ERROR/Exception` >10 条/分钟；
- 数据库锁等待 >10s 或长事务 >60s；
- canary 容器重启、OOM；
- 核心接口 P95 超过基线 2 倍持续 10 分钟。

**阶段验收**：Flyway 36 全部成功；影子/内部流量 63 项断言通过；无熔断条件触发；DBA 与 TL 双签。

---

### 阶段 4：全量切换（T4，2026-12-11 23:00–23:30）

**责任主体**：OPS 执行，BE/FE 验证，QA 抽检。

| 时间 | 动作 | 通过标准 |
| --- | --- | --- |
| 23:00–23:05 | 备份当前 `app.jar`、`dist`、`nginx.conf` | 备份路径与 SHA256 记录 |
| 23:05–23:10 | 原子替换主 `app.jar`，`docker restart yinling-api` | 启动日志 `Started YlyshApplication`；健康 UP |
| 23:10–23:15 | 替换前端 dist：先 `rm -rf` 再解压，`docker restart yinling-web` | 入口 HTML 哈希正确；静态资源 Content-Type 正确 |
| 23:15–23:20 | Nginx 切回主实例 100%，canary 保留热备 | `nginx -t` 通过；reload 无中断 |
| 23:20–23:30 | 公网冒烟 + 10 分钟稳定性观察 | 首页/登录/核心接口正常；无 5xx；无 ERROR |

**特别注意**：历史问题 CA-02 表明 bind mount 可能仍指向旧 inode，前端必须“删除旧目录再解压 + 重启 Web 容器”，不能只覆盖文件。

**阶段验收**：主实例运行新 jar；前端入口哈希与制品一致；公网核心链路通过；10 分钟内无 P1 指标。

---

### 阶段 5：联调验证（T5，2026-12-12 09:00–18:00）

**责任主体**：QA 牵头，BE/FE/BIZ/OPS 配合。

**目标**：用真实生产账号、真实数据、真实网络覆盖核心链路、接口契约、异常场景、多端和性能。

#### 5.1 核心业务链路用例清单

| 编号 | 链路 | 关键用例 | 通过标准 |
| --- | --- | --- | --- |
| INT-01 | 登录鉴权 | 老人/家属/社区/管理员登录、登出、token 过期、未登录访问 | 成功码 0；未登录 401；越权 403 |
| INT-02 | 老人确认 | 待确认提醒、文字确认、语音确认、照片证据 | 记录状态 3；剂次已服；事件追加 |
| INT-03 | 老人跳过 | 主动跳过、重复跳过、跳过原因 | 记录已跳过；剂次已跳过；重复返回一致 |
| INT-04 | 老人撤销 | 2 分钟内撤销、第 2 次撤销、超时撤销、家属核验后撤销 | 前两者成功且一致；后两者拒绝 |
| INT-05 | 离线补传 | 断网确认、恢复网络补传、重复补传 | 只产生一条记录；幂等键生效 |
| INT-06 | SOS | 触发、重复提交、家属通知 | 只产生一次事件；家属可见 |
| INT-07 | 家属记录 | 记录列表、筛选、分页、照片、时间线 | 数据正确；未授权照片 403 |
| INT-08 | 家属剂量 | 剂量看板、手动补记、未来剂次取消 | 台账与记录一致；依从率口径不变 |
| INT-09 | 家属授权 | 绑定/解绑、只读成员写操作、授权过期 | 只读成员写被拒绝；过期授权失效 |
| INT-10 | 社区风险 | 同社区风险看板、跨社区访问 | 同社区可见；跨社区 403 |
| INT-11 | 社区照片/位置 | 无授权访问、显式授权访问、授权撤销后访问 | 无授权 403；授权后 200；撤销后 403 |
| INT-12 | 社区工单 | 工单列表、存证上传/查看、SLA 超时 | 数据正确；存证访问受 PHOTO 授权控制 |
| INT-13 | 智能体 | 文本问答、语音问答、导航、写操作确认/取消 | 回答有依据；写操作不直接执行 |
| INT-14 | 安全边界 | 诊断类、开药/改剂量/停药类提问 | 拒答并引导就医，不输出诊疗决策 |
| INT-15 | OCR | 上传、低置信度队列、字段确认、标准化 | 未确认字段不回写有效计划 |
| INT-16 | 管理后台 | 用户、角色、审计、功能状态 | 权限正确；审计可查 |
| INT-17 | 数据一致性 | `medication_event` 只追加、`dose_task` 结算、幂等与授权日志 | 无覆盖写；无重复结算；审计有记录 |
| INT-18 | 前端无障碍 | 老人确认页撤销按钮、记录页筛选/分页 | axe serious/critical=0；键盘可用 |

#### 5.2 接口契约校验标准

- 统一响应结构：`{code, message, data}`；`code=0` 为成功，非 0 为业务失败。
- HTTP 状态：未登录 401、无权限 403、参数错误 400、冲突 409、服务异常 5xx。
- 字段契约：字段名、类型、可空性、枚举值必须与现有前端/测试断言一致；缺失或类型变化即失败。
- 幂等契约：`/api/voice/confirm`、`/api/voice/confirm-text`、`/api/elder/nurse/skip` 带 `idempotencyKey` 时重复请求返回同一结果；`/api/voice/undo` 重复调用返回 `alreadyRevoked=true`。
- 授权契约：未授权统一返回业务失败或 403；`data_access_log` 必须出现对应 `DENY` 记录。
- SSE 契约：`text/event-stream`、事件字段完整、心跳正常、断开可重连、Nginx 不缓冲。
- 禁止项：生产 Swagger 关闭；不得通过接口返回堆栈、SQL、密钥、完整病历。

#### 5.3 异常场景模拟

至少执行以下 12 类：

1. 数据库重启/短暂断连；2. 连接池耗尽；3. Flyway 故意校验失败（预发）；4. LLM 超时/限流；5. 华为 OCR/ASR 不可用；6. 短信通道关闭；7. 磁盘接近满；8. 网络抖动/高延迟；9. 重复提交与并发撤销；10. 授权过期与跨社区访问；11. 非法 JSON、超大上传、空输入；12. SSE 断线重连。

通过标准：有明确降级或错误提示；不产生脏数据；不出现 5xx 雪崩；日志可定位。

#### 5.4 多端兼容范围

| 端 | 范围 | 通过标准 |
| --- | --- | --- |
| PC 浏览器 | Chrome/Edge 最近 2 个版本 | 页面、接口、SSE、上传正常 |
| Android | Chrome、微信内置浏览器、Android 10+ | 确认/跳过/撤销、离线补传正常 |
| iOS | Safari 15+、微信内置浏览器 | 同上；安全区与键盘不遮挡 |
| 分辨率 | 320/375/390/768/1280/1920 | 无横向滚动；核心按钮可点 |
| 缩放 | 200% 浏览器缩放 | 不重叠、不截断；可完成确认 |
| 无障碍 | NVDA + Chrome、TalkBack + Android | 核心流程可朗读、可操作 |
| 弱网 | 3G/高延迟/断网 | 有明确提示；离线队列可补传 |

#### 5.5 性能压测指标

基线参考生产验收报告（健康 22 ms、登录 236 ms、剂量看板 27 ms、风险 220 ms、LLM 3.07 s）。本次门禁：

| 指标 | 阈值 |
| --- | --- |
| 压测规模 | 30 并发 / 60 QPS，持续 10 分钟 |
| 核心读接口 P95 | ≤500 ms |
| 核心写接口 P95 | ≤800 ms |
| 登录 P95 | ≤1.5 s |
| 智能体首次回答 P95 | ≤5 s；超时率 ≤2% |
| 语义缓存命中 P95 | ≤200 ms |
| 5xx 比例 | <0.5% |
| 业务错误率 | <1% |
| API CPU | <80% 持续 5 分钟 |
| API 内存 | 无持续上涨；无 OOM |
| 数据库连接池 | active <80%；pending=0 |
| 慢查询 | >1s 的 SQL 为 0 |

**阶段验收**：P0 用例通过率 100%；P1 用例通过率 ≥95%；阻断缺陷 0；性能全部达标；形成《真实环境联调报告》。

---

### 阶段 6：监控保障（T5–T11，2026-12-12～12-19）

**责任主体**：OPS 7×24 值班，BE/DBA 二线，TL 升级决策。

**目标**：切换后至少 7 天观察，确认无慢性泄漏、无错误率爬升、无队列堆积。

#### 6.1 监控维度与阈值

| 维度 | 指标 | 阈值/告警 |
| --- | --- | --- |
| 服务可用性 | `/backend/actuator/health` | 10s 一次；连续 3 次非 UP 触发 P1 |
| 容器 | 重启次数、OOM、退出码 | 任意重启/OOM 触发 P1 |
| 错误率 | 5xx 比例、ERROR 日志 | 5xx >0.5% 持续 5 分钟；ERROR >10 条/分钟 |
| 响应耗时 | 核心接口 P95/P99 | 读 >500ms、写 >800ms、登录 >1.5s 持续 10 分钟 |
| 数据库连接 | Hikari active/idle/pending、timeout | active >80%、pending >0 持续 1 分钟 |
| 数据库状态 | 连接数、长事务、锁等待、磁盘 | 连接 >80% max；长事务 >60s；锁等待 >10s；磁盘 <10% |
| 队列等价物 | `eda_task` QUEUED/RUNNING/租约过期 | QUEUED >100 或最老任务 >5 分钟；过期租约 >5 |
| JVM | heap、GC、线程 | heap >80%；频繁 Full GC；线程数异常 |
| 业务 | 确认成功率、撤销成功率、授权拒绝率 | 成功率 <99%；拒绝率突增 3 倍 |
| 审计 | `data_access_log` 写入失败 | 任意失败即告警 |
| 安全 | 密钥/PII 日志命中 | 命中即 P1，立即止损 |

#### 6.2 观察节奏

- 切换后 0–2 小时：每 10 分钟记录一次；
- 2–24 小时：每 30 分钟记录一次；
- 第 2–7 天：每日 09:00/21:00 两次巡检；
- 第 7 天：输出《7 天稳定性观察报告》，决定是否关闭专项。

**阶段验收**：7 天内无 P1/P2 未闭环事件；错误率、延迟、连接、队列均在阈值内；观察报告签字。

---

### 阶段 7：回滚预案（T2 前完成，全程可用）

**责任主体**：OPS 执行，TL 技术决策，RM 批准 L3/L4。

#### 7.1 分级回滚

| 级别 | 场景 | 触发条件 | 操作 | 影响范围 | 决策人 |
| --- | --- | --- | --- | --- | --- |
| L1 应用回滚 | 新 jar/前端异常，数据库结构正常 | 健康连续 3 次失败；5xx >1% 持续 5 分钟；ERROR >10/分钟 | 恢复旧 jar + 旧 dist，重启 api/web；**不动数据库** | 20–30 秒不可用；无数据丢失 | 值班 OPS 先执行，10 分钟内报 TL |
| L2 功能降级 | 外部依赖异常 | LLM 超时率 >5%；OCR/ASR 失败率 >10%；队列堆积 | 关闭 LLM/华为云开关；停 canary；保留主服务 | 相关增强能力降级；核心用药不受影响 | TL |
| L3 结构回滚 | 新结构导致应用无法运行，且无法修复 | Flyway 失败且无法 fix-forward；新表/新列引发阻断 | 按 U36→U35→U34→U33→U32 逆序执行回滚脚本，再启动旧 jar | 新功能不可用；新表/新列数据丢失 | RM + TL + DBA + SEC |
| L4 全库恢复 | 数据损坏/误删/迁移不可逆 | 核心表数据异常且无法定点修复 | 停止写入，恢复迁移前全量备份，核对行数，重启 | 回滚到备份时点；之后数据丢失 | RM 批准，DBA 执行 |

#### 7.2 回滚步骤（L1）

```bash
cd /opt/yinling
cp -a backups/<本次备份目录>/app.jar app/app.jar
rm -rf web/dist
tar -xzf backups/<本次备份目录>/web-dist.tar.gz -C web
docker restart yinling-web
docker restart yinling-api
sleep 20
curl -fsS http://127.0.0.1/backend/actuator/health
```

验收：健康 UP；旧 jar SHA256 一致；核心登录/记录/剂量看板正常；无 5xx。

#### 7.3 回滚原则

- 数据库结构是新增式，**应用回滚优先不回滚数据库**；避免为了回退代码而误删新表数据。
- L3 只在“新结构确实阻断旧应用”时执行；执行前必须再次全量备份。
- 回滚后 24 小时内完成原因分析；不得在未定位原因时再次尝试同一变更。

---

## 四、迁移前准备专项清单

### 4.1 生产资源校验

| 检查项 | 命令/方法 | 通过标准 |
| --- | --- | --- |
| 内存 | `free -m` | available ≥600 MB（含 canary 256 MB 预留） |
| 磁盘 | `df -h /` | 剩余 ≥10 GB 且 ≥10% |
| CPU/负载 | `uptime`、`top` | 1 分钟负载 <1.0；无持续 100% |
| 容器 | `docker ps`、`docker stats --no-stream` | 3 个容器 Up；无重启/OOM |
| 网络 | `ping`、`curl -w`、`sar -n DEV 1 5` | RTT ≤50 ms；丢包 ≤0.1%；带宽利用率 <60% |
| 时钟 | `timedatectl` | NTP 同步；偏差 <1s；时区 Asia/Shanghai |
| 端口 | `ss -lntp` | 8080/80 正常；8081 空闲 |
| Nginx | `nginx -t` | 配置语法通过 |

### 4.2 配置脱敏与环境变量校验

必填：

- `SPRING_PROFILES_ACTIVE=prod`
- `DB_URL`、`DB_USERNAME`、`DB_PASSWORD`
- `JWT_SECRET`（≥32 位、非占位符）
- `AGENT_LLM_ENABLED` 与启用时的 `AGENT_LLM_API_KEY`
- `SPRING_FLYWAY_USER`、`SPRING_FLYWAY_PASSWORD`（推荐）
- `APP_CORS_ALLOWED_ORIGINS`
- `EDA_WORKER_ENABLED=false`（API）、`EDA_WATCHDOG_ENABLED=true`

校验规则：

1. `.env` 权限 600，owner root；
2. 不打印任何密钥值，只记录“存在/长度/SHA256 前 8 位”；
3. `docker inspect` 输出不得出现在工单/聊天/报告中；
4. 发现 `change-me`、`replace-with`、`your-` 等占位符立即失败；
5. KMS 未切换时，在风险接受栏记录“生产仍为 root-only 明文 .env”，不得宣称已加密。

### 4.3 全量备份

```bash
TS=$(date +%Y%m%d-%H%M%S)
BK=/opt/yinling/backups/migrate-${TS}
mkdir -p "$BK"

# 数据库
docker exec yinling-mysql sh -c \
  'mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction --routines --triggers --events ylysh_db' \
  | gzip > "$BK/ylysh_db.sql.gz"
gzip -t "$BK/ylysh_db.sql.gz"
sha256sum "$BK/ylysh_db.sql.gz" > "$BK/ylysh_db.sql.gz.sha256"

# 制品与配置
cp -a /opt/yinling/app/app.jar "$BK/app.jar"
tar -czf "$BK/web-dist.tar.gz" -C /opt/yinling/web dist
cp -a /opt/yinling/docker-compose.yml "$BK/docker-compose.yml"
cp -a /opt/yinling/web/nginx.conf "$BK/nginx.conf"
cp -a /opt/yinling/.env "$BK/env.bak"
chmod 600 "$BK/env.bak"
sha256sum "$BK"/* > "$BK/SHA256SUMS"
```

通过标准：

- `gzip -t` 无输出；
- 备份文件非空；
- 恢复到 staging 后核心表行数一致；
- 备份保留 ≥30 天，且至少一份异机/对象存储。

### 4.4 迁移工具与权限预配置

- 确认新 jar SHA256 与发布清单一致；
- 确认前端 dist 入口哈希与发布清单一致；
- 确认 V32–V36 文件存在于 jar 的 `db/migration`；
- 创建/确认 `ylysh_flyway` 账号，具备 `SELECT/INSERT/UPDATE/DELETE/CREATE/ALTER/DROP/INDEX/REFERENCES`，不得有 `GRANT`；
- 预发验证 `SPRING_FLYWAY_USER` 生效；
- 若 `ylysh_flyway` 未就绪：本次迁移回退为 `ylysh_app` 执行 DDL，但必须由 SEC 在变更单上做风险接受，且“应用账号最小权限化”另开窗口，不与本窗口并行；
- 回滚脚本路径逐项核对并在预发执行过；
- 保留上一版本 jar/dist 与当前版本 jar/dist。

### 4.5 业务方通知

- 提前 24 小时：告知维护窗口、影响（短时只读/重启 20–30 秒）、客服口径；
- 提前 1 小时：再次确认；
- 窗口开始/结束：在变更群同步；
- 异常时：由 BIZ 统一对外，不让一线自行解释技术细节。

---

## 五、真实环境联调专项

### 5.1 联调环境与账号

- 环境：生产 `https://`（当前为 HTTP）或内网 `http://127.0.0.1`；以真实 Nginx → API → MySQL 链路为准。
- 账号：老人、家属（主联系人/只读成员）、社区医生、社区网格员、管理员各至少 1 个。
- 数据：使用真实绑定关系与真实用药计划；不得用假老人 ID 绕过权限。
- 禁止：在生产构造会污染依从率的数据后不清理；所有验证数据必须记录并清理。

### 5.2 用例执行规则

- 每条用例记录：用例号、前置条件、步骤、实际结果、证据（截图/日志/响应）、结论。
- P0 用例失败即阻断；P1 失败允许 2 条以内且不影响核心用药。
- 涉及写操作时，先记录变更前数据，执行后核对台账、事件、审计三处一致。

### 5.3 接口契约重点

| 接口 | 校验点 |
| --- | --- |
| `POST /api/auth/login` | token、角色、过期时间 |
| `GET /api/family/elders` | 只返回已绑定老人 |
| `GET /api/dose-task/board` | 字段完整；口径与记录一致 |
| `POST /api/voice/confirm-text` | 幂等键；重复确认 `idempotent=true` |
| `POST /api/voice/undo` | 2 分钟窗；`alreadyRevoked`；非本人拒绝 |
| `POST /api/elder/nurse/skip` | 幂等；剂次同步跳过 |
| `GET /api/medication-events/timeline` | 授权校验；分页/时间范围 |
| `GET /api/medication-events/dose/{id}/confirmation` | `confirmed` 与核验状态 |
| 社区存证/位置接口 | PHOTO/LOCATION 显式授权；403 与审计 |

### 5.4 性能压测执行

- 工具：JMeter/k6/自研脚本均可；压测账号与数据独立；
- 场景：登录 → 老人列表 → 剂量看板 → 记录列表 → 确认/跳过/撤销；
- 观察：API P95、5xx、CPU、内存、Hikari、MySQL 连接与慢查询；
- 通过：达到 5.5 节阈值；未达标则先优化或降级，不进入 7 天观察。

---

## 六、阶段验收标准汇总（Gate）

| Gate | 阶段 | 通过标准 | 未通过处理 |
| --- | --- | --- | --- |
| G0 | 迁移前准备 | 资源、配置、备份、工具、通知、变更单全部完成 | 推迟，不得进入 G1 |
| G1 | 预迁移校验 | staging 迁移与回滚演练成功；冒烟 100%；无 checksum 问题 | 修复后重跑，不得进入生产 |
| G2 | 灰度迁移 | Flyway 36 成功；影子/内部流量通过；无熔断 | 停止 canary，保留旧版本 |
| G3 | 全量切换 | 主实例健康；前端哈希正确；10 分钟无 P1 | 执行 L1 回滚 |
| G4 | 联调验证 | P0 100%；P1 ≥95%；阻断缺陷 0；性能达标 | 修复后复测；阻断则 L1 |
| G5 | 监控保障 | 7 天无 P1/P2；指标在阈值内 | 延长观察或回滚 |
| G6 | 收口 | 证据归档；MANIFEST 更新；签字完成 | 不得宣布专项结束 |

---

## 七、完整执行时间表

> T0 = 2026-12-07（周一）。时间均为 Asia/Shanghai。第三方审核（域名/备案/KMS）不纳入本表关键路径。

| 日期 | 时间 | 阶段 | 关键动作 | 责任 | 输出 |
| --- | --- | --- | --- | --- | --- |
| 12-07 | 09:30–11:30 | 准备 | 启动会、范围与冻结确认 | RM/TL/OPS | 会议纪要、RACI |
| 12-07 | 14:00–17:00 | 准备 | 生产资源与数据库预检 | OPS/DBA | 预检表 |
| 12-08 | 09:30–12:00 | 准备 | 配置脱敏、Flyway 账号、工具校验 | OPS/BE/SEC | 配置校验记录 |
| 12-08 | 14:00–17:00 | 准备 | 全量备份与恢复演练 | DBA/OPS | 备份与恢复记录 |
| 12-09 | 09:30–12:00 | 准备 | 业务通知、客服口径、变更单审批 | BIZ/RM | 通知与变更单 |
| 12-09 | 14:00–18:00 | 准备 | 新 jar/dist 构建与哈希登记 | BE/FE | 制品与哈希 |
| 12-10 | 09:30–12:00 | 预校验 | staging 恢复、Flyway 演练 | DBA/BE | 迁移演练记录 |
| 12-10 | 14:00–17:00 | 预校验 | 冒烟、回滚演练、性能基线 | QA/BE | 预校验报告 |
| 12-10 | 17:00–18:00 | 预校验 | Go/No-Go 评审 | RM/TL | 签字 |
| 12-11 | 22:00–23:00 | 灰度迁移 | 二次备份、canary、Flyway V32–V36 | OPS/DBA/BE | 迁移日志、schema 证据 |
| 12-11 | 23:00–23:30 | 全量切换 | 替换 jar/dist、Nginx 100% | OPS/FE | 切换记录 |
| 12-12 | 09:00–12:00 | 联调 | 核心链路 P0 用例 | QA/BIZ | 用例结果 |
| 12-12 | 14:00–16:00 | 联调 | 异常场景、多端、无障碍 | QA/FE | 异常与兼容记录 |
| 12-12 | 16:00–18:00 | 联调 | 性能压测与复测 | QA/OPS | 压测报告 |
| 12-12–12-19 | 每日 | 监控 | 指标巡检、日志、队列、审计 | OPS | 观察日报 |
| 12-19 | 15:00–17:00 | 收口 | 7 天观察报告、MANIFEST、签字 | RM/TL/OPS | 关闭报告 |

---

## 八、风险点预判与应对

| 编号 | 风险 | 概率 | 影响 | 触发信号 | 应对 | 责任人 |
| --- | --- | --- | --- | --- | --- | --- |
| R-01 | V32 ALTER/回填锁表 | 中 | 中 | 锁等待 >10s；接口超时 | 低峰执行；`lock_wait_timeout`；失败则停止并保留旧版本 | DBA |
| R-02 | Flyway 校验和不一致 | 低 | 高 | `validate` 报 mismatch | 迁移前在 staging 校验；不一致则停止，不手工改历史 | BE/DBA |
| R-03 | 双 JVM 内存不足 | 中 | 高 | available <200 MB；OOM | canary `-Xmx256m`；不足则先停 canary 再切换 | OPS |
| R-04 | 前端 bind mount 仍指旧 inode | 中 | 中 | 公网入口仍为旧哈希 | 删除旧 dist、解压、重启 Web；按 CA-02 处理 | FE/OPS |
| R-05 | SSE 被 Nginx 缓冲/长连接中断 | 低 | 中 | 前端无流式输出 | 保留 `proxy_buffering off`、长超时；灰度验证 | OPS/FE |
| R-06 | 授权默认拒绝照片/位置 | 中 | 中 | 社区访问 403 增多 | 提前核对授权数据；必要时显式授权；不得直接放开默认 | SEC/BE |
| R-07 | 幂等表/审计表增长 | 中 | 低 | 表行数快速增长 | 观察增长；后续增加保留/归档任务 | DBA/BE |
| R-08 | LLM/OCR/ASR 超时 | 中 | 中 | 超时率 >5% | 关闭对应开关降级；核心用药不受影响 | BE |
| R-09 | 撤销时间窗受时钟偏差影响 | 低 | 中 | 撤销误拒绝/误放行 | NTP 校验；服务端时间为准 | OPS |
| R-10 | HTTP 明文传输 | 高 | 高 | 安全扫描/审计发现 | 本窗口记录风险接受；HTTPS 独立计划推进；禁止日志输出敏感信息 | SEC/RM |
| R-11 | KMS 未切换 | 高 | 中 | `.env` 明文存在 | 记录风险接受；KMS 独立变更；不得宣称已加密 | SEC/OPS |
| R-12 | 回滚脚本误执行导致数据丢失 | 低 | 高 | L3 触发 | 双人复核、先备份、仅维护窗口、四方审批 | DBA/RM |

---

## 九、应急联络人清单

> 姓名/电话在 T0 前由项目负责人填入并同步到变更群；本文档不记录个人敏感信息。所有角色必须明确 A/B 角。

| 角色 | 姓名 | 电话/IM | A/B 角 | 升级时限 | 职责 |
| --- | --- | --- | --- | --- | --- |
| 项目负责人 | 待填 | 待填 | 待填 | 15 分钟 | 批准 L3/L4、对外口径 |
| 技术负责人 | 待填 | 待填 | 待填 | 10 分钟 | 技术决策、回滚定级 |
| 运维值班 | 待填 | 待填 | 待填 | 5 分钟 | L1 止损、容器/Nginx |
| DBA | 待填 | 待填 | 待填 | 10 分钟 | 数据库、锁、恢复 |
| 后端负责人 | 待填 | 待填 | 待填 | 10 分钟 | 应用日志、Flyway |
| 前端负责人 | 待填 | 待填 | 待填 | 15 分钟 | dist、页面兼容 |
| 测试负责人 | 待填 | 待填 | 待填 | 15 分钟 | 用例、复测 |
| 安全管理员 | 待填 | 待填 | 待填 | 15 分钟 | 密钥、审计、合规 |
| 业务/客服 | 待填 | 待填 | 待填 | 10 分钟 | 用户通知、投诉 |
| 云平台管理员 | 待填 | 待填 | 待填 | 30 分钟 | 云资源、快照、网络 |
| 厂商支持 | 待填 | 待填 | — | 按合同 | 云产品/中间件支持 |

**升级路径**：值班 OPS → TL → RM → 云厂商/安全；P1 事件 5 分钟内建应急群，10 分钟内给出“回滚/继续”结论。

---

## 十、证据、追溯与收口

### 10.1 必须归档的证据

| 证据 | 路径/形式 | 责任人 |
| --- | --- | --- |
| 变更单与审批 | 工单系统 | RM |
| 迁移前备份与 SHA256 | `/opt/yinling/backups/migrate-<TS>/` | DBA |
| 恢复演练记录 | 预发日志/截图 | DBA |
| Flyway `info` 与迁移日志 | 文件日志/容器日志 | BE |
| 切换前后 jar/dist 哈希 | `SHA256SUMS` | OPS |
| 联调用例与断言 | 测试报告 | QA |
| 压测结果 | 报告 + 原始数据 | QA/OPS |
| 监控与告警截图 | 监控平台 | OPS |
| 回滚演练/实际回滚记录 | 工单 + 命令输出 | OPS |
| 7 天观察报告 | 文档 | OPS |

### 10.2 收口条件

- Gate G0–G6 全部通过；
- `RELEASE_MANIFEST.md` 更新为生产实际 Flyway 版本、jar/dist 哈希；
- 未关闭项（HTTPS、KMS、隐私同意、风险模型 15 维、Alertmanager、worker）单独列台账，不得混入“已完成”；
- RM/TL/QA/SEC 四方签字后关闭专项。

---

## 附录 A：关键命令速查

### A.1 迁移前检查

```bash
free -m
df -h /
uptime
docker ps --format '{{.Names}} {{.Status}}'
docker stats --no-stream
ss -lntp | grep -E ':80|:8080|:8081'
timedatectl
docker exec yinling-mysql mysql -uroot -p"$MYSQL_ROOT_PASSWORD" \
  -e "SELECT VERSION(); SELECT COUNT(*) FROM information_schema.innodb_trx;"
```

### A.2 Flyway 版本核对

```bash
docker exec yinling-mysql mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -N -e \
  "SELECT MAX(version) FROM ylysh_db.flyway_schema_history WHERE success=1;"
# 目标：36
```

### A.3 启动 canary（示例，网络名以实际为准）

```bash
docker run -d --name yinling-api-canary \
  --network yinling_default \
  --env-file /opt/yinling/.env \
  -e SERVER_PORT=8081 \
  -e EDA_WORKER_ENABLED=false \
  -e EDA_WATCHDOG_ENABLED=false \
  -e AGENT_MEMORY_PATH=/data/agent-sessions-canary.json \
  -v /opt/yinling/app/app.jar.new:/app/app.jar:ro \
  -v /opt/yinling/app-data:/data \
  -p 127.0.0.1:8081:8081 \
  --entrypoint java eclipse-temurin:17-jre -Xms128m -Xmx256m -jar /app/app.jar
```

观察：

```bash
docker logs -f yinling-api-canary 2>&1 | grep -E "Flyway|Migrating|Successfully applied|ERROR|Exception"
curl -fsS http://127.0.0.1:8081/backend/actuator/health
```

### A.4 全量切换与回滚

```bash
# 切换
cp -a /opt/yinling/app/app.jar /opt/yinling/backups/migrate-<TS>/app.jar.before
cp -a /opt/yinling/app/app.jar.new /opt/yinling/app/app.jar
docker restart yinling-api

# 前端必须删除旧目录再解压
rm -rf /opt/yinling/web/dist
tar -xzf /opt/yinling/web/web-dist-<TS>.tar.gz -C /opt/yinling/web
docker restart yinling-web

# 健康
curl -fsS http://127.0.0.1/backend/actuator/health

# L1 回滚
cp -a /opt/yinling/backups/migrate-<TS>/app.jar.before /opt/yinling/app/app.jar
rm -rf /opt/yinling/web/dist
tar -xzf /opt/yinling/backups/migrate-<TS>/web-dist.tar.gz -C /opt/yinling/web
docker restart yinling-web yinling-api
```

### A.5 监控查询

```bash
# 容器与资源
docker stats --no-stream

# 错误日志
docker logs --since 10m yinling-api 2>&1 | grep -cE 'ERROR|Exception:'

# 数据库连接与长事务
docker exec yinling-mysql mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -e \
  "SHOW STATUS LIKE 'Threads_connected'; SELECT COUNT(*) FROM information_schema.innodb_trx;"

# EDA 队列（无外部 MQ，以任务表为队列等价物）
docker exec yinling-mysql mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -e \
  "SELECT status, COUNT(*) FROM ylysh_db.eda_task GROUP BY status;
   SELECT COUNT(*) FROM ylysh_db.eda_task WHERE status='QUEUED' AND created_at < NOW() - INTERVAL 5 MINUTE;"
```

---

## 附录 B：Go/No-Go 检查表（T3 使用）

- [ ] 生产资源满足门槛（内存/磁盘/负载/网络/时钟）
- [ ] 数据库无长事务、无锁等待、连接数正常
- [ ] `.env` 权限与必填项校验通过，无占位符
- [ ] 全量备份完成且恢复演练通过
- [ ] Flyway `info` 仅 V32–V36 为 Pending，校验和无异常
- [ ] 回滚脚本与上一版本 jar/dist 可用
- [ ] staging 迁移与回滚演练通过
- [ ] 联调用例、压测脚本、监控看板就绪
- [ ] 业务方已通知，客服口径已确认
- [ ] 变更单、联系人、应急群就绪

**任一未勾选，No-Go。**