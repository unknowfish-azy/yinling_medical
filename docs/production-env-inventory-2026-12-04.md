# 生产环境变量清单与补全记录

- 日期：2026-12-04
- 主机：47.110.73.0
- 目录：`/opt/yinling`
- 变更范围：生产 API 容器配置、`.env`、`docker-compose.yml`
- 当前 profile：`prod`
- 结论：核心链路配置已补全并通过验证；语音/SMS 因缺少华为云凭证未启用；密钥尚未接入 KMS/Vault。

---

## 一、本次补全内容

| 变量 | 变更前 | 变更后 | 用途 | 安全级别 |
| --- | --- | --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | `dev` | `prod` | 启用 `application-prod.yml`，关闭 Swagger、收紧 Actuator、生产日志级别 | 低 |
| `DB_URL` | 未显式配置，使用 `SPRING_DATASOURCE_URL` | `jdbc:mysql://mysql:3306/ylysh_db?...&allowPublicKeyRetrieval=true&useSSL=false` | 生产数据库连接串 | 内部 |
| `DB_USERNAME` | 未显式配置 | `root` | 数据库账号 | 内部（高风险，见第七节） |
| `DB_PASSWORD` | 通过 `SPRING_DATASOURCE_PASSWORD` 注入 | 由 `DB_ROOT_PASSWORD` 注入 | 数据库密码 | 密钥 |
| `LOG_FILE` | 默认 `./logs/...` | `/data/logs/yinling-medguard.log` | 日志落盘到 app-data 卷 | 内部 |
| `APP_CORS_ALLOWED_ORIGINS` | 默认 localhost | `http://47.110.73.0` | 生产跨域白名单 | 低 |
| `IOT_SIGNATURE_REQUIRED` | 使用默认 `true` | 显式 `true` | 设备签名校验 | 安全开关 |
| `HUAWEI_SMS_ENABLED` | 使用默认 `false` | 显式 `false` | 未配置短信凭证时保持模拟通道 | 功能开关 |
| `SWAGGER_ENABLED` | 使用默认 `false` | 显式 `false` | 生产关闭在线接口文档 | 安全开关 |
| `AGENT_MEMORY_PATH` | 默认 `./data/agent-sessions.json` | `/data/agent-sessions.json` | 智能体会话记忆持久化到 app-data 卷 | 内部 |
| `AGENT_LLM_TIMEOUT` | 仅 compose 默认值 20 | 显式 `20` | 大模型调用超时 | 内部 |

备份文件：

- `/opt/yinling/.env.bak-20261204-192453`（补全前）
- `/opt/yinling/docker-compose.yml.bak-20261204-192453`（补全前）

---

## 二、生产环境变量清单

### 2.1 运行与数据库

| 变量 | 取值/状态 | 用途 | 安全级别 |
| --- | --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | `prod` | 生产 profile | 低 |
| `DB_URL` | `jdbc:mysql://mysql:3306/ylysh_db?...` | 数据库连接 | 内部 |
| `DB_USERNAME` | `root` | 数据库账号 | 内部（建议改专用账号） |
| `DB_PASSWORD` | 已配置（由 `DB_ROOT_PASSWORD` 注入） | 数据库密码 | 密钥 |
| `DB_ROOT_PASSWORD` | 已配置，32 位 | MySQL root 密码 | 密钥 |
| `JWT_SECRET` | 已配置，64 位 | JWT HS256 签名密钥 | 密钥 |
| `JWT_EXPIRE_HOURS` | 未设置，默认 12 | 登录令牌有效期 | 低 |
| `DB_POOL_SIZE` | 未设置，默认 20 | Hikari 最大连接数 | 低 |
| `DB_POOL_MIN_IDLE` | 未设置，默认 5 | Hikari 最小空闲连接 | 低 |

### 2.2 智能体大模型

