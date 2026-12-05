# 银铃药守 · Yinling MedGuard

> 面向居家养老的适老化用药安全与协同关怀平台
>
> Spring Boot 3.3.5 + JDK 17 + MySQL 8 + Vue 3 + Vite 6

银铃药守是一个面向居家养老场景的照护决策与协同处置平台。系统把语音、照片、位置轨迹与 IoT 时序统一为可追溯的多模态证据，由可解释风险模型与工具编排智能体给出"先关注谁、先做什么"的建议，联动家属与社区完成处置，并将干预结局回写用于评测与模型迭代。

首个落地场景是**居家用药安全**（漏服、错服、重复服药、异常未响应）；同一套机制可扩展到跌倒、走失、静默异常等风险场景。

> **定位边界**：本系统是辅助风险排序与照护决策的工具，不用于疾病诊断，不替代医生判断，也未经过前瞻性临床验证。相关说明见 [`docs/model-evaluation.md`](docs/model-evaluation.md)。

---

## 一、核心能力

| 能力 | 说明 |
| --- | --- |
| 多模态证据链 | 语音 ASR、药盒照片 OCR、位置轨迹、IoT 上报统一归档，证据可追溯 |
| 可解释风险引擎 | 依从性、异常、位置、健康、照护支持等维度 + 个体基线，输出风险分与主要影响因素 |
| 工具编排智能体 | 可插拔工具注册表 + Function Calling 编排，未配置大模型时自动降级为本地规则引擎 |
| 主动巡检 | 定时扫描高风险老人，系统先开口给出风险摘要与快捷处置入口 |
| 协同处置 | 家属转单 → 社区工单 → SLA 时限（15/60/240 分钟）→ 结果回填 |
| 效果评估与进化 | 干预前后对比、双重差分（DID）与倾向得分匹配（PSM）双口径、模型版本与漂移监控 |
| 三端隔离与审计 | 老人端 / 家属端 / 社区端 JWT 隔离，关键操作全量审计，日志脱敏 |
| 华为云能力接入 | SIS 语音合成/识别、OCR 药盒识别、Moderation 内容审核，未配置凭证时自动降级 |
| 知识库与 KMS | 护理知识检索、知识导入、词库与审核台账，支持版本化管理 |

---

## 二、系统架构

```mermaid
flowchart LR
    E[老人端 H5<br/>大字 + 语音] --> N[Nginx / Vite Proxy]
    F[家属 Web<br/>风险看板] --> N
    C[社区工作台<br/>网格员 / 家庭医生] --> N
    N --> A[Spring Boot API<br/>JWT 三端隔离]
    A --> DB[(MySQL 8)]
    A --> AG[照护决策智能体<br/>工具编排 / 规则兜底]
    A --> SSE[SSE 实时事件]
    SSE --> F
    AG --> KB[知识库 / KMS]
    AG --> R[风险引擎]
    A --> HC[华为云 SIS / OCR / Moderation]
    A --> W[异步 Worker<br/>提醒播报 / 任务执行]
    W --> DB
```

### 技术栈

| 层级 | 技术 |
| --- | --- |
| 后端 | Java 17、Spring Boot 3.3.5、MyBatis-Plus 3.5.7、Flyway、HikariCP |
| 数据库 | MySQL 8（utf8mb4） |
| 前端 | Vue 3.5、Vue Router 4、Vite 6、Element Plus、ECharts 6、Three.js |
| 鉴权 | JWT（老人 / 家属 / 社区三端隔离） |
| 云能力 | 华为云 SIS、OCR、Moderation、ModelArts（可选） |
| 大模型 | OpenAI 兼容接口（阿里云百炼等），可关闭并降级 |
| 部署 | Docker Compose、Nginx、华为云 CCE/K8s 清单 |
| 运维 | Python 3 + Paramiko（`scripts/remote_ops.py`） |

---

## 三、角色与功能

| 角色 | 入口 | 主要功能 |
| --- | --- | --- |
| 老人 | 老人端 H5 | 大字界面、语音提醒与确认、拍照上传、SOS、用药记录 |
| 家属 | 家属 Web | 风险看板、服药记录、用药计划、周报、位置轨迹、智能体助手 |
| 社区 | 社区工作台 | 风险名单、工单派发与 SLA、走访任务、紧急事件、通知治理 |
| 管理员 | 管理后台 | 模型中心、效果评估、知识库/KMS、审计日志、设备模拟、大屏 |

---

## 四、目录结构

