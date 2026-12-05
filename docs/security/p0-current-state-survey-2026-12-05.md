# P0 现状调研执行报告（KMS/Vault 落地）

- 报告版本：v1.0
- 执行日期：2026-12-05 04:09（CST）
- 执行范围：生产 `47.110.73.0`、`/opt/yinling`、Docker Compose、MySQL、应用容器
- 依据：[kms-vault-rollout-plan-2026-12-05.md](../kms-vault-rollout-plan-2026-12-05.md) 的 P0 阶段
- 结论：**调研提前启动并完成技术侧采集**；云资源确认与变更审批需人工在控制台完成，仍为 P0 未闭环项

---

## 一、调研范围与边界

### 1.1 在范围

| 类别 | 内容 |
| --- | --- |
| 密钥资产 | `.env`、`.env.bak-*`、Compose 变量引用、容器环境变量 |
| 调用方 | `yinling-api`、`yinling-mysql`、`yinling-web`、运维脚本 |
| 注入路径 | `.env → docker compose → 容器环境变量 → 应用` |
| 密钥管理设施 | KMS/Vault CLI、ECS RAM 角色、`/run/secrets` |
| 数据库权限 | MySQL 账号、授权、当前连接 |
| 暴露面 | 主机监听端口、容器端口映射 |
| 泄露检查 | 应用日志中的密钥特征、仓库硬编码 |
| 基础设施 | Docker/Compose 版本、磁盘、内存 |

### 1.2 不在范围

- 云控制台内的 KMS 配额、RAM 策略详情（需账号权限，人工确认）；
- 阿里云 ActionTrail 审计记录核验（需 RAM 角色或 AK）；
- 终端设备与第三方短信/语音凭证的可用性。

---

## 二、调研结果

### 2.1 密钥资产清单（仅键名与长度，不含明文）

`/opt/yinling/.env`：权限 `-rw------- root root`，978 字节，最后修改 2026-12-05 02:56。

| 键名 | 值长度 | 敏感级别 | 调用方 |
| --- | --- | --- | --- |
| `DB_ROOT_PASSWORD` | 32 | 极高 | `yinling-mysql` 初始化/运维 |
| `JWT_SECRET` | 64 | 极高 | `yinling-api` |
| `DB_PASSWORD` | 48 | 极高 | `yinling-api` |
| `AGENT_LLM_API_KEY` | 116 | 高 | `yinling-api` |
| `DB_URL` | 142 | 中 | `yinling-api` |
| `DB_USERNAME` | 9 | 低 | `yinling-api` |
| 其他配置项（LLM 模型、日志、CORS、短信开关等） | — | 低 | `yinling-api` |

> 未在报告中输出任何密钥明文。

### 2.2 注入路径与暴露面

| 检查项 | 结果 | 判断 |
| --- | --- | --- |
| `.env` 权限 | `600 root:root` | 合规基线，但仍是明文落盘 |
| Compose 变量引用 | 20 个 `${VAR}` | 全部由 `.env` 注入 |
| 容器环境变量 | `JWT_SECRET` len=64、`DB_PASSWORD` len=48、`AGENT_LLM_API_KEY` len=116 均存在 | **`docker inspect` 可直接读取，高风险** |
| `/run/secrets` | 不存在 | KMS/Vault 未接入 |
| 挂载 | `app.jar` 只读、`model` 读写、`app-data` 卷 | 无 secrets 挂载 |
| 日志密钥特征 | 命中 0 行 | 当前日志未见密钥泄露 |
| 仓库硬编码 | 仅示例占位符，无真实密钥；`.env` 已在 `.gitignore` | 合规 |

### 2.3 密钥管理设施现状

| 检查项 | 结果 |
| --- | --- |
| `aliyun` CLI | 未安装 |
| `vault` CLI | 未安装 |
| ECS 实例 RAM 角色 | `http://100.100.100.200/latest/meta-data/ram/security-credentials/` 返回 **404**，未绑定 |
| KMS 凭据 | 未创建（无 CLI/角色，无法读取） |
| 审计 | 未验证 ActionTrail，待人工确认 |

### 2.4 备份现状

| 文件 | 大小 | 权限 | 说明 |
| --- | --- | --- | --- |
| `.env` | 978 B | 600 | 当前生效 |
| `.env.bak-20261204-162712` | 486 B | 600 | 历史版本 |
| `.env.bak-20261204-192453` | 520 B | 600 | 历史版本 |
| `.env.bak-20261204-192519` | 912 B | 600 | 历史版本 |
| `.env.bak-20261205-025642` | 912 B | 600 | 数据库账号迁移前 |

判断：备份权限合规，但**历史密钥仍以明文保留**，扩大了泄露面；上线后应纳入轮换清理计划。

