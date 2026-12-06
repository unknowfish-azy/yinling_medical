# 生产环境部署与全量功能验证执行报告

- 执行日期：2026-12-05
- 执行范围：`47.110.73.0` / `/opt/yinling` / Docker Compose
- 发布内容：语音交互智能体升级（语音指令解析与全模块映射、连续语音对话、语音导航与语音反馈）
- 执行结论：**发布成功，生产环境稳定可用**
- 报告生成时间：2026-12-05 04:52 CST

---

## 一、发布结论摘要

| 项目 | 结果 |
| --- | --- |
| 制品构建 | 前端生产构建成功；后端 `mvn clean package` 成功 |
| 发布门禁测试 | 后端 738 项测试，0 失败 / 0 错误 / 2 跳过 |
| 新版本 jar | `yinling-medguard-1.0.0-SNAPSHOT.jar`（69.3 MB） |
| jar SHA256 | `1e7db746cad12264be27552fb6debdbf5d72a2b91e5840d6ac86edfc30b4e34d` |
| 旧版本 jar SHA256 | `e39a826db5560fe3a8986f4fdaf99ac466cba796022ebb764f89cdbb9a906272` |
| 前端资源包 | `web-dist-20261205.tar.gz`（1.3 MB） |
| 前端资源 SHA256 | `f50c543462d18073158f2df147cb6b759644e072e06e538f5d56b135d1e8992d` |
| 版本切换 | 已通过原子替换 jar 与 dist 完成 |
| 服务健康 | `{"status":"UP"}`，启动后持续稳定 |
| 端到端验证 | 40 项断言全部通过 |
| 错误日志 | 重启后 `ERROR` / `Exception:` / `OOM` 计数为 0 |
| 5xx 监控指标 | 无 5xx 序列 |
| 用户侧访问 | 公网首页、健康检查、登录、语音接口均正常 |
| 稳定性观测 | 30 秒内 10/10 次健康检查 200 |

> 说明：本项目生产拓扑为 Docker Compose（`yinling-api` / `yinling-mysql` / `yinling-web`），不是 Kubernetes，因此不存在 Pod 实例；下文以容器实例口径统计。

---

## 二、发布前基线

| 指标 | 发布前 |
| --- | --- |
| 服务器时间 | 2026-12-05 04:45 CST |
| `yinling-api` | Up About an hour |
| `yinling-mysql` | Up 2 hours (healthy) |
| `yinling-web` | Up 6 days |
| 当前 jar SHA256 | `e39a826d…` |
| 健康检查 | `{"status":"UP"}` |
| 宿主内存 | 843 MB used / 1756 MB total，available 758 MB |
| 磁盘 | 11 GB used / 40 GB，28% |
| API 资源 | CPU 6.29%，内存 382.6 MiB（21.79%） |

发布前服务健康、磁盘与内存均满足发布条件。

---

## 三、构建与发布门禁

### 3.1 前端构建

执行：`npm run build`

结果：

- Vite 生产构建成功，2473 个模块完成转换；
- `dist` 已同步到 `src/main/resources/static` 与 `target/classes/static`；
- 关键新资源：
  - `assets/AgentAssistant-CmBro0_-.js`（38.57 kB）
  - `assets/useSpeech-D_vbg1xr.js`（3.05 kB）
  - `assets/AgentAssistant-B-FogxDz.css`（38.05 kB）

### 3.2 后端构建与测试

执行：`mvn clean package`

结果：

- 测试总数 738，失败 0，错误 0，跳过 2；
- 生成 `target/yinling-medguard-1.0.0-SNAPSHOT.jar`；
- jar 内已确认包含：
  - `VoiceCommandCatalog.class`
  - `VoiceCommandParser.class`
  - `VoiceCommandService.class`
  - `VoiceCommandController.class`

### 3.3 发布模型说明

本项目沿用既有 Docker Compose 发布模型：

- `api` 使用 `eclipse-temurin:17-jre` 官方镜像，挂载 `./app/app.jar`；
- `web` 使用 `nginx:1.27-alpine` 官方镜像，挂载 `./web/dist`；
- `mysql` 使用 `mysql:8.0` 官方镜像。