| 变量 | 取值/状态 | 用途 | 安全级别 |
| --- | --- | --- | --- |
| `AGENT_LLM_ENABLED` | `true` | 启用大模型 | 功能开关 |
| `AGENT_LLM_PROVIDER` | `dashscope` | 阿里云百炼 | 内部 |
| `AGENT_LLM_ENDPOINT` | `https://dashscope.aliyuncs.com/compatible-mode/v1` | OpenAI 兼容端点 | 内部 |
| `AGENT_LLM_MODEL` | `qwen-plus` | 主模型 | 内部 |
| `AGENT_LLM_MODEL_LIGHT` | `qwen-flash` | 轻量模型 | 内部 |
| `AGENT_LLM_REASONING_EFFORT` | `medium` | 推理强度 | 内部 |
| `AGENT_LLM_API_KEY` | 已配置，117 位 | 模型 API Key | 密钥 |
| `AGENT_LLM_TIMEOUT` | `20` | 调用超时秒数 | 内部 |
| `AGENT_MEMORY_PATH` | `/data/agent-sessions.json` | 会话记忆文件 | 内部 |

### 2.3 安全与功能开关

| 变量 | 取值/状态 | 用途 | 安全级别 |
| --- | --- | --- | --- |
| `APP_CORS_ALLOWED_ORIGINS` | `http://47.110.73.0` | 跨域白名单 | 低 |
| `IOT_SIGNATURE_REQUIRED` | `true` | 设备签名校验 | 安全开关 |
| `SWAGGER_ENABLED` | `false` | 关闭 Swagger/OpenAPI | 安全开关 |
| `HUAWEI_SMS_ENABLED` | `false` | 短信关闭，回退模拟通道 | 功能开关 |
| `LOG_FILE` | `/data/logs/yinling-medguard.log` | 日志文件 | 内部 |
| `LOG_LEVEL` | 未设置，默认 `info` | 根日志级别 | 低 |
| `APP_LOG_LEVEL` | 未设置，默认 `info` | 业务日志级别 | 低 |

### 2.4 华为云与语音

| 变量 | 状态 | 影响 | 安全级别 |
| --- | --- | --- | --- |
| `HUAWEI_AK` | **未配置** | SIS ASR/TTS 无法调用 | 密钥 |
| `HUAWEI_SK` | **未配置** | 同上 | 密钥 |
| `HUAWEI_PROJECT_ID` | **未配置** | SIS 接口可能 401 | 密钥 |
| `HUAWEI_SMS_APP_KEY` | **未配置** | 短信无法真实发送 | 密钥 |
| `HUAWEI_SMS_APP_SECRET` | **未配置** | 同上 | 密钥 |
| `HUAWEI_SMS_SIGN_NAME` | **未配置** | 短信签名缺失 | 内部 |
| `HUAWEI_SMS_TEMPLATE_ID` | **未配置** | 短信模板缺失 | 内部 |
| `HUAWEI_REGION` | 未设置，默认 `cn-north-4` | 区域 | 低 |
| `HUAWEI_TTS_OUTPUT_DIR` | `/data/tts`（compose 固定） | TTS 输出 | 内部 |
| `VOICE_UPLOAD_DIR` | `/data/voice`（compose 固定） | 老人端录音存放 | 内部 |

> 说明：华为云凭证属于外部账号资产，无法凭空生成合法值。当前语音与真实短信能力保持关闭，不影响核心用药、依从率、预警与智能体文本问答。

### 2.5 其他默认值

以下变量未显式写入 `.env`，由 `application.yml` / `application-prod.yml` 提供默认值：

`SERVER_PORT=8080`、`TOMCAT_MAX_THREADS=200`、`TOMCAT_MIN_SPARE=10`、`RISK_MODEL_PATH=/app/model/risk-model.json`、`APP_SHARED_STATE=memory`、`HEALTH_REDIS_ENABLED=false`、`TRACING_ENABLED=false`、`EDA_*` 系列、`CARE_*` 系列。

---

## 三、验证结果

