# 生产环境完整同步部署与全链路验证报告

- 执行时间：2026-12-05 04:47 – 04:55 CST
- 发布编号：`20261205-045351`
- 目标环境：`47.110.73.0` / `/opt/yinling` / Docker Compose
- 同步内容：当前工作区最新功能（语音交互智能体升级及既有全部业务模块）
- 执行结论：**同步完成，生产环境与本地最新制品一致，全链路验证通过**

---

## 一、执行摘要

| 项目 | 结果 |
| --- | --- |
| 本地最终验证 | 后端 738 项全量测试通过 + 语音回归 14 项通过；前端 214 项通过 |
| 后端制品 | `yinling-medguard-1.0.0-SNAPSHOT.jar`（69.3 MB） |
| jar SHA256 | `1e7db746cad12264be27552fb6debdbf5d72a2b91e5840d6ac86edfc30b4e34d` |
| 前端制品 | `dist`（index 与关键 chunk 哈希已逐一比对） |
| 源码快照 | `source-snapshot-20261205.tar.gz`（6.24 MB，1134 个条目） |
| 源码快照 SHA256 | `ebb974f456ceaee25b25c287bad1aad4c12862ffe846f07284a6394a2266f2fc` |
| 发布归档目录 | `/opt/yinling/releases/20261205-045351` |
| 容器实例 | 3 个（api / mysql / web），全部 Running |
| 健康检查 | `{"status":"UP"}` |
| 端到端验证 | 40 项断言全部通过（0 失败） |
| 错误日志 | 重启后 `ERROR` / `Exception` / `OOM` 计数 0 |
| 5xx 指标 | 0 |
| 公网访问 | 首页 200、健康检查 200、前端新资源 200 |

---

## 二、本地最终验证

### 2.1 后端

| 验证项 | 命令 | 结果 |
| --- | --- | --- |
| 全量测试与打包 | `mvn clean package` | 738 项通过，0 失败 / 0 错误 / 2 跳过 |
| 语音链路回归 | `mvn -Dtest=VoiceCommandParserTest,VoiceCommandServiceTest,VoiceCommandCoverageTest test` | 14 项通过 |
| 编译 | 已包含在 package 过程 | 通过 |

覆盖内容：

- 语音指令规范化、唤醒词/同音字、中文数字、控制指令；
- 语音目录对 33 个页面与 94 项能力说法的覆盖；
- 语音到 `record.adherence`、`plan.create`、`reminder.send`、`dose.mark`、`geofence.save`、`followup.create` 等工具的映射；
- 既有业务模块、安全边界、事实校验与异常处理回归。

### 2.2 前端

| 验证项 | 命令 | 结果 |
| --- | --- | --- |
| 生产构建 | `npm run build` | 成功，2473 个模块完成转换 |
| 单元测试 | `npm test` | 29 个测试文件 / 214 项全部通过 |

构建产物关键哈希：

| 文件 | SHA256 |
| --- | --- |
| `dist/index.html` | `5b0949ae5049ad11360e8406e68725e0501e8c31b6bab3c824827c85ef574f54` |
| `dist/assets/AgentAssistant-CmBro0_-.js` | `a4fb69e34f5e5f99062594e902645ccd7ba2123bc0249921c651b358eaf96480` |
| `dist/assets/useSpeech-D_vbg1xr.js` | `1b352a40a9b7075c1ef34befdc350c4fab2644bf201e921ae0afc429219b9eb8` |

---

## 三、云端运行环境对齐

### 3.1 运行时版本

| 组件 | 本地 | 云服务器 | 结论 |
| --- | --- | --- | --- |
| Java | OpenJDK 17.0.2 | OpenJDK 17.0.21（容器内） | 主版本一致 |
| Node.js | v24.15.0（仅构建） | 不安装（运行面无需） | 不影响运行 |
| npm | 11.12.1（仅构建） | 不安装 | 不影响运行 |
| MySQL | 项目基线 MySQL 8 | MySQL 8.0.46 | 兼容 |
| Nginx | 生产配置 | nginx/1.27.5 | 与镜像一致 |
| Docker Compose | — | v2.27.1 | 满足要求 |

说明：云服务器只运行 Java 应用与静态资源，不需要 Node/npm；前端已在本机构建为静态产物，避免在生产机安装构建工具链。

### 3.2 环境变量

以“是否存在”方式核验，未输出任何密钥内容：

