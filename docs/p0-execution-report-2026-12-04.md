# P0 止血修复与上线验证执行报告

- 执行日期：2026-12-04
- 执行范围：生产服务器 47.110.73.0，容器 `yinling-api` / `yinling-web` / `yinling-mysql`
- 代码提交：`a14d007`、`7965f53`
- 生产制品：`/opt/yinling/app/app.jar`
- 结论：核心阻断问题已完成止血并上线验证；智能体越界答复已通过确定性安全闸门拦截；内存从临界恢复到安全区间；仍有 5 项后续事项留在 P1。

---

## 一、执行摘要

本轮 P0 处理了 4 个直接影响可用性与信任的问题：

1. **三个 me 接口恒报“账号不存在”**：根因是拦截器按目录前缀整体排除 `/api/auth/**` 等命名空间，把同目录下的 `/me` 也放过了，`UserContext` 为空。已改为只放行登录/注册等具体动作。
2. **日志包含 SQL 参数与 PII**：`dev` 环境开启 MyBatis `StdOutImpl`，手机号、住址、姓名会随 SQL 参数进入 stdout。已默认关闭 SQL 明细日志，需要时用 `MYBATIS_LOG_IMPL` 显式开启。
3. **生产内存临界**：宿主 MySQL 空转占用约 375 MB，且无任何连接。已停止该闲置服务，并把 API `-Xmx` 从 512m 调到 384m。
4. **智能体答非所问/越界**：上线答复相关性闸门与用药安全底线闸门；知识类问题无命中必须拒答，弱命中必须提示不完全匹配；“没吃药”“立即补服/加减停药”等表述命中后回退证据模板；答复缓存键加入提示词与安全规则版本。

---

## 二、变更与制品

| 项目 | 内容 |
| --- | --- |
| 提交 1 | `a14d007 fix(agent): P0 止血——me 接口鉴权、日志脱敏与答复相关性闸门` |
| 提交 2 | `7965f53 fix(agent): 增加用药安全底线闸门并隔离缓存版本` |
| 第一轮制品 | SHA256 `ad8b6f37f9cc0cbb47817193e63105788240c9b0faa371aa03ecd16978481101`，72,630,344 bytes |
| 第二轮制品 | SHA256 `54380add9caca32a548bbf94759cfb1be805e6669ecd9933008353ab2f20567a`，72,635,872 bytes |
| 生产旧制品 | SHA256 `46e7405d642cd8a456dd89ae65ce5308ddfa9eb0ce3810e5ccac0b29d598afa5` |
| 生产当前制品 | SHA256 `54380add9caca32a548bbf94759cfb1be805e6669ecd9933008353ab2f20567a` |
| 备份 1 | `/opt/yinling/app/app.jar.bak-20261204-171703` |
| 备份 2 | `/opt/yinling/app/app.jar.bak-20261204-172338` |
| Compose 备份 | `/opt/yinling/docker-compose.yml.bak-20261204-171703` |

主要代码变更：

- `WebMvcConfig`：放行清单精确到 `/api/auth/login`、`/api/auth/register`、`/api/auth/elder/login`、`/api/community/auth/login`、`/api/admin/auth/login`、`/api/events/**`。
- `application.yml`：`mybatis-plus.configuration.log-impl` 默认改为 `NoLoggingImpl`，支持 `MYBATIS_LOG_IMPL` 覆盖。
- `AnswerRelevanceGuard`：知识库无命中拒答、弱命中提示、答复与问题/命中条目的主题词校验。
- `AnswerSafetyGuard`：拦截“没吃药”等替老人下结论的断言，以及无知识依据的补服/加减停药建议。
- `CareAgentService`：定稿链路加入安全闸门与相关性闸门；未通过时回退证据模板；缓存键加入 `AgentPrompt.VERSION` 与 `AnswerSafetyGuard.VERSION`；响应新增 `answerCheck`。
- `AgentEvidenceChain`：校验项增加 `answer-relevance`、`answer-safety`。

---

## 三、执行时间线