```text
Medical/
├── src/main/java/com/example/ylysh/     后端源码
│   ├── agent/                            智能体、工具注册、提示词、安全闸门
│   ├── controller/                       REST 接口
│   ├── service/                          业务服务、知识库、模型与评估
│   ├── config/                           JWT、CORS、鉴权拦截器、示例数据
│   └── ...
├── src/main/resources/
│   ├── db/migration/                     Flyway 迁移脚本（V1–V31）
│   ├── knowledge/                        护理知识库与词库
│   ├── evaluation/                       评测集（智能体、OCR、检索）
│   └── application*.yml                  多环境配置
├── ylysh-web/                            前端工程（Vue 3 + Vite）
│   ├── src/                              页面、组件、API、状态
│   ├── tests/                            Vitest 单元测试与视觉基线
│   └── scripts/                          构建产物同步、视觉检查
├── sql/                                  建表、演示数据与增量升级脚本
├── scripts/                              启动、运维、评测、冒烟脚本
├── tools/                                知识库导入与台账校验工具
├── model/                                风险模型文件
├── deploy/huawei-cloud/                  华为云 K8s 部署清单
├── docs/                                 架构、接口、评测、部署与交付文档
├── Dockerfile / docker-compose.yml       容器化构建与编排
└── nginx.conf                            前端静态资源与 /backend 反向代理
```

---

## 五、快速开始

### 5.1 环境要求

| 依赖 | 版本 |
| --- | --- |
| JDK | 17+（`JAVA_HOME` 指向 JDK 17） |
| Maven | 3.9+ |
| MySQL | 8.0+ |
| Node.js | 18+（推荐 20+） |
| npm | 9+ |
| Docker（可选） | 24+，用于 Compose 一键启动 |

### 5.2 准备数据库

```sql
CREATE DATABASE ylysh_db DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
```

- 手动启动时由 **Flyway** 自动执行 `src/main/resources/db/migration/` 下的迁移脚本；
- 需要演示数据时，可执行 `sql/demo_data.sql`、`sql/demo_risk_scenario.sql`。

### 5.3 启动后端

```bash
# 1) 复制配置模板并填写数据库、JWT 等参数
cp scripts/env.example scripts/env
# Windows: Copy-Item scripts\env.example scripts\env

# 2) 构建
mvn -DskipTests package

# 3) 启动（本地演示使用 dev 配置）
APP_PROFILE=dev ./scripts/start-app.sh
# Windows PowerShell:
# $env:APP_PROFILE='dev'; .\scripts\start-app.ps1
```

也可以直接运行 jar：

```bash
java -jar target/yinling-medguard-1.0.0-SNAPSHOT.jar --spring.profiles.active=dev
```

健康检查：`http://127.0.0.1:8080/actuator/health`

配置优先级、退出码与排错说明见 [`docs/runbook-startup.md`](docs/runbook-startup.md)。

### 5.4 启动前端

```bash
cd ylysh-web
npm install
npm run dev        # http://localhost:5173
```

开发服务器会把 `/backend/**` 代理到 `http://localhost:8080`（见 `ylysh-web/vite.config.js`）。

构建与产物同步：

```bash
npm run build      # 构建并同步到后端 static 目录
npm run preview    # 本地预览构建产物
```

### 5.5 Docker Compose 一键启动

```bash
docker compose up -d --build
```

| 服务 | 地址 |
| --- | --- |
| Web（Nginx） | http://localhost |
| API | http://localhost:8080 |
| MySQL | 容器内 `mysql:3306` |

> 根目录 `docker-compose.yml` 默认使用 `dev` 演示配置（空数据库密码），仅用于本地演示。生产环境必须切换到 `prod` 并注入 `JWT_SECRET`、数据库凭据与云服务密钥。

### 5.6 演示账号

演示账号见 `sql/demo_data.sql` 与 [`docs/competition.md`](docs/competition.md)；不同角色的登录入口分别为老人端、家属端、社区端与管理后台。

---

## 六、配置说明

配置来源优先级：**进程环境变量 > `--env-file` 指定文件 > `scripts/env` > 根目录 `.env`**。

