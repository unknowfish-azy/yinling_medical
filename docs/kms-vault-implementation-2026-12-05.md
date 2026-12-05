# KMS / Vault 密钥管理标准化实施方案

- 适用环境：`47.110.73.0`，Docker Compose 部署，Spring Boot 3
- 当前状态：密钥存放于 `/opt/yinling/.env`，权限 `600 root:root`，未接入 KMS/Vault
- 目标：密钥不落业务镜像、不写入 Git、不出现在 `docker inspect` 环境变量中；应用只按需读取；可轮换、可审计、可回滚
- 推荐顺序：优先阿里云 KMS Secrets Manager（与 ECS 同云、免自建）；需要跨云/多环境时再选 Vault

> 本文是实施手册，不在生产环境自动安装 KMS/Vault。实际执行前需先申请云资源或运维审批。

---

## 方案 A：阿里云 KMS Secrets Manager（推荐）

### A1. 环境与资源准备

1. 在 ECS 同地域开通 **KMS 密钥管理服务** 与 **凭据管家 Secrets Manager**。
2. 创建专用凭据（不要复用其他业务）：
   - `yinling/prod/jwt-secret`
   - `yinling/prod/db-password`
   - `yinling/prod/agent-llm-api-key`
3. 为 ECS 绑定 RAM 角色 `yinling-prod-kms-reader`，不要在服务器上保存 AccessKey。
4. 安装阿里云 CLI（仅初始化容器使用）：

```bash
curl -fsSL https://aliyuncli.alicdn.com/install.sh | bash
aliyun version
```

5. 验证 ECS 角色可用：

```bash
aliyun sts GetCallerIdentity
```

### A2. 最小权限策略

RAM 角色只允许读取指定凭据，不允许列举、创建、删除：

```json
{
  "Version": "1",
  "Statement": [
    {
      "Effect": "Allow",
      "Action": ["kms:GetSecretValue"],
      "Resource": [
        "acs:kms:cn-hangzhou:1234567890123456:secret/yinling/prod/jwt-secret",
        "acs:kms:cn-hangzhou:1234567890123456:secret/yinling/prod/db-password",
        "acs:kms:cn-hangzhou:1234567890123456:secret/yinling/prod/agent-llm-api-key"
      ]
    }
  ]
}
```

要求：

- 不授予 `kms:ListSecrets`、`kms:CreateSecret`、`kms:DeleteSecret`、`kms:PutSecretValue`。
- 轮换由运维专用角色执行，业务角色只能读。
- 凭据版本使用 `ACSCurrent`，应用不指定历史版本。
- 开启 ActionTrail，记录 `GetSecretValue` 调用。

### A3. 运行时注入（Docker Compose）

新增一次性初始化服务，把凭据写入 tmpfs 共享卷，API 容器只读挂载：

```yaml
services:
  secrets-init:
    image: registry.cn-hangzhou.aliyuncs.com/yinling/aliyun-cli:latest
    container_name: yinling-secrets-init
    restart: "no"
    volumes:
      - runtime-secrets:/run/secrets
    entrypoint: ["/bin/sh", "-c"]
    command: |
      set -eu
      umask 077
      mkdir -p /run/secrets
      aliyun kms GetSecretValue --SecretName yinling/prod/jwt-secret \
        --query SecretData --output text > /run/secrets/JWT_SECRET
      aliyun kms GetSecretValue --SecretName yinling/prod/db-password \
        --query SecretData --output text > /run/secrets/DB_PASSWORD
      aliyun kms GetSecretValue --SecretName yinling/prod/agent-llm-api-key \
        --query SecretData --output text > /run/secrets/AGENT_LLM_API_KEY
      chmod 400 /run/secrets/*

  api:
    depends_on:
      secrets-init:
        condition: service_completed_successfully
    volumes:
      - runtime-secrets:/run/secrets:ro
    environment:
      SPRING_CONFIG_IMPORT: optional:configtree:/run/secrets/
      # 以下密钥不再从 .env 注入
      # JWT_SECRET / DB_PASSWORD / AGENT_LLM_API_KEY 由 configtree 提供

volumes:
  runtime-secrets:
```

Spring Boot 会把 `/run/secrets/JWT_SECRET` 映射为属性 `JWT_SECRET`，因此现有 `${JWT_SECRET}`、`${DB_PASSWORD}`、`${AGENT_LLM_API_KEY}` 占位符无需改代码。

从 `.env` 和 compose 中删除：

- `JWT_SECRET=...`
- `DB_PASSWORD=...`
- `AGENT_LLM_API_KEY=...`

保留非敏感项：`DB_URL`、`DB_USERNAME`、`LOG_FILE`、`APP_CORS_ALLOWED_ORIGINS` 等。

### A4. 密钥策略与轮换

- CMK：使用专用 CMK，开启自动轮换（建议 90 天）；CMK 只用于加密凭据，不用于业务数据。
- 凭据：每 90 天轮换一次；JWT 轮换会使现有登录令牌失效，需在低峰执行并公告重新登录。
- DB 密码轮换顺序：KMS 新增版本 → MySQL `ALTER USER` → 重启 API → 验证 → 保留旧版本 24 小时 → 禁用旧版本。
- LLM API Key 轮换：供应商侧新建 Key → KMS 更新 → 重启 API → 验证 → 供应商侧禁用旧 Key。

### A5. 验证流程

1. 初始化容器退出码为 0：

```bash
docker compose up -d secrets-init
docker inspect yinling-secrets-init --format '{{.State.ExitCode}}'
```

2. API 容器内文件存在且权限 400：

```bash
docker exec yinling-api ls -l /run/secrets
```