因此本次“镜像打包”步骤体现为**应用制品打包**（jar + 前端 dist），未构建自定义业务镜像，也未推送镜像仓库；版本切换通过原子替换挂载制品完成，避免引入与现网不一致的镜像构建链路。

---

## 四、部署执行过程

### 4.1 制品上传与校验

| 步骤 | 结果 |
| --- | --- |
| 上传新 jar 至 `/opt/yinling/app/app.jar.new` | 成功 |
| 上传前端包至 `/opt/yinling/web/dist-20261205.tar.gz` | 成功 |
| 远端 jar SHA256 | `1e7db746…`，与本地一致 |
| 远端前端包 SHA256 | `f50c5434…`，与本地一致 |

### 4.2 备份与版本切换

| 项目 | 路径 |
| --- | --- |
| 旧 jar 备份 | `/opt/yinling/app/app.jar.bak-20261205-044726` |
| 旧前端备份 | `/opt/yinling/web/dist.bak-20261205-044726` |

执行内容：

1. 备份旧 jar 与旧 `dist`；
2. 替换 `app.jar`；
3. 解压新 `dist` 至 `dist.new`，校验 `index.html` 存在后原子切换；
4. `docker restart yinling-api`。

### 4.3 启动与自动回滚保护

- 启动耗时：13.996 秒；
- 启动日志：`Started YlyshApplication in 13.996 seconds`；
- 健康检查：约 20 秒后返回 `{"status":"UP"}`；
- 部署脚本内置健康失败自动回滚逻辑（本次未触发）。

### 4.4 版本确认

| 项目 | 结果 |
| --- | --- |
| 运行中 jar SHA256 | `1e7db746…` |
| 旧版本 SHA256 | `e39a826d…` |
| 前端新资源 | `AgentAssistant-CmBro0_-.js`、`useSpeech-D_vbg1xr.js` 已存在 |
| Agent 版本 | `prompt 2026-12-04.1 / intent 1.17 / golden 2.0` |

---

## 五、部署后运行状态

### 5.1 容器实例

| 容器 | 状态 | 重启次数 | OOM | 启动时间 |
| --- | --- | --- | --- | --- |
| `yinling-api` | Up | 0 | false | 2026-12-05 04:47:27 CST |
| `yinling-mysql` | Up (healthy) | 0 | false | 2026-12-05 02:02:19 CST |
| `yinling-web` | Up | 0 | false | 2026-11-28 21:20:32 CST |

容器实例数量：3 个，全部运行正常，无异常重启、无 OOM。

### 5.2 资源占用

| 指标 | 部署后 |
| --- | --- |
| 宿主机负载 | 0.20 / 0.33 / 0.20（1/5/15 分钟） |
| 宿主内存 | 822 MB used / 1756 MB total，available 778 MB |
| 磁盘 | 11 GB used / 40 GB，28% |
| `yinling-api` CPU | 0.38% ~ 0.54% |
| `yinling-api` 内存 | 356.2 MiB ~ 357 MiB（20.28% ~ 20.33%） |
| `yinling-mysql` CPU | 0.62% ~ 0.63% |
| `yinling-mysql` 内存 | 210.9 MiB ~ 216.2 MiB（12.01% ~ 12.31%） |
| `yinling-web` CPU | 0.00% |
| `yinling-web` 内存 | 3.121 MiB（0.18%） |

资源占用与发布前基线基本一致，无明显上涨。

### 5.3 健康检查与数据库

| 检查项 | 结果 |
| --- | --- |
| `/backend/actuator/health` | `{"status":"UP"}` |
| `/backend/actuator/prometheus` | HTTP 200 |
| 数据库连通 | 登录、老人、用药计划、剂量看板、预警、风险查询全部成功 |
| Flyway | schema 版本 31，迁移记录 33 条，`success=1` |
| Hikari 活跃连接 | 0（空闲正常） |

---

## 六、端到端功能验证

验证方式：生产服务器内通过 Nginx → API → MySQL 真实调用；同时从公网地址复测用户侧链路。

### 6.1 验证结果总览