| 变量 | 状态 |
| --- | --- |
| `DB_URL` | SET |
| `DB_USERNAME` | SET |
| `DB_PASSWORD` | SET（49 字符） |
| `JWT_SECRET` | SET（65 字符） |
| `LOG_FILE` | SET |
| `APP_CORS_ALLOWED_ORIGINS` | SET |
| `IOT_SIGNATURE_REQUIRED` | SET |
| `SWAGGER_ENABLED` | SET |
| `AGENT_LLM_ENABLED` | SET |
| `AGENT_LLM_API_KEY` | SET（117 字符） |
| `AGENT_MEMORY_PATH` | SET |
| `HUAWEI_AK` / `HUAWEI_SK` / `HUAWEI_PROJECT_ID` | EMPTY（预期，浏览器 ASR 降级） |

### 3.3 目录与权限

| 目录 | 处理 |
| --- | --- |
| `/opt/yinling/app` | 755，jar 644 |
| `/opt/yinling/web` | 755，dist 可读 |
| `/opt/yinling/model` | 755，模型文件可读 |
| `/opt/yinling/sql` | 707 → **755**（收紧其他用户写权限，MySQL 只读挂载不受影响） |
| `/data`、`/data/logs` | 755，可写 |
| `/data/voice`、`/data/tts` | **缺失 → 已创建**，755，写入测试通过 |

### 3.4 配置一致性

| 配置 | 本地 SHA256 | 生产 SHA256 | 结论 |
| --- | --- | --- | --- |
| `nginx.conf` | `fc2b0a33…` | `fc2b0a33…` | 完全一致 |
| `risk-model.json` | `866416d4…` | `866416d4…` | 完全一致 |
| `docker-compose.yml` | `215e797d…` | `c457016f…` | 仅少一行注释，无功能差异 |

`docker compose config -q` 校验通过。

---

## 四、安全传输与文件清单

### 4.1 传输方式

- 使用 SSH 密钥 `id_ed25519`；
- `scp` 传输时启用 `StrictHostKeyChecking=yes` 与 `known_hosts` 校验；
- 未使用明文密码或临时开放端口。

### 4.2 源码快照

| 项目 | 结果 |
| --- | --- |
| 文件 | `source-snapshot-20261205.tar.gz` |
| 大小 | 6.24 MB |
| 条目数 | 1134 |
| 解压后文件数 | 1039 |
| SHA256 | `ebb974f456ceaee25b25c287bad1aad4c12862ffe846f07284a6394a2266f2fc` |
| 远端路径 | `/opt/yinling/releases/20261205-045351/source-snapshot.tar.gz` |

已排除：

- `.git`、`.idea`、`.trae`、`.workbuddy`；
- `node_modules`、`dist`、`target`、各种 `dist-run*` 预览目录；
- `logs`、`data`、`.tmp`、`release`、`发布材料`；
- 本地配置 `.env`、`ylysh-web/.env.local`、`config/application-dev.yml`；
- SSH 私钥 `id_ed25519`；
- `*.zip`、`*.log`。

校验结果：快照内 `node_modules` / `target` / `dist` / `.env` / 私钥 / 日志匹配数为 **0**。

### 4.3 运行制品

| 制品 | 本地 SHA256 | 生产 SHA256 | 结论 |
| --- | --- | --- | --- |
| `app.jar` | `1e7db746…` | `1e7db746…` | 完全一致 |
| `dist/index.html` | `5b0949ae…` | `5b0949ae…` | 完全一致 |
| `AgentAssistant` chunk | `a4fb69e3…` | `a4fb69e3…` | 完全一致 |
| `useSpeech` chunk | `1b352a40…` | `1b352a40…` | 完全一致 |

---

## 五、云端初始化与服务启动

1. 校验 Docker Compose 配置：`docker compose config -q` 通过；
2. 创建语音运行目录并验证可写：
   - `/data/voice`、`/data/tts`、`/data/logs`；
3. 收敛容器编排：`docker compose up -d --no-recreate`；
4. 容器状态：

| 容器 | 状态 | 镜像 |
| --- | --- | --- |
| `yinling-api` | Running | `eclipse-temurin:17-jre` |
| `yinling-mysql` | Running (healthy) | `mysql:8.0` |
| `yinling-web` | Running | `nginx:1.27-alpine` |

本次为制品同步与配置收敛，未触发额外重启；`yinling-api` 保持 04:47 发布后的运行实例。

---

## 六、全链路功能验证

### 6.1 验证结果

再次执行生产端到端脚本，结果写入：

`/opt/yinling/releases/20261205-045351/e2e-20261205.log`

| 指标 | 结果 |
| --- | --- |
| PASS | 40 |
| FAIL | 0 |
| 退出码 | 0 |

覆盖范围：