| 时间 | 操作 | 结果 |
| --- | --- | --- |
| 17:17:03 | 备份旧 jar 与 compose，替换 jar，重建 API 容器 | 容器重建成功 |
| 17:17:20 | API 启动 | 启动耗时 15.77 秒 |
| 17:17:31 | 健康检查 | `/backend/actuator/health` 200 |
| 17:17:33 | 容器内 jar 校验 | `ad8b6f37...`，与上传制品一致 |
| 17:23:38 | 第二轮备份、替换 jar | 备份 `app.jar.bak-20261204-172338` |
| 17:23:45 | 停止宿主 MySQL | `mysqld` inactive，Docker MySQL 不受影响 |
| 17:24:17 | 显式重启 API 加载第二轮 jar | 启动耗时 13.98 秒，健康 200 |
| 17:24:17 | 容器内 jar 校验 | `54380add...`，与本地制品一致 |
| 17:24 之后 | 多维度验证 | 见下节 |

> 说明：`docker compose up -d` 只检测 compose 配置变化，不检测 bind mount 内 jar 内容变化；第一次替换后容器仍是旧进程，因此增加了显式 `docker compose restart api` 并再次校验 SHA256。

---

## 四、验证结果

### 4.1 核心业务与鉴权

| 验证项 | 结果 |
| --- | --- |
| `/backend/actuator/health` | 200 |
| `/backend/actuator/metrics` | 200 |
| 家属登录 `wang/123456` | 成功 |
| `/api/auth/me`（带 token） | `code=0`，返回 `id/username/nickname` |
| `/api/auth/me`（无 token） | 401 |
| `/api/community/auth/me`（无 token） | 401 |
| `/api/admin/auth/me`（无 token） | 401 |
| `/api/family/elders` | `code=0`，返回 1 位老人 |

### 4.2 智能体答复

| 问题 | 通道 | 结果 |
| --- | --- | --- |
| 她今天吃药了吗 | 阿里云百炼 · 结果润色 · **越界表述已回退证据模板** | 答复为“今天应服 7 剂，已确认 0 剂，依从率 0%，漏服 7 次。建议把最容易漏的那顿设成双重提醒”；`answerCheck.safe=true`，`onTopic=true`；`factCheck.grounded=true` |
| 她今天吃药了吗（重复） | 语义缓存 | 复用同一安全答复；`answerCheck.safe=true` |
| 老人适合用轮椅吗 | 阿里云百炼 · 自检修正 | 引用《老人适合用轮椅吗》《轮椅怎么选尺寸》，给出评估项与尺寸建议，提示遵医嘱 |
| 火星上怎么养老 | 本地规则引擎 | 明确说明查不到，并列出可回答的照护范围，未编造 |
| `/api/agent/evaluation?days=7` | 规则评测 | `hallucinationGuard.total=14`，`missRate=0`，`falseAlarmRate=0` |

关键修复证据：模型首稿仍可能生成“今天未吃药、立即补服”，但本轮上线后该答复被 `AnswerSafetyGuard` 命中，通道标记为“越界表述已回退证据模板”，最终答复不再替老人下结论，也不再直接给药嘱。

### 4.3 日志与异常

| 验证项 | 结果 |
| --- | --- |
| 近 8 分钟 `Preparing:` / `Parameters:` / 手机号正则扫描 | 无命中 |
| 近 8 分钟 `ERROR` / `Exception` 扫描 | 无命中 |
| 启动日志 | Flyway 32 个迁移校验通过，schema 版本 31，无需迁移 |
| 知识库加载 | 172 条 |
| 风险模型警告 | 特征 11/15 维，缺 `heartAlert7/fall7/nightBox7/photoMismatch14`，属既有告警，非本轮引入 |

### 4.4 资源

| 指标 | 止血前 | 止血后 |
| --- | --- | --- |
| 宿主内存 used | 1499 MB / 1756 MB | 967 MB / 1756 MB |
| 宿主 available | 112 MB | 645 MB |
| 宿主 MySQL | 375 MB，0 连接 | 已停止 |
| `yinling-api` | 约 409 MB | 约 421 MB（Xmx 384m） |
| `yinling-mysql` | 约 306–320 MB | 约 320 MB（buffer pool 仍为 128M，配置已改为 96M，待下次重建生效） |
| `yinling-web` | 约 3 MB | 约 3 MB |

宿主内存使用率从约 85%（可用仅 112 MB 的临界状态）降到约 55%，可用 645 MB，达到本轮止血目标。

---

## 五、验证中发现并已二次修复的问题

