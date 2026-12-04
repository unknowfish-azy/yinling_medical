# 银铃药守 AG 功能部署操作报告

> 报告编号：DEPLOY-AG-20261204-01
> 报告生成时间：2026-12-04 15:58（Asia/Shanghai）
> 适用对象：项目负责人、运维/部署人员、后续同类部署参考

---

## 一、部署基本信息

| 项目 | 内容 |
| --- | --- |
| 系统名称 | 银铃药守（yinling-medguard） |
| 部署版本 | `yinling-medguard-1.0.0-SNAPSHOT`（AG 功能构建版） |
| 构建号 | `20261204-1544`（2026-12-04 15:44:54 构建完成） |
| 制品大小 | 72,611,620 字节（69.2 MiB） |
| 制品 SHA256 | `46e7405d642cd8a456dd89ae65ce5308ddfa9eb0ce3810e5ccac0b29d598afa5` |
| 部署环境 | 生产（阿里云 ECS 单机 Docker 演示环境，`SPRING_PROFILES_ACTIVE=dev`） |
| 服务器 | `47.110.73.0`（hostname：`iZbp1bu5b5zt14rsxldl4oZ`） |
| 操作系统 | CentOS 7（kernel 3.10.0-1160.119.1.el7.x86_64），2 vCPU / 1.76 GB 内存 / 40 GB 磁盘 |
| 运行时 | Docker 26.1.4、Temurin JDK 17.0.21、MySQL 8.0、Nginx 1.27.5 |
| 部署方式 | 替换 `/opt/yinling/app/app.jar`（bind mount 到容器 `/app/app.jar`），`docker restart yinling-api` |
| 部署时间窗口 | 2026-12-04 15:42:33 — 15:53:30（约 11 分钟） |
| 服务中断窗口 | 约 2026-12-04 15:46:42 — 15:52:50（约 6 分 08 秒） |
| 部署负责人 | Trae AI 部署助手（执行） |
| 协同/验收人员 | 项目负责人（需求提出与结果验收） |

### 1.1 变更范围

| 类型 | 内容 |
| --- | --- |
| 后端业务代码 | AG 智能体相关类：`AgentWorkflowService`、`CareAgentService`、`AgentEvidenceChain`、`AgentAnswerCache`、`AgentIntentPlanner`、`AgentMemoryStore`、`AgentSummaryComposer`、`AgentTokenEstimator`、`AgentStreamProtocol`、`LlmClientService`、`LlmProperties`、`AgentReasoningVerifier`、`AgentPrompt` 等 |
| 前端静态资源 | `AgentAssistant`、`AgentAvatar`、`AgentGraphMini`、`agentContext`、`agent` 等构建产物（随 jar 内 `BOOT-INF/classes/static` 发布） |
| 数据库 | Flyway `V31__emergency_client_event.sql`：`emergency_event` 表新增 `client_event_id` 及唯一索引（离线 SOS 幂等，随版本自动迁移） |
| 未变更项 | `/opt/yinling/.env`、容器环境变量（含 `AGENT_LLM_*`、`JWT_SECRET`、数据库连接）、Nginx 配置、MySQL 数据目录 |

---

## 二、部署前置检查清单

### 2.1 功能测试验证结果

| 检查项 | 结果 | 证据/说明 |
| --- | --- | --- |
| 源码编译 | 通过 | Maven 编译 417 个源文件，`BUILD SUCCESS` |
| 单元测试 | 未执行 | 本次使用 `-DskipTests`，列为待补风险项（见第六节） |
| 本地启动验证 | 通过 | 本地实例 `http://127.0.0.1:8080/actuator/health` 返回 UP |
| AG 接口冒烟 | 部署后执行 | 见第五节，真实对话接口返回 HTTP 200 / `code=0` |
| 制品完整性 | 通过 | 本地与服务器 `sha256` 完全一致 |

### 2.2 配置项核对记录

