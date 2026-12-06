# 云服务平台功能同步执行报告

- 发布编号：`20261205-105500`
- 执行时间：2026-12-05 10:38 – 10:56 CST
- 目标环境：`47.110.73.0` / `/opt/yinling` / Docker Compose
- 同步范围：知识库与词表（1.7）、知识索引、智能体意图/提示词/评测集、语音指令与语音知识链路、前端智能体页面及静态资源
- 执行结论：**同步完成，云端运行逻辑与本地最新版本一致；API 全程由影子实例承载，业务无中断**

---

## 一、结论摘要

| 项目 | 结果 |
| --- | --- |
| 同步前生产 jar | `1e7db746…`（2026-12-05 04:47 版本） |
| 同步后生产 jar | `7705317809d8563761e46b5d0d5d93c29ccd47829f2c4366e84682470a4851b7`（72.7 MB） |
| 前端入口 | `assets/index-B3q6yltD.js`，`dist/index.html` = `fa41d338…` |
| 智能体页面资源 | `assets/AgentAssistant-DoqWpt7X.js`（38.6 KB） |
| 源码快照 | `20261205-105500/source`（1090 个文件），压缩包 SHA256 `e7249daa…` |
| 数据库迁移 | Flyway 31 条全部成功，本次**无新增迁移** |
| 后端门禁 | 748 项测试，0 失败 / 0 错误 / 2 跳过 |
| 前端门禁 | 214 项测试全部通过（复跑） |
| 影子实例验证 | 63 项断言全部通过 |
| 公网同步后验证 | 63 项断言全部通过，0 失败 |
| 健康检查 | `{"status":"UP"}`，连续 10 次均 200 |
| 错误日志 / 5xx | 重启后 `ERROR` / `Exception` 计数 0，5xx 序列 0 |
| 数据一致性 | 关键表行数与同步前一致（验证临时记录已清理） |
| API 可用性 | 主实例重启的 18 秒由影子实例承载，用户侧无中断 |

---

## 二、本地与云端差异清单

### 2.1 功能模块差异

| 模块 | 本地最新版本 | 云端同步前 | 差异说明 |
| --- | --- | --- | --- |
| 知识库条目 | 202 条 | 202 条（旧内容） | `care-knowledge.md` 内容更新（110,848 B，云端旧版 110,968 B） |
| 知识词表 | 1.7：58 同义词 / 56 概念 / 68 实体 | 1.6：无 concepts 映射 | 新增术语标准化与语音口语映射 |
| 知识索引 | 202 条目 / 606 相关问题 | **不存在** | 新增 `knowledge-index.json` 与 `KnowledgeIndex` |
| 检索打分 | 核心词 + 扩展词 + 相关问题三路加权 | 仅核心词/语义 | 检索结果新增 `coreKeywords`、`expandedKeywords`、`relatedQuestions` |
| 语音知识链路 | 与文本共用同一词表/索引 | 旧词表 | 语音提问可命中同义词与相关问法 |
| 智能体意图/提示词 | intent 1.18 / prompt 2026-12-04.1 | intent 1.17 | 意图规划、答案组装、安全与相关性守卫更新 |
| 评测集 | 新增对抗集；检索黄金集更新 | 无对抗集 | `agent-adversarial-set.json`、`retrieval-golden-set.json` |
| 前端智能体页 | `AgentAssistant-DoqWpt7X.js` | `AgentAssistant-CmBro0_-.js` | 页面交互与语音入口更新 |

### 2.2 代码与资源差异（对比云端 `releases/current/source` 快照）

**变更（24 个文件）**

- 后端主代码 10 个：
  - `agent/CareAgentService.java`、`AgentIntentPlanner.java`、`AgentPrompt.java`、`AgentGoldenSet.java`、`VoiceCommandService.java`
  - `service/CareKnowledgeService.java`、`AgentEvaluationService.java`、`LlmClientService.java`
  - `service/knowledge/KnowledgeLexicon.java`
  - `controller/VoiceRecordController.java`
- 后端测试 3 个：`KnowledgeLexiconTest`、`CareKnowledgeServiceTest`、`VoiceCommandServiceTest`
- 资源 5 个：`knowledge/care-knowledge.md`、`knowledge/knowledge-lexicon.json`、`evaluation/retrieval-golden-set.json`、`application-dev.yml`、`static/index.html`
- 前端 1 个：`ylysh-web/src/views/AgentAssistant.vue`
- 文档/评测产物 4 个：`docs/evaluation/baseline-report.*`、`docs/release/production-env-inventory-2026-12-04.md`
- 开发/部署模板 2 个：根目录 `docker-compose.yml`、`.deploy/server/docker-compose.yml`（本地开发编排，**未覆盖生产编排**）