### 2.5 数据库账号与权限

| 项目 | 结果 | 判断 |
| --- | --- | --- |
| 账号 | `root@%`、`root@localhost`、`ylysh_app@%` | root 仍允许任意主机（受网络层限制） |
| `ylysh_app` 授权 | `USAGE ON *.*` + `ALL PRIVILEGES ON ylysh_db.*` | 已专用化，但 `ALL` 含 DDL/DROP，可进一步拆分 |
| 当前连接 | 5 条，全部 `ylysh_app`，库 `ylysh_db` | 业务已不再使用 root |
| 数据库大小 | 15.8 MB | 容量充足 |
| 端口暴露 | `3306/tcp` 仅容器网络，未映射主机 | 外部不可直连 |

### 2.6 主机与运行时

| 项目 | 结果 |
| --- | --- |
| 主机 | `iZbp1bu5b5zt14rsxldl4oZ`，运行 22 天 |
| Docker | 26.1.4 |
| Docker Compose | 2.27.1 |
| 磁盘 | 40G，已用 11G（28%） |
| 内存 | 1756 MB，已用 842 MB，可用 759 MB |
| 应用 jar 备份 | 16 个 |
| 主机监听 | 仅 `*:80`（docker-proxy），8080/3306 未对主机暴露 |

---

## 三、发现清单与风险评级

| 编号 | 发现 | 风险 | 影响 | 处置建议 | 阶段 |
| --- | --- | --- | --- | --- | --- |
| F1 | 4 类密钥以明文存于 `.env` | 高 | 备份/快照/root 泄露即失守 | 接入 KMS Secrets Manager，删除 `.env` 密钥 | P2–P3 |
| F2 | 密钥作为容器环境变量，`docker inspect` 可见 | 高 | 任何有 Docker 权限者可读取 | 改为 `/run/secrets` + configtree | P3 |
| F3 | 未绑定 ECS RAM 角色，无 KMS/Vault CLI | 高 | 无法按最小权限读取凭据 | 创建 `yinling-prod-kms-reader` 并绑定 | P2 |
| F4 | 历史 `.env.bak-*` 保留旧密钥 | 中 | 扩大泄露面 | 轮换后安全销毁旧备份 | P6 |
| F5 | `root@%` 仍存在 | 中 | 误配置或网络打通后风险放大 | 限制 root 来源，保留破窗流程 | P1 |
| F6 | `ylysh_app` 拥有 `ALL` 权限 | 中 | 运行账号可 DROP/ALTER | 拆分 Flyway 迁移账号与运行账号 | P1 |
| F7 | 仓库 Compose 中 JWT 存在默认弱回退值 | 中 | 环境变量缺失时使用公开默认值 | 生产改为缺失即启动失败 | P1 |
| F8 | ActionTrail 未核验 | 中 | 无法证明读取可审计 | 控制台确认并开启告警 | P2 |
| F9 | 日志未发现密钥 | — | 当前无泄露证据 | 保持脱敏与巡检 | 持续 |
| F10 | 16 个 jar 备份占用磁盘 | 低 | 磁盘增长 | 保留最近 3 个，其余归档 | P6 |

---

## 四、P0 输出物标准与完成情况

| 输出物 | 标准 | 状态 |
| --- | --- | --- |
| 《密钥资产清单》 | 覆盖全部密钥键名、长度、敏感级别、调用方，不含明文 | ✅ 已完成（本报告 2.1） |
| 《调用方矩阵》 | 每个密钥对应的容器/脚本/人员角色 | ✅ 已完成（2.1、2.2） |
| 《注入路径说明》 | 从 `.env` 到容器环境变量的完整链路与暴露点 | ✅ 已完成（2.2） |
| 《云资源确认单》 | KMS 地域、配额、RAM 角色、Secrets Manager 开通状态 | ⏳ 待控制台人工确认 |
| 《变更审批单》 | 变更窗口、影响范围、回滚方案、审批签字 | ⏳ 待业务/运维签署 |
| 《风险登记册》 | 发现、评级、处置、责任人 | ✅ 已完成（第三节） |
| 《调研可复现记录》 | 命令、时间、输出要点，敏感值脱敏 | ✅ 已完成（附录 A） |

---

## 五、时间节点与进展

计划基线 D0 = 2026-12-08；本次技术调研提前于 2026-12-05 完成。