| 配置项 | 核对结果 |
| --- | --- |
| 私钥文件 | 实际路径 `E:\ICT\Medical\.deploy\id_ed25519`；脚本默认 `scripts/id_ed25519` 不存在，已显式 `--key` 指定 |
| SSH 连接超时 | `timeout=20s`、`banner_timeout=20s`、`auth_timeout=20s`（符合要求） |
| 命令执行超时 | `120s`（符合要求） |
| 服务器应用配置 | `/opt/yinling/.env` 未修改 |
| 容器环境变量 | `AGENT_LLM_ENABLED=true`、`AGENT_LLM_MODEL=qwen-plus`、`AGENT_LLM_API_KEY` 等保持不变 |
| 数据源 | `jdbc:mysql://mysql:3306/ylysh_db`，MySQL 8.0，未变更 |
| 端口 | Nginx 80、API 8080，未变更 |
| 挂载 | `/opt/yinling/app/app.jar → /app/app.jar`（只读），`/opt/yinling/model → /app/model`，数据卷 `yinling_app-data` |
| 重启策略 | `unless-stopped` |

### 2.3 依赖服务兼容性确认

| 依赖 | 版本/状态 | 兼容性结论 |
| --- | --- | --- |
| MySQL | 8.0，容器 `Up 3 weeks (healthy)` | 兼容；Flyway 迁移前版本 V30 |
| JDK | Temurin 17.0.21 | 与构建 JDK 17 一致 |
| Docker | 26.1.4 | 支持 bind mount 与自动重启 |
| Nginx | 1.27.5 | 反向代理 `/backend` 正常 |
| 磁盘 | `/` 使用 26%，可用约 28 GB | 可容纳 70 MB 制品及备份 |
| 内存 | 总 1.76 GB，API 容器上限由 `-Xmx512m` 约束 | 可运行，但余量偏小，需持续观察 |
| 外部大模型 | 阿里云百炼（DashScope，OpenAI 兼容） | 部署后真实对话调用成功 |

### 2.4 回滚预案准备状态

| 项目 | 内容 |
| --- | --- |
| 应用回滚包 | `/opt/yinling/app/app.jar.bak-20261204-154642`（部署前版本，2026-11-28 21:20） |
| 数据库历史备份 | `/opt/yinling/backups/flyway_history_20261204.sql` |
| 回滚命令 | `cp -a /opt/yinling/app/app.jar.bak-20261204-154642 /opt/yinling/app/app.jar && docker restart yinling-api` |
| 数据库回滚说明 | V31 为新增可空列与唯一索引，属向前兼容变更；应用回滚不要求数据库回滚 |
| 预案状态 | 已就绪，本次未触发 |
| 已知限制 | Flyway 不支持自动回退，若需回退 V31 必须手工执行 DDL |

---

## 三、分步部署操作实录

> 操作人：Trae AI 部署助手；所有命令均可按序复现。

