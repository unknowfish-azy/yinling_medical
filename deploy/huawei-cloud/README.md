# 华为云部署说明（EDA 后端）

目标：新环境只靠**镜像 + 配置 + 迁移脚本 + 本文**就能完成部署，服务重启后任务与版本数据不丢。

## 1. 资源映射

| 组件 | 华为云服务 | 说明 |
|---|---|---|
| 镜像仓库 | SWR | `docker push swr.cn-north-4.myhuaweicloud.com/ylysh/yinling-medguard:<tag>` |
| 容器运行 | CCE（或已有 K8s） | API 与 Worker 同一镜像、不同环境变量 |
| 关系库 | RDS for MySQL 8.0（或 GaussDB） | 内网访问，`DB_URL` 指向内网地址，开启 SSL |
| 缓存 | DCS Redis | 可选；当前队列走数据库 CAS，Redis 仅用于后续限流/缓存扩展 |
| 对象存储 | OBS | **未接入**：`pom.xml` 目前只引了 SIS/OCR/Moderation，照片与语音仍落本地盘。上云前需补 OBS SDK + 私有桶 + 临时签名 URL，否则容器重启会丢证据文件 |
| 消息队列 | DMS Kafka / RocketMQ | 可选；当前用任务表做队列，换 MQ 只需替换 `EdaTaskService.claim` 的投递侧 |
| 监控告警 | AOM / CES | 采集 `/actuator/prometheus` 与 stdout 日志 |
| 密钥 | CSMS / KMS | DB 口令、JWT_SECRET、AK/SK 走 Secret，不写进镜像与 ConfigMap |

> 为什么队列先用数据库：任务量在演示与试点期（每日数百条）远低于数据库承载能力，用 `status + CAS` 抢占即可保证不重不漏；引入 MQ 的收益要等并发上千后再评估，否则多一套组件就多一处可能失败的地方。

## 2. 部署顺序

```bash
# 1) 构建并推送镜像（项目根目录）
docker build --target api -t yinling-medguard:1.0.0 .
docker tag yinling-medguard:1.0.0 swr.cn-north-4.myhuaweicloud.com/ylysh/yinling-medguard:1.0.0
docker push swr.cn-north-4.myhuaweicloud.com/ylysh/yinling-medguard:1.0.0

# 2) 命名空间与配置
kubectl apply -f deploy/huawei-cloud/00-namespace-configmap.yaml
kubectl -n ylysh create secret generic ylysh-secret \
  --from-literal=DB_URL='jdbc:mysql://rds-ylysh.internal:3306/ylysh_db?useSSL=true&serverTimezone=Asia/Shanghai' \
  --from-literal=DB_USERNAME='ylysh_app' --from-literal=DB_PASSWORD='***' \
  --from-literal=JWT_SECRET='***' --from-literal=HUAWEI_AK='***' --from-literal=HUAWEI_SK='***'

# 3) 先起 API：Flyway 会自动执行 V1~V15 迁移
kubectl apply -f deploy/huawei-cloud/02-api-deployment.yaml
kubectl -n ylysh rollout status deploy/ylysh-api

# 4) 迁移完成、/readyz 为 200 后再起 Worker
kubectl apply -f deploy/huawei-cloud/03-worker-deployment.yaml
kubectl -n ylysh rollout status deploy/ylysh-worker

# 5) 入口
kubectl apply -f deploy/huawei-cloud/04-service-ingress.yaml
```

回滚：`kubectl -n ylysh rollout undo deploy/ylysh-api`（镜像回退）。数据库回滚脚本在 `src/main/resources/db/rollback/`（`V14`、`V15` 各一份，手工执行，**不做自动 downgrade**），执行前先 mysqldump；删表后还要清 `flyway_schema_history` 里对应版本号，否则旧镜像启动时 Flyway 会因「已应用但脚本缺失」校验失败。已产生真实任务的环境不建议回库——表能重建，历史不能。

## 3. 健康检查与发布

- `/healthz`：只证明进程活着，不查库。数据库抖动时不触发重启风暴。
- `/readyz`：查库 + 检查 `flyway_schema_history` 是否有失败记录；未就绪返回 503。
- 启动探针 `startupProbe` 给 150 秒余量，避免 Flyway 首次迁移被误判为启动失败。
- 滚动发布 `maxUnavailable: 0`，Worker 的 `preStop` 留 20 秒把在途任务跑完；跑不完的租约会由看门狗回收重排，不会丢任务。

## 4. 监控与告警

| 指标 | 来源 | 建议阈值 |
|---|---|---|
| 任务积压 | `SELECT status, COUNT(*) FROM eda_task GROUP BY status` | `QUEUED > 50` 持续 5 分钟告警 |
| 失败率 | `eda_task` 中 `FAILED/TIMEOUT` 占比（近 1 小时） | > 10% 告警 |
| P95 执行时长 | `TIMESTAMPDIFF(SECOND, started_at, finished_at)` | > 任务超时的 80% 告警 |
| 租约回收次数 | 日志关键字「看门狗回收租约」 | 5 分钟内 > 3 次告警 |
| 就绪状态 | `/readyz` 返回码 | 连续 2 次非 200 告警 |
| 模型/工具调用 | `/actuator/prometheus` 中 `eda_*` 与既有 `agent_*` | 失败率突增即告警 |

建议在 AOM 配两条组合告警：**积压增长 + Worker CPU 未上升**（说明 Worker 挂了）与**失败率上升 + 无发布动作**（说明外部依赖出问题）。

## 5. 备份与恢复

- RDS：开启自动备份（保留 7 天）+ binlog。恢复演练每季度一次，恢复到新实例后只改 `DB_URL` 即可，代码无状态。
- OBS：开启版本控制，桶策略仅允许内网 VPC endpoint 访问。
- 配置：ConfigMap/Secret 与镜像 tag 一并记录到发布单（`docs/release-log.md`），保证「哪个版本跑在哪套配置上」可追溯。
- 迁移脚本随镜像发布，禁止手工改生产表结构。

## 6. 配置模板三套

| 环境 | profile | Worker | 评测执行工具 | 说明 |
|---|---|---|---|---|
| 本地/联调 | `dev` | 开（单进程） | 是 | 演示数据 + 空口令 MySQL |
| 演示 | `prod` + `EDA_WORKER_THREADS=4` | 开 | 否 | 固定镜像 tag，禁改生产配置 |
| 生产 | `prod` | 开（≥2 副本） | 否 | 密钥走 CSMS，`EDA_EVAL_EXECUTE=false` |