| 验证项 | 结果 |
| --- | --- |
| 容器启动 | 13.995 秒，`Started YlyshApplication` |
| profile | `The following 1 profile is active: "prod"` |
| 数据库 | Hikari 连接成功；Flyway 校验 32 个迁移，schema 版本 31 |
| `/backend/actuator/health` | 200 |
| `/backend/actuator/prometheus` | 200 |
| `/backend/actuator/metrics` | 404（prod 只暴露 health/info/prometheus，符合预期） |
| `/backend/v3/api-docs` | 404（Swagger 已关闭，符合预期） |
| `/backend/swagger-ui/index.html` | 404（符合预期） |
| 登录 + `/api/auth/me` | `code=0`，username=`wang` |
| `/api/family/elders` | `code=0`，返回 1 位老人 |
| `/api/medication-plan/list` | `code=0`，返回 7 条用药计划 |
| `/api/dose-task/board` | `code=0`，返回 `windowDays/from/to/due/taken/missed` |
| `/api/risk/prediction` | `code=0`，返回 1 位老人风险评估 |
| 智能体问答 | 通道标记“越界表述已回退证据模板”；`answerCheck.safe=true`、`onTopic=true`；`factCheck.grounded=true` |
| 会话记忆持久化 | `/data/agent-sessions.json` 已生成（400 bytes） |
| 日志落盘 | `/data/logs/yinling-medguard.log` 已生成（4937 bytes） |
| PII 扫描 | 手机号命中 0；SQL `Preparing/Parameters` 命中 0 |
| 真实错误 | ` ERROR ` / `Exception:` 命中 0 |
| 内存 | 宿主 used 947 MB / 1756 MB，available 663 MB；API 373.5 MiB，MySQL 334.8 MiB，Web 3.6 MiB |
| CORS | `Origin: http://47.110.73.0` 返回 `Access-Control-Allow-Origin`；非法来源无放行头 |
| 密钥长度 | JWT 64 位；DB 密码 32 位；模型 API Key 117 位（值未输出） |

---

## 四、安全与密钥管理现状

### 已完成

- `.env` 权限为 `600 root:root`，仅 root 可读。
- 敏感值未写入本文档、未输出到终端、未进入 Git 仓库。
- 生产容器只注入所需变量；MySQL root 密码不提供给业务代码以外的服务。
- Swagger 关闭、Actuator 收敛、CORS 白名单、IoT 签名校验已开启。

### 未完成

1. **密钥未加密存储**：当前 `.env` 是 root-only 明文文件。服务器没有 KMS/Vault，文件权限只能做到“最小可见”，不能做到“加密存储”。
   - 建议方案：接入阿里云 KMS / HashiCorp Vault，或使用 Docker secrets + 外部密钥管理；应用侧可用 Jasypt 或 Spring Cloud Config 解密。
   - 在未接入 KMS 前，不应宣称已满足“密钥加密存储”要求。
2. **数据库账号仍为 root**：建议创建 `ylysh_app` 专用账号，仅授予 `ylysh_db.*` 权限，替换 `DB_USERNAME/DB_PASSWORD`。
3. **华为云语音/短信凭证缺失**：需业务方提供 AK/SK、Project ID、短信签名与模板后才能启用。
4. **MySQL buffer pool 96M 未生效**：compose 已改为 96M，但 MySQL 容器尚未重建；下次低峰重建时生效。

---

## 五、回滚方案

```bash
cd /opt/yinling
cp -p .env.bak-20261204-192453 .env
cp -p docker-compose.yml.bak-20261204-192453 docker-compose.yml
chmod 600 .env
docker compose up -d --no-deps api

# 健康检查
curl -s -o /dev/null -w "%{http_code}\n" http://127.0.0.1/backend/actuator/health
```

回滚后确认：
- profile 回到 `dev`；
- 登录、me、家属老人列表、智能体问答正常；
- 容器内 `DB_URL` 恢复为原 `SPRING_DATASOURCE_URL` 注入方式。

---

## 六、后续跟进

| 编号 | 事项 | 责任人/依赖 | 优先级 |
| --- | --- | --- | --- |
| ENV-01 | 提供华为云 AK/SK/Project ID 与短信签名模板 | 业务/云账号管理员 | P1 |
| ENV-02 | 创建专用数据库账号，移除 root 连接 | 后端/DBA | P1 |
| ENV-03 | 接入 KMS/Vault 实现密钥加密存储 | 运维/安全 | P1 |
| ENV-04 | 低峰重建 MySQL，使 96M buffer pool 生效 | 运维 | P2 |
| ENV-05 | 若使用域名访问，更新 `APP_CORS_ALLOWED_ORIGINS` | 运维 | P2 |
| ENV-06 | 将 Prometheus 抓取接入监控大盘 | 运维 | P2 |
| ENV-07 | 观察 72 小时内存、GC、SSE 断开与 LLM 超时 | 运维 | P2 |