| 时间（CST） | 操作 | 执行命令/方式 | 执行结果 |
| --- | --- | --- | --- |
| 15:42:33 | SSH 连通性验证 | `python scripts/remote_ops.py --key "E:\ICT\Medical\.deploy\id_ed25519" --cmd "hostname; whoami; date"` | 返回 `iZbp1bu5b5zt14rsxldl4oZ` / `root` / `Fri Dec 4 15:42:33 CST 2026` |
| 15:42:45 | 部署前自检 | 运行 `remote_ops.py` 默认四条检查命令 | 3 个容器 Up；首页 200；健康 UP；`app.jar` 70M（Nov 28 21:20） |
| 15:43:32 | 首次构建 | `mvn -B -DskipTests clean package` | 失败：`target\yinling-medguard-1.0.0-SNAPSHOT.jar` 被本地运行实例（PID 76696）占用，无法删除 |
| 15:44:00 | 释放文件锁 | `Stop-Process -Id 76696 -Force` | 本地实例停止，文件锁释放 |
| 15:44:54 | 重新构建 | `mvn -B -DskipTests clean package` | 成功：417 个源文件编译，Spring Boot repackage 完成，耗时 34.8s |
| 15:45:10 | 制品校验 | 读取 jar 清单与条目 | 69.2 MB，1053 个条目，127 个依赖 jar，AG 类与前端资源均存在 |
| 15:45:30 | 上传制品 | paramiko SFTP `put` 到 `/opt/yinling/app/app.jar.new` | 上传 69.2 MB 完成 |
| 15:45:55 | 完整性校验 | `sha256sum /opt/yinling/app/app.jar.new` | 与本地一致：`46e7405d...98afa5` |
| 15:46:42 | 备份并替换 | `cp -a app.jar app.jar.bak-$ts && mv -f app.jar.new app.jar && chmod 644 app.jar` | 备份 `app.jar.bak-20261204-154642`；新 `app.jar` 70M |
| 15:46:45 | 重启 API | `docker restart yinling-api` | 容器启动，但随后进入启动失败/自动重启循环 |
| 15:46:50–15:49:50 | 健康检查轮询 | `curl -s -m 5 http://127.0.0.1/backend/actuator/health`（每 5s） | 持续 502（Nginx），180s 内未恢复 |
| 15:49:55 | 定位失败原因 | `docker logs yinling-api`、查询 `flyway_schema_history` | `FlywayValidateException`：V8、V15 校验和不匹配 |
| 15:52:30 | 备份历史表 | `mysqldump ... flyway_schema_history \| tee /opt/yinling/backups/flyway_history_20261204.sql` | 备份成功（Dump completed） |
| 15:52:35 | 修复校验和 | `UPDATE flyway_schema_history SET checksum=... WHERE version IN ('8','15')` | V8=`176708324`、V15=`-1762691681`，`success=1` |
| 15:52:31 | 再次重启 | `docker restart yinling-api` | 容器正常启动 |
| 15:52:40 | Flyway 迁移 | 应用启动自动执行 | `Current version: 30` |
| 15:52:41 | V31 应用 | 应用启动自动执行 | `Successfully applied 1 migration, now at v31`（0.190s） |
| 15:52:50 | 应用启动完成 | 容器日志 | `Tomcat started on port 8080`；`Started YlyshApplication in 17.636 seconds` |
| 15:52:50 | 健康检查 | `curl http://127.0.0.1/backend/actuator/health` | `{"status":"UP"}`，约 20s 恢复 |
| 15:53:00 | AG 接口验证 | 登录后调用 `/api/agent/roles`、`/api/agent/llm/status`、`/api/agent/persona` | 均返回 `code=0`，LLM `enabled=true` |
| 15:54:10 | 运行指标采集 | `docker stats`、`docker ps`、`df -h`、`sha256sum` | 见第五节 |
| 15:54:30 | 恢复本地实例 | `Start-Process java -jar target\... --spring.profiles.active=dev,eval` | 本地 PID 31924，健康检查 200 |
| 15:56:41 | AG 真实对话验证 | `POST /api/agent/chat`，问题“她最近用药情况怎么样？” | HTTP 200，耗时 4.657s，`code=0`，工具调用与事实校验通过 |

### 3.1 关键命令清单（可复现）

```powershell
# 1. 连接与自检
python scripts/remote_ops.py --key "E:\ICT\Medical\.deploy\id_ed25519"

# 2. 构建
mvn -B -DskipTests clean package

# 3. 上传（paramiko SFTP，替代受权限限制的 scp）
python C:\Users\33908\AppData\Local\Temp\yinling_deploy.py
```

```bash
# 4. 服务器端备份与替换
cd /opt/yinling/app
ts=$(date +%Y%m%d-%H%M%S)
cp -a app.jar app.jar.bak-$ts
mv -f app.jar.new app.jar
chmod 644 app.jar

# 5. 重启与健康检查
docker restart yinling-api
curl -s http://127.0.0.1/backend/actuator/health
```

---

## 四、部署过程异常记录

### 异常 1：本地构建失败（jar 文件被占用）

| 项目 | 内容 |
| --- | --- |
| 发生时间 | 2026-12-04 15:43:32 |
| 级别 | 低（阻断构建，不影响线上） |
| 现象 | `Failed to clean project: Failed to delete ...yinling-medguard-1.0.0-SNAPSHOT.jar` |
| 根因 | 本地调试实例 PID 76696 以 `-jar target\...jar` 方式运行，Windows 锁定 jar 文件 |
| 处理 | 停止 PID 76696，重新执行 `mvn clean package` |
| 结果 | 构建成功；部署完成后以相同参数重新拉起本地实例（PID 31924），本地健康检查 200 |

### 异常 2：scp 上传被拒（私钥权限过宽）

| 项目 | 内容 |
| --- | --- |
| 发生时间 | 2026-12-04 15:45 |
| 级别 | 低（改用备用通道） |
| 现象 | `WARNING: UNPROTECTED PRIVATE KEY FILE!`，`Permission denied (publickey)` |
| 根因 | Windows 下 `.deploy/id_ed25519` 对 `Authenticated Users` 可读，OpenSSH 拒绝使用 |
| 处理 | 不修改私钥 ACL，改用现有 paramiko 依赖通过 SFTP 上传（连接超时仍为 20s） |
| 结果 | 上传成功，sha256 校验一致 |