3. 环境变量不再包含密钥：

```bash
docker inspect yinling-api --format '{{json .Config.Env}}' | grep -E 'JWT_SECRET|DB_PASSWORD|AGENT_LLM_API_KEY' || echo "NO_SECRET_IN_ENV"
```

4. 应用启动并读取成功：

```bash
curl -s -o /dev/null -w "%{http_code}\n" http://127.0.0.1/backend/actuator/health
docker logs --tail 80 yinling-api | grep -E "Started YlyshApplication|JWT|Flyway"
```

5. 轮换演练：更新 KMS 版本 → 重启 → 登录/智能体问答 → 确认无 401/500。

---

## 方案 B：HashiCorp Vault

### B1. 环境与资源准备

1. 单机生产建议：Vault OSS + Raft 存储 + TLS + 阿里云 KMS 自动解封。
2. Vault 只监听内网/代理，不直接暴露公网。
3. 初始化：

```bash
vault operator init -key-shares=5 -key-threshold=3
vault operator unseal
vault login
```

4. 启用 KV v2：

```bash
vault secrets enable -path=secret kv-v2
vault kv put secret/yinling/prod \
  jwt_secret="<由密码管理器生成>" \
  db_password="<由密码管理器生成>" \
  agent_llm_api_key="<供应商 Key>"
```

### B2. 最小权限策略

`yinling-api.hcl`：

```hcl
path "secret/data/yinling/prod" {
  capabilities = ["read"]
}
path "secret/metadata/yinling/prod" {
  capabilities = ["read"]
}
```

明确不授予：

- `secret/*` 全路径读写
- `sys/*`
- `auth/*`
- `delete` / `create` / `update`

启用 AppRole：

```bash
vault auth enable approle
vault write auth/approle/role/yinling-api \
  token_ttl=1h token_max_ttl=4h \
  secret_id_ttl=24h \
  secret_id_num_uses=0 \
  token_policies=yinling-api
```

将 `role_id` 与 `secret_id` 交给 Vault Agent，不写入业务镜像。

### B3. 运行时注入

使用 Vault Agent 作为 sidecar 或初始化容器：

```hcl
auto_auth {
  method "approle" {
    config = {
      role_id_file_path = "/vault/role_id"
      secret_id_file_path = "/vault/secret_id"
      remove_secret_id_file_after_reading = true
    }
  }
  sink "file" {
    config = { path = "/vault/token" }
  }
}

template {
  source      = "/vault/templates/env.ctmpl"
  destination = "/run/secrets/env"
  perms       = 0400
}
```

`env.ctmpl`：

```hcl
{{ with secret "secret/data/yinling/prod" -}}
JWT_SECRET={{ .Data.data.jwt_secret }}
DB_PASSWORD={{ .Data.data.db_password }}
AGENT_LLM_API_KEY={{ .Data.data.agent_llm_api_key }}
{{- end }}
```

API 启动前由 entrypoint 读取 `/run/secrets/env`，或把三个值分别渲染为 `/run/secrets/JWT_SECRET` 等文件，继续使用 `SPRING_CONFIG_IMPORT=optional:configtree:/run/secrets/`。

### B4. 验证流程

1. 策略只读验证：

```bash
vault kv get secret/yinling/prod
vault kv put secret/yinling/prod jwt_secret=test   # 应 403
vault kv get secret/other                          # 应 403
```

2. Agent 渲染文件权限：

```bash
docker exec yinling-api ls -l /run/secrets
```

3. 应用健康与登录：

```bash
curl -s -o /dev/null -w "%{http_code}\n" http://127.0.0.1/backend/actuator/health
```

4. 审计：

```bash
vault audit list
```

确认 `secret/data/yinling/prod` 的读取有记录，且无越权访问。

---

## 四、迁移与回滚

### 迁移顺序

1. 备份 `.env` 与 compose。
2. 创建 KMS/Vault 凭据，先不删除 `.env` 中的旧值。
3. 增加 secrets-init / Vault Agent，挂载 `/run/secrets`。
4. 设置 `SPRING_CONFIG_IMPORT`，重启 API。
5. 验证 health、登录、数据库、智能体。
6. 从 `.env` 删除三个密钥，重启验证。
7. 观察 24 小时，保留旧凭据版本用于回滚。

### 回滚

```bash
cd /opt/yinling
cp -p .env.bak-<timestamp> .env
cp -p docker-compose.yml.bak-<timestamp> docker-compose.yml
docker compose up -d --no-deps api
```

回滚后确认：

- `/run/secrets` 不再被使用；
- 环境变量重新注入；
- 登录、me、数据库、智能体正常。

---

## 五、验收标准

| 项目 | 标准 |
| --- | --- |
| 密钥不落盘业务镜像 | 镜像层、Git、日志、`docker inspect` 均无密钥 |
| 最小权限 | 业务角色只能读指定凭据路径；写操作返回 403 |
| 可轮换 | 90 天内完成一次演练，服务不中断或中断 < 1 分钟 |
| 可审计 | 每次读取有云审计/Vault audit 记录 |
| 可回滚 | 10 分钟内恢复 `.env` 注入方式 |
| 应用验证 | health 200、登录成功、数据库连接、智能体问答正常 |

## 六、当前建议

- 生产在阿里云上，优先选 **KMS Secrets Manager + ECS RAM 角色**，避免在服务器保存 AK。
- 若近期无法开通 KMS，至少保持 `.env` 600 + 禁止回显，并把它标记为“未加密存储”的安全缺口，不能对外宣称已满足加密要求。
- 在 KMS/Vault 落地前，不要删除现有 `.env` 备份；轮换 JWT 密钥需单独安排低峰窗口。