- 健康检查、首页、数据库连通；
- 登录、token、绑定老人、当前用户；
- 老人列表、用药计划、剂量看板、风险预测、异常记录、预警；
- 智能体角色、LLM 状态、数字人配置；
- 文本问答、事实校验、诊断类安全拒答；
- 语音状态、语音目录、语音问答、语音导航、帮助/重复/空输入/唤醒词；
- 语音写操作生成待确认动作、语音取消撤销；
- 非法老人数据、未登录 401、非法 JSON。

### 6.2 数据读写验证

- 登录成功并返回绑定老人；
- 用药计划、剂量看板、风险与预警数据可正常读取；
- 语音「提醒她吃药」生成 `pendingAction`，未直接执行；
- 语音「取消」返回“已取消这次操作”，`pendingAction=null`，无副作用残留。

### 6.3 公网用户侧验证（同步后复测）

| 地址 | 状态 | 响应时间 |
| --- | --- | --- |
| `http://47.110.73.0/` | 200 | 85 ms |
| `/backend/actuator/health` | 200 | 86 ms |
| `/assets/AgentAssistant-CmBro0_-.js` | 200 | 65 ms |

---

## 七、日志与监控

| 检查项 | 结果 |
| --- | --- |
| API `ERROR` / `Exception` / `OOM`（同步后） | 0 |
| 5xx Prometheus 序列 | 0 |
| 健康检查 | UP |
| 容器重启 / OOM | 无 |
| 资源 | API CPU 0.64%，内存 358.8 MiB（20.43%）；MySQL 214.1 MiB；Nginx 3.18 MiB |

既有 WARN 仍为：

- 社区工单 SLA 超时/重派；
- 华为云 AK/SK 未配置；
- 验证脚本故意构造的非法 JSON 与非法老人访问；
- 风险模型特征 11/15 的既有提示。

以上均非本次同步引入，且不影响核心功能。

---

## 八、版本留存与回滚

### 8.1 版本归档

`/opt/yinling/releases/20261205-045351/` 包含：

| 文件 | 说明 |
| --- | --- |
| `source/` | 解压后的完整源码快照（1039 个文件） |
| `source-snapshot.tar.gz` | 源码快照压缩包 |
| `app.jar` | 本次运行 jar（硬链接，保留旧版本） |
| `web-dist.tar.gz` | 本次前端制品归档 |
| `docker-compose.yml` | 生产编排 |
| `nginx.conf` | 生产 Nginx 配置 |
| `risk-model.json` | 风险模型 |
| `sql/` | 生产初始化 SQL |
| `REVISION` | 版本、时间、哈希、环境说明 |
| `SHA256SUMS` | 归档文件校验和 |
| `e2e-20261205.log` | 端到端验证原始日志 |

`releases/current` 已指向本次发布目录。

### 8.2 回滚

```bash
cd /opt/yinling/app
cp -a app.jar.bak-20261205-044726 app.jar
cd /opt/yinling/web
rm -rf dist
cp -a dist.bak-20261205-044726 dist
docker restart yinling-api
```

旧版本 jar SHA256：

`e39a826db5560fe3a8986f4fdaf99ac466cba796022ebb764f89cdbb9a906272`

---

## 九、已知限制

1. **华为云 ASR/TTS 未启用**
   - `HUAWEI_AK`、`HUAWEI_SK`、`HUAWEI_PROJECT_ID` 为空；
   - 当前语音能力使用浏览器 Chrome/Edge 识别，文本语音指令、语音导航、语音写操作确认均正常；
   - 若要启用设备端云端识别，需要同时在 `.env` 与生产 `docker-compose.yml` 的 `api.environment` 中补充上述变量后重启。

2. **前端构建 Node 版本**
   - 本地构建使用 Node 24，Dockerfile 基准为 Node 20；
   - 本次部署使用已通过 214 项测试的静态产物，运行面无 Node 依赖；后续如需完全复现，可使用 Node 20 重建。

3. **风险模型特征不完整**
   - 11/15 维，缺少 `heartAlert7`、`fall7`、`nightBox7`、`photoMismatch14`；
   - 不影响本次同步，建议后续重训。

4. **外部告警未接入**
   - Prometheus 指标可用，但未配置 Alertmanager；
   - 当前“无告警”结论基于指标与日志核验。

---

## 十、结论

本次同步已完成：

- 本地全量测试与前端测试通过；
- 源码快照、后端 jar、前端 dist 均通过 SSH 密钥安全上传并完成 SHA256 比对；
- 云端运行环境、环境变量、目录权限已核验并补齐语音目录；
- 容器编排收敛为 3 个 Running 实例，健康检查 UP；
- 40 项端到端断言全部通过，数据读写正常；
- 无 ERROR/Exception 日志、无 5xx、公网访问正常；
- 版本信息、校验和、源码快照与验证日志已完整留存。

**云服务器当前运行的功能与本地最新版本一致，生产环境稳定可用。**