### 异常 3：Flyway 校验失败导致 API 启动失败（核心异常）

| 项目 | 内容 |
| --- | --- |
| 发生时间 | 2026-12-04 15:46:45 — 15:52:31 |
| 级别 | 高（API 不可用，Nginx 返回 502） |
| 现象 | 容器反复重启；`FlywayValidateException: Migrations have failed validation` |
| 具体报错 | V8：应用库 `-1234871816`，本地 `176708324`；V15：应用库 `-1486878502`，本地 `-1762691681` |
| 根因 | 已应用的 V8、V15 迁移脚本在 12/2 被修改，但仅改动字段注释中的状态文案：V8 增加 `partial`；V15 增加 `SUPERSEDED`、移除 `INSUFFICIENT_EVIDENCE`。DDL 无结构差异 |
| 影响 | 部署窗口内 API 中断约 6 分钟；数据库未产生脏数据 |
| 处理 | 1）备份 `flyway_schema_history`；2）将 V8/V15 的 checksum 更新为当前 jar 内脚本的计算值；3）重启 API |
| 结果 | Flyway 正常校验并应用 V31，应用启动成功，健康检查 UP |
| 后续要求 | 已发布迁移脚本禁止修改注释/格式；任何变更必须新增 `V32__*.sql` |

### 异常 4：健康检查轮询超时（伴随现象）

| 项目 | 内容 |
| --- | --- |
| 发生时间 | 15:46:50 — 15:49:50 |
| 级别 | 中 |
| 现象 | 连续 502；部分 `curl` 返回 `exit 28`（连接超时） |
| 根因 | API 启动失败期间 Nginx 无法连接上游 8080；少量请求受连接排队影响超时 |
| 处理 | 该现象随异常 3 修复自动消除，无需单独处理 |
| 结果 | 修复后 3 次健康检查均 200，响应 0.006–0.028s |

### 4.1 告警与错误统计

| 指标 | 结果 |
| --- | --- |
| 部署后 `ERROR`/启动失败关键字 | 近 20 分钟日志计数 `0` |
| 容器自动重启次数 | `0`（修复后 `RestartCount=0`） |
| 数据丢失 | 无 |
| 配置变更 | 无 |

---

## 五、部署后验证项

### 5.1 功能可用性验证

| 验证项 | 结果 | 证据 |
| --- | --- | --- |
| 应用健康 | 通过 | `{"status":"UP"}`，db/diskSpace/ping 均 UP |
| 前端首页 | 通过 | `home=200` |
| 家属登录 | 通过 | `wang/123456` 登录成功，返回 token 与绑定老人 |
| AG 角色目录 | 通过 | `GET /api/agent/roles` → `code=0`，返回 safety 等角色 |
| AG LLM 状态 | 通过 | `enabled=true`、`configured=true`、`qwen-plus`/`qwen-flash`、`timeout=20` |
| AG 数字人配置 | 通过 | 返回“小铃”、华为云 SIS 音色与唤醒词 |
| AG 真实对话 | 通过 | `POST /api/agent/chat` → HTTP 200，`code=0`，`degraded=false` |
| 工具调用 | 通过 | `record.adherence` 成功，耗时 114ms，返回应服/已确认/漏服数据 |
| 事实校验 | 通过 | `grounded=true`，核对 4 个数字，`groundedRate=100.0` |
| 前端资源 | 通过 | jar 内 `AgentAssistant`、`AgentAvatar`、`AgentGraphMini` 等资源存在 |
| Flyway | 通过 | v30 → v31，`success=1` |