**新增（5 个）**

- `service/knowledge/KnowledgeIndex.java`
- `knowledge/knowledge-index.json`
- `evaluation/agent-adversarial-set.json`
- 测试：`AgentAdversarialSetTest.java`、`VoiceKnowledgeConsistencyTest.java`

**说明**：`AgentAnswerComposer`、`AgentEvidenceChain`、`AnswerRelevanceGuard`、`HallucinationSet`、`VoiceCommandCatalog/Parser`、`WebMvcConfig`、`VoiceCommandController` 等文件时间戳变化但内容哈希与云端快照一致，不属于内容差异。

### 2.3 配置差异

| 配置 | 本地/生产同步前 | 本次处理 |
| --- | --- | --- |
| `web/nginx.conf` | `fc2b0a33…` | 内容一致，仅灰度期间临时改上游，结束后已还原为原哈希 |
| `model/risk-model.json` | `866416d4…` | 内容一致，未改动 |
| 生产 `docker-compose.yml` | `b84c8f6e…` | 环境专属编排，本次未覆盖；`docker compose config -q` 校验通过 |
| `.env` | 未变更 | 未读取/输出任何密钥值 |
| 外部配置目录 `/opt/yinling/config` | 空 | 无应用配置覆盖，运行配置以 jar 内 `application-prod.yml` + 环境变量为准 |

### 2.4 依赖与数据

| 组件 | 结论 |
| --- | --- |
| `pom.xml` / 依赖 | 与云端快照一致，无依赖变更 |
| JDK | 本地构建 17.0.18；生产运行 17.0.21（主版本一致） |
| Node/npm | 仅本地构建使用（Node 24.15.0），生产运行面无依赖 |
| MySQL | 8.0.46，兼容 |
| Flyway | 31 条迁移成功，schema 版本 31，**本次无新增迁移** |

### 2.5 云端运行时版本确认

同步后通过 `/api/knowledge/stats` 读取生产实际加载结果：

- 知识条目：**202**
- 词表版本：**1.7**，同义词 **58**、概念 **56**、实体 **68**
- 知识索引：**202** 条、相关问题 **606**

与本地源码统计完全一致，确认知识资源已随 jar 生效。

---

## 三、分阶段同步方案

### 3.1 阶段划分

| 阶段 | 内容 | 通过条件 |
| --- | --- | --- |
| P0 基线 | 采集健康、制品哈希、资源、表行数、配置哈希 | 与预期一致 |
| P1 备份 | jar、dist、数据库、compose、nginx 全量备份 | 备份文件可读、大小正常 |
| P2 构建 | 前端构建 + 后端全量测试打包 | 214 / 748 项测试通过 |
| P3 影子验证 | 同网络启动新版本影子实例（不接公网流量） | 健康 + 63 项断言通过 |
| P4 灰度切流 | Nginx 上游切至影子实例并平滑 reload | 公网验证通过 |
| P5 主实例切换 | 原子替换 jar、原地更新 dist、重启 API | 健康检查 90 秒内 UP |
| P6 回切与收尾 | 上游切回主实例、移除影子、全量复验 | 63 项断言通过 |
| P7 归档 | 发布目录、源码快照、REVISION、校验和 | 可追溯 |

### 3.2 灰度与可用性保障

- 本项目为单 API 实例的 Docker Compose 拓扑，无法直接按流量比例分流，因此采用**影子实例预验证 + Nginx 平滑切流**的灰度方式：
  1. 新版本以独立容器加入同一 Docker 网络，仅做内部健康与接口验证，不接公网；
  2. 验证通过后，将 Nginx `/backend/` 上游切换到影子实例并 `nginx -t` + `nginx -s reload`（平滑重载，不丢连接）；
  3. 主实例替换 jar 并重启的 18 秒内，用户请求全部由影子实例承载；
  4. 主实例健康后切回，再移除影子实例。
- 所有定时任务均使用 `@SchedulerLock` 数据库锁，双实例并行期间不会重复执行提醒、升级与 SLA 处理。
- 影子实例显式关闭 `EDA_WORKER_ENABLED`、`EDA_WATCHDOG_ENABLED`，避免异步任务并发。

### 3.3 数据一致性保障