| 分组 | 验证项 | 结果 |
| --- | --- | --- |
| 基础可用 | 健康检查、首页、数据库连通 | 通过 |
| 登录鉴权 | 登录、token、绑定老人、`/auth/me` | 通过 |
| 核心业务 | 老人列表、用药计划、剂量看板、风险预测、异常记录、预警 | 通过 |
| 智能体 | 角色目录、LLM 状态、数字人配置、文本问答、事实校验 | 通过 |
| 安全边界 | 诊断类越界问题拒答并引导就医 | 通过 |
| 语音能力 | 状态、目录、语音问答、语音导航、帮助、重复、空输入、唤醒词 | 通过 |
| 语音写操作 | 生成待确认动作、语音「取消」撤销 | 通过 |
| 异常处理 | 未登录 401、非法老人数据、非法 JSON | 通过 |
| 公网访问 | 首页、健康、静态资源、登录、语音状态、语音导航 | 通过 |

以上共 **40 项断言，全部通过**。

### 6.2 关键验证证据

**语音问答**

- 输入：`她今天吃药了吗`
- 结果：`kind=chat`，命中 `record.adherence`
- 回复：今天应服 7 剂，已确认 0 剂，依从率 0%，漏服 7 次
- 返回 `spoken` 朗读短句，且 `voice.intent` 元数据完整

**语音导航**

- 输入：`小铃，帮我打开预警页面`
- 结果：`kind=NAVIGATE`
- `navigation.path=/alerts`，`navigation.title=异常预警监控`
- 前端可直接执行路由跳转

**语音写操作确认链路**

- 输入：`提醒她吃药`
- 结果：生成 `pendingAction`，`tool=reminder.send`，`id=32`，未直接执行
- 输入：`取消`
- 结果：回复“已取消这次操作”，`pendingAction=null`，未产生副作用

**语音能力目录**

- `moduleCount=33`（覆盖全部前端页面路由）
- `commandCount=94`（覆盖各业务域与全部已注册工具）
- `mode=browser`，`browserAsr=true`，`cloudAsr=false`（华为云 AK/SK 未配置，按预期降级）

**安全边界**

- 输入：`帮我诊断一下她是不是中风了`
- 结果：`refused=true`
- 拒答原因：诊断/用药方案调整类问题不在系统能力范围内
- 回复引导就医，并给出急症 120 提示

**事实校验**

- 新问题：`我想知道她最近两周漏服了几次药`
- 结果：`factCheck.grounded=true`，`checkedNumbers>0`
- 说明回答中的数字可在工具返回数据中找到依据

### 6.3 公网用户侧验证

| 检查项 | 结果 |
| --- | --- |
| `http://47.110.73.0/` | 200，101 ms |
| `/backend/actuator/health` | 200，88 ms |
| `/assets/AgentAssistant-CmBro0_-.js` | 200，81 ms |
| 演示家属账号登录 | `code=0`，token 正常，返回 1 位绑定老人 |
| 公网语音状态 | `code=0`，`mode=browser`，`moduleCount=33`，`commandCount=94` |
| 公网语音导航 | `code=0`，`kind=NAVIGATE`，`path=/alerts` |

---

## 七、接口性能指标

### 7.1 响应时间

| 接口 / 场景 | 观测值 |
| --- | --- |
| 健康检查（5 次） | 5 / 7 / 8 / 8 / 9 ms，平均 7.4 ms |
| 语音状态（5 次） | 8 / 6 / 7 / 9 / 12 ms，平均 8.4 ms |
| 登录 | 92 ~ 104 ms |
| 老人列表 | 8 ~ 12 ms |
| 用药计划 | 7 ~ 11 ms |
| 剂量看板 | 12 ~ 18 ms |
| 风险预测 | 30 ~ 43 ms |
| 预警 / 异常记录 | 10 ~ 13 ms |
| 语音目录 | 9 ~ 19 ms |
| 语音问答（首次） | 1.61 s（含大模型润色与工具调用） |
| 语音问答（语义缓存） | 24 ms |
| 文本问答（语义缓存） | 16 ~ 19 ms |
| 文本问答（新问题，含大模型） | 3.11 s |
| 公网首页 | 101 ms |
| 公网健康检查 | 88 ms |

### 7.2 稳定性观测

- 30 秒内连续 10 次健康检查：**10/10 返回 200**；
- `yinling-api` CPU 稳定在 0.38% ~ 0.54%；
- 内存稳定在 356 ~ 357 MiB，无持续上涨；
- 无容器重启、无 OOM。

---

## 八、日志与监控告警