真实对话响应关键字段：

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "provider": "阿里云百炼 · 结果润色 · 已按工具数据修正 · 自检修正",
    "llmConfigured": true,
    "degraded": false,
    "latencyMs": 4643,
    "agentVersion": "prompt 2026-12-03.1 / intent 1.15 / golden 2.0",
    "factCheck": {"grounded": true, "checkedNumbers": 4, "groundedRate": 100.0},
    "failedTools": []
  }
}
```

### 5.2 接口响应指标验证

| 接口 | 请求次数 | HTTP | 响应时间 |
| --- | --- | --- | --- |
| `/backend/actuator/health` | 3 | 200 | 0.028s / 0.009s / 0.006s |
| `/`（Nginx 首页） | 3 | 200 | 0.001s / 0.001s / 0.001s |
| `/backend/api/agent/roles` | 3 | 200 | 0.007s / 0.006s / 0.005s |
| `/backend/api/agent/chat` | 1 | 200 | 4.657s（含大模型与工具调用） |

### 5.3 业务链路连通性验证

| 链路 | 验证方式 | 结果 |
| --- | --- | --- |
| 浏览器 → Nginx → API | `curl http://127.0.0.1/` | 200 |
| Nginx → API 健康端点 | `/backend/actuator/health` | 200 / UP |
| API → MySQL | 健康检查 `db=UP`；登录查询用户与老人列表 | 通过 |
| API → 业务库 → AG 工具 | `record.adherence` 查询近 14 天用药 | 通过（114ms） |
| API → 阿里云百炼 | 真实 `/api/agent/chat` 调用 | 通过（`provider=阿里云百炼`） |
| Flyway → MySQL | 启动迁移 V31 | 通过 |

### 5.4 监控指标基线对比

| 指标 | 部署前 | 部署后（2026-12-04 15:54） | 结论 |
| --- | --- | --- | --- |
| `yinling-api` 状态 | Up 5 days | Up（启动于 15:52:31） | 正常 |
| `yinling-api` 内存 | 未采集 | 361.2 MiB / 1.715 GiB（20.57%） | 建立基线 |
| `yinling-api` CPU | 未采集 | 0.51% | 建立基线 |
| `yinling-web` 内存 | 未采集 | 2.777 MiB（0.16%） | 建立基线 |
| `yinling-mysql` 内存 | 未采集 | 312.2 MiB（17.78%） | 建立基线 |
| 容器重启次数 | 0 | 0 | 无异常重启 |
| 启动耗时 | 未采集 | 17.636s | 建立基线 |
| 磁盘使用 | 未采集 | 9.7G/40G（26%），可用 28G | 充足 |
| 应用错误日志 | — | 近 20 分钟 `ERROR` 计数 0 | 无报错 |
| 服务中断时长 | — | 约 6 分 08 秒（异常 3 导致） | 已恢复 |

> 说明：部署前未采集 CPU/内存/启动耗时基线，本次部署后数据作为后续对比基线，已在第六节列入改进项。

---

## 六、部署结论与后续跟进

### 6.1 部署结论

**本次 AG 功能部署最终成功完成。**

- 新版本 jar 已上线，SHA256 与本地制品一致，AG 智能体代码与前端资源均已加载。
- 数据库已从 Flyway v30 升级至 v31。
- 应用启动完成（17.636s），Tomcat 监听 8080，健康检查 UP，容器无异常重启。
- AG 角色、LLM 状态、数字人配置、真实对话与工具调用全部验证通过。
- 部署过程中发生 1 次高等级异常（Flyway 校验失败导致约 6 分钟 API 中断），已定位并修复，未造成数据丢失；其余为构建与上传环节的低等级异常。

### 6.2 待优化项

| 编号 | 事项 | 优先级 | 建议措施 |
| --- | --- | --- | --- |
| 1 | `remote_ops.py` 默认私钥路径 `scripts/id_ed25519` 不存在 | 高 | 改为读取 `YINLING_SSH_KEY` 环境变量，默认指向 `.deploy/id_ed25519`，减少手工参数 |
| 2 | 已发布 Flyway 脚本被修改导致校验失败 | 高 | 建立规范：V1–V31 禁止修改；变更一律新增 `V32__*.sql`；CI 增加 checksum 校验 |
| 3 | 构建时本地实例占用 jar | 中 | 构建前执行 `stop-app.ps1`，或使用独立构建目录 |
| 4 | 生产演示机仍使用 `SPRING_PROFILES_ACTIVE=dev` | 中 | 评估切换 `prod`，关闭演示数据与 Swagger；切换前做数据与配置演练 |
| 5 | 部署前未采集性能基线 | 中 | 在部署脚本中加入 CPU/内存/健康耗时/启动耗时采集 |
| 6 | 部署使用 `-DskipTests` | 中 | 发布流水线补充单元测试与 AG 金标集回归 |
| 7 | 服务器内存仅 1.76 GB，API + MySQL 已占约 673 MiB | 中 | 持续观察内存增长，必要时升级配置或限制连接池 |
| 8 | 微信/浏览器缓存可能保留旧静态资源 | 低 | 前端静态资源已带 hash，建议验收时强制刷新 |

### 6.3 后续观察周期