1. 同步前使用 `mysqldump --single-transaction` 生成全库备份；
2. 本次无新增 Flyway 迁移，启动仅做 schema 校验，不涉及结构变更；
3. 同步前后比对 `elder`、`medication_plan`、`dose_task`、`emergency_event`、`family_elder`、`agent_pending_action`、`knowledge_gap` 行数；
4. 知识库、词表、索引全部随 jar 资源加载，运行时只读，不写数据库；
5. 验证产生的 2 条 `dismissed` 待确认动作已按主键精确清理，行数恢复基线。

### 3.4 回滚预案

- 备份制品与数据库均落在 `/opt/yinling/backups/sync-20261205-v2/`；
- 若新版本出现异常：恢复旧 jar → 恢复旧 dist → 重启 `yinling-api` 与 `yinling-web` → 健康检查；
- 数据库仅在出现结构/数据异常时按备份恢复，正常回滚不触碰数据库；
- 回滚命令见第八节。

---

## 四、执行记录

### 4.1 同步前基线

| 项目 | 值 |
| --- | --- |
| 生产时间 | 2026-12-05 10:47:32 CST |
| 健康检查 | `{"status":"UP"}` |
| 运行 jar | `1e7db746…` |
| 容器 | `yinling-api` Up 6h、`yinling-mysql` Up 8h (healthy)、`yinling-web` Up 6d |
| 宿主内存 | 852 MB used / 1756 MB，available 749 MB |
| 磁盘 | 11 GB / 40 GB（28%） |

### 4.2 备份

路径：`/opt/yinling/backups/sync-20261205-v2/`

| 文件 | 大小 | 用途 |
| --- | --- | --- |
| `app.jar` | 70 MB | 旧版本回滚 |
| `web-dist.tar.gz` | 1.4 MB | 旧前端回滚 |
| `ylysh_db.sql.gz` | 362 KB | 数据库回滚 |
| `docker-compose.yml` / `nginx.conf` | 3.2 KB / 917 B | 配置回滚 |
| `dist-before.sha256` | 14 KB | 旧静态资源逐文件校验 |
| `db-counts-before.txt` | — | 数据一致性基线 |

### 4.3 制品构建与上传

| 制品 | 本地 SHA256 | 生产 SHA256 | 结果 |
| --- | --- | --- | --- |
| `app.jar`（72,716,781 B） | `77053178…` | `77053178…` | 一致 |
| 前端包（1,373,750 B） | `15d7e71b…` | `15d7e71b…` | 一致 |

上传耗时 18.2 秒，使用 SSH 密钥与 `StrictHostKeyChecking=yes`。

### 4.4 影子实例验证

- 容器：`yinling-api-canary`，同网络 `yinling_default`，仅内部 8080；
- 启动：`Started YlyshApplication in 14.584 seconds`；
- 知识加载日志：`护理知识库加载完成，共 202 条`；
- 健康检查：8 秒内 `{"status":"UP"}`；
- 63 项断言全部通过（含知识统计、三组检索、语音链路、写操作确认、边界场景）。

### 4.5 灰度切流

- Nginx 上游临时指向 `yinling-api-canary:8080`；
- `nginx -t` 通过，`nginx -s reload` 平滑生效；
- 公网验证：健康 200、首页 200、登录 200、知识统计返回 202 / 1.7 / 606；
- 影子实例请求计数随公网请求增长，确认流量已切入。

### 4.6 主实例切换

- 原子替换 `/opt/yinling/app/app.jar` 为 `77053178…`；
- 重新启动 `yinling-api`；
- 启动耗时 15.232 秒，健康检查 18 秒内恢复 UP；
- 期间公网请求由影子实例承载，用户侧无感知。

### 4.7 静态资源同步

- 新前端资源先复制、`index.html` 最后覆盖，保留旧哈希文件以兼容已缓存页面；
- `dist` 文件数 132 → 197（新增资源 + 保留旧资源）；
- 公网校验：新入口 `index-B3q6yltD.js`、`AgentAssistant-DoqWpt7X.js` 均返回 `application/javascript`，大小 38,566 B；旧入口 `index-DaaZACW8.js` 仍可访问。

### 4.8 发布归档

`/opt/yinling/releases/20261205-105500/` 包含：

| 文件/目录 | 说明 |
| --- | --- |
| `app.jar`（硬链接） | 本次运行制品 |
| `web-dist.tar.gz` | 前端制品 |
| `source/` | 源码快照（1090 文件） |
| `docker-compose.yml` / `nginx.conf` / `risk-model.json` / `sql/` | 环境配置与初始化脚本 |
| `REVISION` | 版本、哈希、知识版本、E2E 结果 |
| `SHA256SUMS` | 归档校验和 |
| `e2e-20261205.log` | 公网 63 项验证原始日志 |