| 变量 | 必填 | 说明 |
| --- | --- | --- |
| `APP_PROFILE` | 否 | `dev` / `prod` / `eval`，默认 `prod` |
| `SERVER_PORT` | 否 | 默认 `8080` |
| `DB_HOST` / `DB_PORT` / `DB_NAME` | 二选一 | 拆分式数据库配置 |
| `DB_URL` | 二选一 | 完整 JDBC 串，优先级更高 |
| `DB_USERNAME` / `DB_PASSWORD` | 是 | 数据库账号，禁止提交到仓库 |
| `JWT_SECRET` | prod 必填 | ≥32 位随机串；`openssl rand -base64 48` 生成 |
| `HUAWEI_AK` / `HUAWEI_SK` / `HUAWEI_PROJECT_ID` | 否 | 不配置则语音/OCR 自动降级 |
| `AGENT_LLM_ENABLED` / `AGENT_LLM_*` | 否 | 不配置则智能体使用本地规则引擎 |
| `VOICE_UPLOAD_DIR` / `HUAWEI_TTS_OUTPUT_DIR` | 否 | 录音与语音合成产物目录 |

安全约定：

- `.env`、`scripts/env`、`config/application-dev.yml`、`.deploy/` 已在 `.gitignore` 中，禁止提交真实密钥；
- 生产环境建议由 KMS / Vault / 容器 Secret 注入；
- `JWT_SECRET` 轮换会使已签发 Token 全部失效，需在低峰期执行。

---

## 七、测试与质量

```bash
# 后端单元测试
mvn test

# 前端单元测试（Vitest）
cd ylysh-web && npm test

# 前端视觉回归（需要浏览器环境）
cd ylysh-web && npm run visual:check

# MCP 冒烟、EDA 冒烟、OCR 评测（按需，依赖对应环境）
bash scripts/mcp-smoke.sh
bash scripts/eda-smoke.sh
bash scripts/ocr-benchmark/run.sh
```

测试覆盖智能体意图路由、安全闸门、知识库检索、用药计划、紧急事件、通知治理等核心链路；评测集位于 `src/main/resources/evaluation/`。

---

## 八、远程运维脚本

`scripts/remote_ops.py` 用于通过 SSH 对云服务器执行部署自检，默认执行三条只读命令：

1. `docker ps` 容器状态；
2. 首页 HTTP 状态码；
3. 后端 `/backend/actuator/health` 健康检查。

```bash
pip install paramiko

# 默认三条自检（自动查找私钥）
python scripts/remote_ops.py

# 指定私钥 / 密码 / 超时
python scripts/remote_ops.py --key ~/.ssh/id_ed25519 --command-timeout 90
python scripts/remote_ops.py --ask-password
python scripts/remote_ops.py --connect-timeout 15

# 自定义命令（可重复）
python scripts/remote_ops.py --cmd "docker logs --tail 100 yinling-api"

# 查看全部参数
python scripts/remote_ops.py --help
```

脚本特性：

- 分类捕获认证失败、主机指纹不匹配、连接超时、协议异常、网络不可达、命令超时、连接中断，并给出中文排查建议；
- 支持 `known_hosts` 严格校验；私钥按 `YLYSH_SSH_KEY` → 脚本目录 → `.deploy/` → `~/.ssh/` 顺序查找；
- 单条命令输出上限 64 KB，超时与退出码可被自动化流程判定（`0` 成功、`1` 命令失败、`2` 连接/参数错误、`130` 用户中断）；
- 私钥与密码不进入仓库，建议使用 `--ask-password` 避免命令行历史泄露。

---

## 九、部署

| 方式 | 说明 |
| --- | --- |
| Docker Compose | 根目录 `docker-compose.yml`，包含 `mysql`、`api`、`worker`、`web` |
| 华为云 CCE/K8s | `deploy/huawei-cloud/` 下的命名空间、Secret 示例、Deployment、Service/Ingress 清单 |
| 传统主机 | `scripts/start-app.sh` / `start-app.ps1`，或 systemd（见启动手册） |

上线前请对照：

- [`docs/deployment-checklist.md`](docs/deployment-checklist.md)
- [`docs/multi-env-deployment.md`](docs/multi-env-deployment.md)
- [`docs/production-env-inventory-2026-12-04.md`](docs/production-env-inventory-2026-12-04.md)

Nginx 将 `/backend/**` 反向代理到后端（`nginx.conf`），并关闭 SSE 缓冲以支持实时事件。

---

## 十、文档索引