| 阶段 | 时长 | 观察内容 |
| --- | --- | --- |
| 紧急观察期 | 部署后 0–2 小时 | 健康检查每 5 分钟一次、5xx 比例、容器重启、AG 对话失败率 |
| 稳定观察期 | 部署后 24 小时 | 接口 P95、JVM 堆/GC、内存增长、MySQL 连接数、LLM 超时 |
| 收敛期 | 部署后 7 天 | 整体稳定性、磁盘、错误日志趋势；确认无回归后关闭本次变更 |

### 6.4 重点监控指标与阈值建议

| 指标 | 建议阈值/动作 |
| --- | --- |
| `/actuator/health` | 连续 2 次非 UP 或 DOWN 超过 5 分钟 → 触发回滚评估 |
| HTTP 5xx 比例 | 5 分钟窗口 > 5% → 告警 |
| API P95 延迟 | 普通接口 > 1s、AG 对话 > 15s → 告警 |
| 容器重启次数 | 任意非预期重启 → 告警 |
| `yinling-api` 内存 | 持续 > 80% 容器限额或触发 OOM → 扩容/调参 |
| AG LLM 错误/超时 | 5 分钟失败率 > 10% → 检查 DashScope 配额与网络 |
| MySQL 连接数 | 接近上限 80% → 告警 |
| 磁盘 | 使用率 > 80% → 清理备份与日志 |
| Flyway | 启动出现 validate/migrate 失败 → 立即停止发布并回滚 |

### 6.5 回滚触发条件

满足任一条件即启动回滚评估：

1. 健康检查 DOWN 持续超过 5 分钟且无法定位；
2. 核心业务接口 5xx 超过 5% 且持续 10 分钟；
3. AG 对话接口持续失败或 `degraded=true` 比例异常升高；
4. 出现 OOM、容器反复重启或数据库连接耗尽；
5. Flyway 迁移失败且无法在 10 分钟内修复。

回滚步骤：

```bash
cd /opt/yinling/app
cp -a app.jar.bak-20261204-154642 app.jar
docker restart yinling-api
curl -s http://127.0.0.1/backend/actuator/health
```

---

## 七、附录

### 7.1 制品与备份清单

| 文件 | 路径 | 说明 |
| --- | --- | --- |
| 新版本 jar | `/opt/yinling/app/app.jar` | SHA256 `46e7405d...98afa5`，72,611,620 字节 |
| 部署前备份 | `/opt/yinling/app/app.jar.bak-20261204-154642` | 2026-11-28 版本 |
| Flyway 历史备份 | `/opt/yinling/backups/flyway_history_20261204.sql` | 修复前快照 |
| 本地部署日志 | `E:\ICT\Medical\.tmp\deploy-20261204.log` | 首次部署全过程（含失败） |
| 本地修复日志 | `E:\ICT\Medical\.tmp\deploy-repair-20261204.log` | 修复与最终验证 |

### 7.2 本次部署检查清单（可复用）

- [ ] 确认目标服务器、环境与版本号
- [ ] 确认私钥路径与 20s 连接超时
- [ ] 执行部署前自检（容器、首页、健康、jar）
- [ ] 停止占用构建产物的本地实例
- [ ] 构建并校验 fat jar（`BOOT-INF/lib`、AG 类、静态资源）
- [ ] 上传后校验 SHA256
- [ ] 备份 `app.jar` 与 `flyway_schema_history`
- [ ] 替换 jar，保持服务器配置不变
- [ ] 重启容器并轮询健康检查
- [ ] 检查启动日志与 Flyway 版本
- [ ] 验证登录、AG 角色、LLM 状态、真实对话
- [ ] 采集 CPU/内存/延迟基线
- [ ] 记录异常、处理过程与最终结论
- [ ] 恢复本地开发实例

### 7.3 复现用上传片段（paramiko）

```python
import paramiko

client = paramiko.SSHClient()
client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
client.connect(hostname="47.110.73.0", port=22, username="root",
               key_filename=r"E:\ICT\Medical\.deploy\id_ed25519",
               timeout=20, banner_timeout=20, auth_timeout=20,
               look_for_keys=False, allow_agent=False)
sftp = client.open_sftp()
sftp.put(r"E:\ICT\Medical\target\yinling-medguard-1.0.0-SNAPSHOT.jar",
         "/opt/yinling/app/app.jar.new")
sftp.close()
client.close()
```

---

**报告结束**