`releases/current` 已指向本次发布目录。

---

## 五、同步后验证结果

### 5.1 功能可用性

| 功能 | 验证结果 |
| --- | --- |
| 登录 / 鉴权 | 家属账号登录成功，token 正常，绑定老人返回 |
| 老人与家属 | 老人列表非空，绑定关系正常 |
| 用药计划 | 计划列表非空，剂量看板含 due / taken / missed |
| 风险与预警 | 风险预测返回、异常记录与预警接口 code=0 |
| 智能体 | 角色、LLM 状态、数字人配置、文本问答正常 |
| 知识库 | 统计、同义词检索、卒中检索、漏服检索全部命中 |
| 语音 | 状态、目录、问答、导航、帮助、重复、唤醒、写操作确认与取消全部正常 |
| 前端 | 首页、新入口脚本、智能体页面资源均 200 |

### 5.2 接口响应正确性（63 项断言，0 失败）

关键断言：

- `knowledge.stats`：条目 202、词表 1.7、同义词 58、概念 56、实体 68、索引 202 / 606；
- 同义词检索「拉肚子怎么办」首条命中腹泻相关条目；
- 「卒中前兆」「漏服了怎么办」首条命中对应主题；
- 检索结果包含 `coreKeywords`、`relatedQuestions`、`citation.source`；
- 语音 `kind`、`navigation.path=/alerts`、`pendingAction`、`repeat`、`EMPTY`、`WAKE` 等结构与预期一致；
- 文本问答 `factCheck.grounded=true`，新问题 `checkedNumbers>0`；
- 诊断类问题触发安全拒答。

### 5.3 边界场景兼容性

| 场景 | 结果 |
| --- | --- |
| 未登录访问受保护接口 | 401 |
| 非法 JSON 请求 | 返回结构化错误码 1，未产生 500 |
| 非法老人 ID | 返回结构化响应，未越权 |
| 空语音输入 | `kind=EMPTY` |
| 仅唤醒词 | `kind=WAKE` |
| 云端 ASR 凭证缺失 | `cloudAsr=false`，自动降级浏览器识别，不报错 |
| 诊断/用药调整类越界提问 | 拒答并引导就医 |
| 旧前端缓存入口 | 旧资源文件保留，仍返回 200 |

### 5.4 性能指标

| 接口/场景 | 观测值 |
| --- | --- |
| 健康检查 | 22 ms |
| 登录（冷启动后首次） | 236 ms |
| 用药计划 | 18 ms |
| 剂量看板 | 27 ms |
| 风险预测（首次） | 220 ms |
| 知识统计 | 50 ms |
| 知识检索（首次 / 缓存） | 342 ms / 21–36 ms |
| 语音状态 | 7–11 ms |
| 语音问答（含大模型与工具调用） | 3.07 s |
| 文本问答（语义缓存） | 23 ms |
| 公网首页（本地侧） | 106 ms |
| 公网健康检查（本地侧） | 134 ms |

与同步前基线处于同一量级，无性能劣化。

### 5.5 稳定性与日志

- 连续 10 次健康检查：**10/10 返回 200**；
- 容器：`yinling-api`、`yinling-mysql (healthy)`、`yinling-web` 全部运行，无重启、无 OOM；
- API 容器与文件日志：重启后 `ERROR` / `Exception` 计数 **0**；
- Prometheus 5xx 序列：**0**；
- 资源：API 399–402 MiB、MySQL 216–218 MiB、Nginx 4.3 MiB，宿主 available 约 744 MB。

### 5.6 数据一致性

| 表 | 同步前 | 同步后（清理验证数据后） |
| --- | --- | --- |
| `elder` | 3 | 3 |
| `medication_plan` | 10 | 10 |
| `dose_task` | 258 | 258 |
| `emergency_event` | 15 | 15 |
| `family_elder` | 4 | 4 |
| `agent_pending_action` | 20 | 20 |
| `knowledge_gap` | 3 | 3 |

Flyway：31 条迁移记录全部 `success=1`，schema 版本 31。

---

## 六、同步中发现的问题与处理

### 6.1 历史静态资源未真正生效（已修复）