| 文档 | 内容 |
| --- | --- |
| [`docs/competition.md`](docs/competition.md) | 作品定位、架构、能力对比、演示脚本 |
| [`docs/api.md`](docs/api.md) | 接口清单、请求响应、错误码 |
| [`docs/runbook-startup.md`](docs/runbook-startup.md) | 启动脚本、配置项、退出码与排错 |
| [`docs/startup-invocation-examples.md`](docs/startup-invocation-examples.md) | 多语言启动调用示例 |
| [`docs/model-evaluation.md`](docs/model-evaluation.md) | 模型与风险引擎评估口径 |
| [`docs/deployment-checklist.md`](docs/deployment-checklist.md) | 部署前检查清单 |
| [`docs/multi-env-deployment.md`](docs/multi-env-deployment.md) | 多环境部署说明 |
| [`docs/compliance-mapping.md`](docs/compliance-mapping.md) | 合规与数据安全映射 |
| [`docs/prospective-study-protocol.md`](docs/prospective-study-protocol.md) | 前瞻性验证方案 |
| [`docs/eda-实施方案对照表.md`](docs/eda-实施方案对照表.md) | 事件驱动架构实施对照 |
| [`docs/kms-vault-implementation-2026-12-05.md`](docs/kms-vault-implementation-2026-12-05.md) | 知识库/KMS 实现说明 |
| [`docs/production-deployment-report-2026-12-05.md`](docs/production-deployment-report-2026-12-05.md) | 生产部署与验收记录 |
| [`docs/video-script-3min.md`](docs/video-script-3min.md) | 3 分钟演示视频脚本 |
| [`docs/agent-evaluation/report-2026-12-05.md`](docs/agent-evaluation/report-2026-12-05.md) | 智能体评测报告 |

更多文档见 `docs/` 目录。

---

## 十一、安全与合规

- **最小化采集**：仅采集照护决策所需信息，敏感字段脱敏存储与展示；
- **访问控制**：老人端、家属端、社区端 JWT 隔离，越权访问拦截；
- **全量审计**：关键操作记录 `traceId`，支持问题追溯；
- **密钥管理**：仓库不包含真实密钥；本地使用环境变量或 `scripts/env`，生产使用 KMS/Secret；
- **模型边界**：风险分与建议仅用于辅助排序，不作为诊断结论；缺少数据时明确提示"信息不足"；
- **地图 Key**：开发环境通过 `ylysh-web/.env.local` 注入高德 JS API Key（该文件已忽略）；构建产物中的客户端 Key 属于浏览器端公开凭据，请在控制台配置域名白名单并定期轮换。

---

## 十二、仓库说明

- 本仓库包含后端、前端、SQL、脚本、模型文件、部署清单与项目文档的完整源码；
- 以下内容因体积或敏感性**不纳入仓库**（见 `.gitignore`）：
  - `release/`（便携版运行包）、`发布材料/`、`.shots/`、根目录历次压缩包；
  - `ylysh-web/node_modules/`、`ylysh-web/dist-*/`、`target/`；
  - `.deploy/`（SSH 私钥）、`.env*`、`scripts/env`、`config/application-dev.yml`；
  - `.tmp/`、`data/`、`logs/` 等运行产物。
- 如需便携版或发布材料，请通过独立压缩包获取，不在此仓库内分发；
- 本仓库未附带开源许可证（无 `LICENSE` 文件），默认保留所有权利；如需开源请补充许可证后再公开分发。

---

## 十三、常见问题

| 现象 | 可能原因 | 处理 |
| --- | --- | --- |
| `Unknown database 'ylysh_db'` | 数据库未创建 | 执行 `CREATE DATABASE ylysh_db ...` |
| `Access denied for user` | 账号/密码错误或无权限 | 核对 `scripts/env` 与 MySQL 授权 |
| `JWT_SECRET 必须是...` | 未配置或仍是占位符 | 用 `openssl rand -base64 48` 生成 |
| 端口 8080 被占用 | 旧实例未停止 | `stop-app.ps1` 或 `kill $(cat logs/app.pid)` |
| 前端接口 404/502 | 后端未启动或代理目标错误 | 确认 8080 可访问，检查 `vite.config.js` 代理 |
| 智能体回答退化为规则结果 | 未配置 `AGENT_LLM_*` | 配置大模型或接受本地规则引擎降级 |
| 运维脚本认证失败 | 私钥未授权 / 用户名错误 | 核对 `authorized_keys`，或使用 `--ask-password` |
| 运维脚本拒绝连接 | `known_hosts` 指纹不一致 | 更新 known_hosts，或 `--known-hosts` 指定正确文件 |

---

<p align="center">银铃药守 · 让照护从"事后询问"走向"主动发现与协同处置"</p>