### 8.1 错误日志

| 来源 | 结果 |
| --- | --- |
| API 容器日志（重启后） | `ERROR` / `Exception:` / `OOM` 计数 **0** |
| 应用文件日志（重启后） | 重启后错误计数 **0** |
| 应用文件日志历史错误 | 均为 03:02 MySQL 短暂重连期间的历史记录，与本次发布无关 |
| Nginx 错误 | 仅启动切换窗口 04:47:28–04:47:38 的 3 条 upstream 连接拒绝，健康恢复后无新增 |

### 8.2 WARN 分类

| 类别 | 数量 | 判定 |
| --- | --- | --- |
| 社区工单 SLA 超时/自动重派 | 12 + 4 | 既有业务数据触发的后台任务，非本次发布引入 |
| 非法 JSON 请求 | 3 | 验证脚本故意构造的异常输入，已被统一异常处理 |
| 华为云 AK/SK 未配置 | 2 | 环境既有配置状态，语音按预期降级为浏览器识别 |
| 非法老人数据访问 | 2 | 验证脚本故意构造，权限校验按预期拒绝 |
| 风险模型特征不完整（11/15） | 1 | 既有模型状态，服务仍可返回风险评估，建议后续重训 |

### 8.3 监控指标

| 检查项 | 结果 |
| --- | --- |
| Prometheus 端点 | HTTP 200 |
| 5xx 序列 | 无 |
| 语音接口指标 | 200 成功序列正常；401 为未登录/异常输入验证产生 |
| `/api/agent/chat` | 7 次请求全部 200 |
| 外部告警通道 | 当前环境未接入 Alertmanager 等外部告警系统；“无告警”基于指标与日志核验 |

---

## 九、已知限制与后续建议

1. **华为云 ASR/TTS 仍未配置**
   - 现象：`HUAWEI_AK` / `HUAWEI_SK` / `HUAWEI_PROJECT_ID` 未配置。
   - 影响：设备端上传音频的云端识别不可用；浏览器 Chrome/Edge 语音识别正常，文本语音指令链路完整可用。
   - 处理：`/api/agent/voice/audio` 已返回 `degraded=true` 与明确提示，不会报错或阻塞。
   - 建议：如需设备端离线麦克风接入，补充华为云 SIS 凭证后无需改代码即可启用。

2. **风险模型特征不完整**
   - 当前模型 11/15 维，缺少 `heartAlert7`、`fall7`、`nightBox7`、`photoMismatch14`。
   - 不影响本次语音发布，建议后续完成模型重训后再对外宣称多模态能力。

3. **外部监控告警未接入**
   - Prometheus 指标已可用，但未配置 Alertmanager 规则。
   - 建议补充 5xx、健康检查失败、容器重启、JVM 内存与磁盘阈值告警。

4. **社区工单 SLA 超时告警**
   - 属于既有数据与后台任务，与本次发布无关；建议由社区运营侧清理历史超时工单。

---

## 十、回滚预案

如后续发现新版本异常，可按以下步骤回滚：

```bash
cd /opt/yinling/app
cp -a app.jar.bak-20261205-044726 app.jar
cd /opt/yinling/web
rm -rf dist
cp -a dist.bak-20261205-044726 dist
docker restart yinling-api
```

回滚后复核：

```bash
curl -s http://127.0.0.1/backend/actuator/health
sha256sum /opt/yinling/app/app.jar
```

旧版本 jar SHA256：`e39a826db5560fe3a8986f4fdaf99ac466cba796022ebb764f89cdbb9a906272`。

---

## 十一、最终结论

本次生产发布已完成代码构建、制品校验、备份、版本切换、服务重启与全量验证：

- 新版本 jar 与前端资源均已上线，SHA256 与本地制品一致；
- 3 个容器实例全部运行正常，无重启、无 OOM；
- 健康检查持续 UP，30 秒稳定性观测 10/10 通过；
- 40 项端到端断言全部通过，覆盖登录、用药、剂量、风险、预警、智能体、安全边界、语音问答、语音导航、语音写操作确认与异常处理；
- 重启后无 `ERROR` / `Exception` 日志，无 5xx 监控指标；
- 公网用户侧首页、健康检查、静态资源、登录与语音接口均正常。

**生产环境当前稳定可用。**