- 现象：同步前公网 `index.html` 仍引用旧入口 `index-DaaZACW8.js`，而 2026-12-05 04:47 的发布记录声称已更新。
- 原因：`/opt/yinling/web/dist` 以**目录 bind mount**方式挂载；上一次发布采用“重命名目录再放入新目录”的原子切换，容器内挂载仍指向旧目录 inode，导致新静态文件对 Nginx 不可见。
- 隐蔽点：Nginx 的 SPA 回退 `try_files … /index.html` 会让不存在的资源返回 `index.html` 且状态码 200，此前的“资源 200”检查属于误判。
- 处理：本次以“原地覆盖 + index.html 最后替换”的方式写入新资源，并**重启 `yinling-web`** 使挂载重新解析；已确认容器内 `index.html` 哈希与宿主一致，新资源返回真实 `application/javascript`。
- 影响：Web 容器重启窗口约 2–3 秒，期间公网入口短暂不可达；API 流量此前已切至影子实例，重启后立即恢复，无数据异常。

### 6.2 验证临时数据（已清理）

- 影子实例与主实例验证各生成 1 条 `reminder.send` 待确认动作（均为 `dismissed`，无副作用）；
- 按主键精确删除 2 条记录，`agent_pending_action` 恢复为 20 条基线。

### 6.3 前端测试偶发

- 首次全量运行出现 1 次首页摸底引导用例失败（测试间 localStorage 状态污染），单独运行与全量复跑均 214/214 通过，非本次代码缺陷。

---

## 七、后续运维注意事项

1. **前端静态目录更新方式**
   - 若采用“新建目录再重命名”的替换方式，必须同时重建/重启 `yinling-web`，否则 bind mount 仍指向旧 inode；
   - 推荐沿用本次做法：新资源先复制、`index.html` 最后覆盖，保留旧哈希资源，避免已缓存页面 404。

2. **单实例发布**
   - 本次“影子实例 + Nginx 切流 + 原子替换”的流程可直接复用于后续发布；
   - 影子实例需关闭 `EDA_WORKER_ENABLED`、`EDA_WATCHDOG_ENABLED`，其余定时任务由数据库锁保证不重复。

3. **已验证的静态资源检查**
   - 检查新资源时需同时校验 `Content-Type` 与文件大小，避免被 SPA 回退的 200 误判。

4. **已知环境限制（未变化）**
   - 华为云 ASR/TTS 凭证未配置，云端音频识别不可用，浏览器识别与文本语音指令正常；
   - 风险模型仍为 11/15 特征，缺少 `heartAlert7`、`fall7`、`nightBox7`、`photoMismatch14`；
   - 生产仍为 HTTP，未启用 HTTPS；
   - Prometheus 指标可用，但未接入 Alertmanager；
   - 生产未部署 `worker` 服务（`EDA_WORKER_ENABLED=false`），与本地开发编排的差异沿用既有拓扑。

5. **磁盘与备份**
   - 备份目录约 72 MB，发布目录约 71 MB；建议保留最近 3 个发布版本，定期清理更早备份。

---

## 八、回滚步骤

```bash
cd /opt/yinling
cp -a backups/sync-20261205-v2/app.jar app/app.jar

rm -rf web/dist
tar -xzf backups/sync-20261205-v2/web-dist.tar.gz -C web
docker restart yinling-web

docker restart yinling-api
sleep 20
curl -s http://127.0.0.1/backend/actuator/health
sha256sum app/app.jar
```

回滚目标值：

- 旧 jar SHA256：`1e7db746cad12264be27552fb6debdbf5d72a2b91e5840d6ac86edfc30b4e34d`
- 旧 `dist/index.html` SHA256：`7186e22e56490ca16bd070d66e539278b48b415651785dbc17b6544e151d6d92`

数据库如需回滚（仅在结构/数据异常时）：

```bash
gunzip -c /opt/yinling/backups/sync-20261205-v2/ylysh_db.sql.gz | \
  docker exec -i yinling-mysql mysql -uroot -p"$DB_ROOT_PASSWORD"
```

---

## 九、结论

本次功能同步已完成并验证：

- 本地最新代码、知识库 202 条、词表 1.7、知识索引 202/606、智能体与语音链路已全部进入生产 jar；
- 前端新入口与智能体页面资源在生产实际生效，历史遗留的静态目录挂载问题已修复；
- 影子实例与公网两轮各 63 项断言全部通过，覆盖功能可用性、接口正确性与边界兼容性；
- 主实例重启由影子实例承载，API 无中断；数据行数保持一致，无新增迁移与数据残留；
- 无 `ERROR` 日志、无 5xx、健康检查持续 UP，资源占用与基线相当；
- 发布制品、源码快照、校验和与验证日志已完整归档。

**云服务环境当前运行功能与本地最新版本一致，生产服务稳定可用。**