| 节点 | 计划日期 | 实际/预计 | 活动 | 状态 |
| --- | --- | --- | --- | --- |
| P0-1 技术采集 | D0-3 | 2026-12-05 | 密钥、注入、设施、数据库、暴露面 | ✅ 完成 |
| P0-2 云资源确认 | D0 | 2026-12-08 | KMS 地域/配额、RAM 角色、审计开通 | ⏳ 待人工 |
| P0-3 输出评审 | D0+1 | 2026-12-09 | 安全/运维/后端联合评审 | ⏳ 待排期 |
| P0-4 审批签署 | D0+2 | 2026-12-10 | 变更审批单签署 | ⏳ 待签署 |
| P0-5 进入 P1 | D0+3 | 2026-12-11 | 架构设计启动 | ⏳ 待准入 |

**进展同步**：P0 技术侧已完成约 70%；剩余 30% 为云控制台确认与审批，属于人工/权限依赖项，不能由代码侧替代。

---

## 六、P0 验收要求

| 编号 | 验收项 | 通过标准 | 当前 |
| --- | --- | --- | --- |
| V1 | 密钥覆盖 | 4 类敏感密钥 100% 登记，无遗漏 | ✅ |
| V2 | 明文控制 | 报告与日志无密钥明文 | ✅ |
| V3 | 调用方清晰 | 每个密钥有明确调用方 | ✅ |
| V4 | 暴露面清晰 | 环境变量、挂载、端口、日志四项均有结论 | ✅ |
| V5 | 设施现状 | KMS/Vault/RAM/审计状态明确 | 部分（审计待确认） |
| V6 | 风险可处置 | 每项风险有建议与责任阶段 | ✅ |
| V7 | 资源就绪 | KMS 配额、RAM 角色、Secrets Manager 可用 | ⏳ |
| V8 | 审批完成 | 变更审批单签署 | ⏳ |

**P0 出口判定**：技术调研满足出口条件；因 V7/V8 未完成，**P0 尚未整体关闭**，不得直接进入 P2 部署。

---

## 七、下一步行动

1. 由运维在阿里云控制台确认：KMS/Secrets Manager 开通状态、地域、配额、是否已有 CMK。
2. 创建并绑定 RAM 角色 `yinling-prod-kms-reader`，仅授予 3 个凭据的 `kms:GetSecretValue`。
3. 安全负责人确认 ActionTrail 已开启并配置异常读取告警。
4. 业务/运维签署变更审批单，确定低峰窗口。
5. 上述完成后更新本报告 V7/V8，P0 关闭并启动 P1 架构设计。
6. 同步处理 P1 级发现：`root@%` 来源限制、`ylysh_app` 权限拆分、JWT 默认回退值改为 fail-fast。

---

## 附录 A：可复现调研命令（脱敏）

```bash
# 主机与文件
hostname; date; uptime
ls -l /opt/yinling/.env /opt/yinling/docker-compose.yml
find /opt/yinling -maxdepth 1 -name '.env*' -printf '%f size=%s mtime=%TY-%Tm-%Td\n'

# 键名与长度（不输出值）
awk -F= '/^[A-Z0-9_]+=/{print $1, "len=" length($0)-length($1)-1}' /opt/yinling/.env

# 容器环境变量键名（不输出值）
docker inspect yinling-api --format '{{range .Config.Env}}{{println .}}{{end}}' \
  | awk -F= '{print $1, "len=" length($0)-length($1)-1}' | sort

# 密钥挂载与设施
docker exec yinling-api sh -c 'ls -l /run/secrets 2>&1 || true'
command -v aliyun || echo 'aliyun:not-installed'
command -v vault || echo 'vault:not-installed'
curl -s -m 3 -w '\nHTTP=%{http_code}\n' \
  http://100.100.100.200/latest/meta-data/ram/security-credentials/

# 日志泄露检查（只计数，不打印内容）
docker logs yinling-api 2>&1 \
  | grep -cE 'JWT_SECRET=|DB_PASSWORD=|AGENT_LLM_API_KEY=|sk-[A-Za-z0-9]{20,}' || true

# 数据库授权与连接（密码从 .env 读取，不落命令历史）
root_pw=$(grep -E '^DB_ROOT_PASSWORD=' /opt/yinling/.env | cut -d= -f2- | tr -d '"')
docker exec -i yinling-mysql mysql -uroot -p"$root_pw" -N -e \
  "SELECT user,host FROM mysql.user; SHOW GRANTS FOR 'ylysh_app'@'%';
   SELECT user,host,db,command FROM information_schema.processlist WHERE db='ylysh_db';"

# 暴露面与资源
docker ps --format '{{.Names}}\t{{.Ports}}'
ss -lntp | grep -E ':3306|:8080|:80 ' || true
df -h /opt | tail -1; free -m | sed -n '2p'
docker version --format '{{.Server.Version}}'
```

> 所有命令均只输出键名、长度、状态码或计数；未输出任何密钥值。