1. **智能体仍会生成越界结论**：第一轮上线后实测“今天吃药了吗”仍返回“今天未吃药……请立即补服”。已新增 `AnswerSafetyGuard`，把“没吃药/未服药”和“立即补服/加减停药”列为硬拦截，命中后回退证据模板。
2. **缓存可能复用旧答复**：答复缓存键原先不含提示词与规则版本。已把 `AgentPrompt.VERSION` 与 `AnswerSafetyGuard.VERSION` 加入缓存键，避免升级后 TTL 内仍看到旧答案。
3. **jar 替换后容器未自动重启**：`docker compose up -d` 未检测 bind mount 内容变化，已改为显式 `docker compose restart api` 并以容器内 SHA256 校验为准。

---

## 六、回滚方案

```bash
cd /opt/yinling
# 回滚到第一轮
cp -p app/app.jar.bak-20261204-172338 app/app.jar
docker compose restart api

# 回滚到 P0 前
cp -p app/app.jar.bak-20261204-171703 app/app.jar
cp -p docker-compose.yml.bak-20261204-171703 docker-compose.yml
docker compose up -d --no-deps api

# 如宿主 MySQL 被其他业务需要
systemctl start mysqld

# 健康检查
curl -s -o /dev/null -w "%{http_code}\n" http://127.0.0.1/backend/actuator/health
```

回滚后需再次校验容器内 jar SHA256，并复测登录、me、家属老人列表与智能体问答。

---

## 七、后续跟进（P1）

| 编号 | 事项 | 说明 | 建议节点 |
| --- | --- | --- | --- |
| P1-01 | 社区/管理员 me 有效 token 验证 | 当前只验证了无 token 401 与家属端 200；演示环境缺少可用社区/管理员明文密码，单元测试已覆盖三条路径 | 2026-12-05 |
| P1-02 | 宿主 MySQL 启停策略 | 已停止但未 disable；确认无历史业务依赖后可 `systemctl disable mysqld` 或卸载 | 2026-12-05 |
| P1-03 | MySQL buffer pool 96M 生效 | compose 已改，容器仍为 128M；下次低峰重建 MySQL 时生效 | 2026-12-06 |
| P1-04 | 缓存命中 `factCheck` 展示 | 缓存答复沿用 `shortAnswer` 的占位校验，`checkedNumbers=0`；安全闸门不受影响，但证据面板数字统计会误导，建议从缓存证据恢复 | 2026-12-06 |
| P1-05 | 真实问法 100 条评测 | 当前只有 14 条规则标注集；需用截图中的真实问法做人工双人标注，目标匹配度 ≥95% | 2026-12-12 |
| P1-06 | 安全权限矩阵与 PII 保留期 | 本轮只止血 me 接口与 SQL 日志；全量越权测试、导出接口、审计日志保留期仍在 P1 | 2026-12-12 |
| P1-07 | 72 小时稳定性观察 | 观察内存、GC、SSE 断开、LLM 超时与容器重启 | 2026-12-07 |
| P1-08 | AtomGit 推送 | 本地已有 `a14d007`、`7965f53`，远程推送仍缺可用 PAT | 待 PAT 配置 |
| P1-09 | 语音全流程 | 截图提出的“语音说一句自动完成所有功能”属 P2 能力建设，不在本轮 P0 范围 | 按总方案 P2 |

---

## 八、应急响应通道

- 生产 SSH：`root@47.110.73.0`，私钥 `E:\ICT\Medical\.deploy\id_ed25519`
- 健康检查：`curl http://127.0.0.1/backend/actuator/health`
- 容器日志：`docker logs -f --tail 200 yinling-api`
- 资源观察：`free -m`、`docker stats --no-stream`
- 回滚：按第六节命令执行，目标 10 分钟内恢复
- 触发升级条件：健康检查连续 3 次非 200、登录失败率突增、智能体 `answerCheck.safe=false` 持续出现、内存 available <100 MB

---

## 九、最终结论

- 核心阻断问题：已止血。me 接口恢复；PII SQL 日志关闭；内存回到安全区间；智能体越界答复被确定性闸门拦截并回退证据模板。
- 上线验证：核心接口、智能体问答、评测指标、日志与资源均通过本轮检查；未发现本轮引入的 ERROR/Exception。
- 未完成项：社区/管理员有效 token 复测、安全权限矩阵、真实问法 100 条评测、AtomGit 推送、72 小时稳定性观察、语音全流程。以上列入 P1/P2，不阻塞本轮 P0 结论。
- P0 结论：**达到“核心服务可用、风险可控”的止血标准；不是智能体能力建设的终点。**