# 多环境配置与切换说明

适用：`e:\ICT\Medical` 后端启动器（`scripts/start-app.ps1` / `start-app.sh`）。
目标：同一套脚本，通过 `--env <名称>` 加载不同环境配置，实现开发、测试、预发布、生产的平滑切换；敏感凭据不进入代码与仓库。

## 1. 环境矩阵

| 环境 | 配置文件 | Spring Profile | 建议端口 | 数据库 | 密钥要求 |
| --- | --- | --- | --- | --- | --- |
| 开发 dev | `scripts/env.dev` | `dev` | 8080 | 本地 `ylysh_db_dev` | 可用开发默认值 |
| 测试 test | `scripts/env.test` | `prod` | 8180 | `ylysh_db_test` | 必须独立 |
| 预发布 staging | `scripts/env.staging` | `prod` | 8280 | `ylysh_db_staging` | 必须独立于生产 |
| 生产 prod | `scripts/env.prod` | `prod` | 8080 | `ylysh_db` | 必须 ≥32 位且非占位符 |

> 说明：Spring 只有 `dev` / `prod` 两套 profile（对应 `application-dev.yml` / `application-prod.yml`）。
> test 与 staging 复用 `prod` profile（关闭调试面），环境差异靠配置文件与数据库隔离实现。

模板文件：`scripts/env.dev.example`、`env.test.example`、`env.staging.example`、`env.prod.example`。

## 2. 变量命名规范

1. **同一变量名跨环境不变**，环境差异只体现在不同文件的值里（避免 `DEV_DB_HOST`、`PROD_DB_HOST` 这类分支命名）；
2. 统一前缀分组：
   - 运行：`APP_PROFILE`、`DEPLOY_ENV`、`SERVER_PORT`、`JAVA_OPTS`
   - 数据库：`DB_HOST`、`DB_PORT`、`DB_NAME`、`DB_USERNAME`、`DB_PASSWORD`、`DB_PARAMS`、`DB_URL`（可选，优先）
   - 安全：`JWT_SECRET`
   - 日志：`LOG_FILE`、`LOG_LEVEL`、`APP_LOG_LEVEL`
   - 外部能力：`HUAWEI_*`、`AGENT_LLM_*`
3. `DEPLOY_ENV` 仅用于标识当前环境并写入日志，**不要**用它拼接数据库名或密钥；
4. 环境专属值一律写入对应 `env.<名称>` 文件，模板中必须保持占位符（`change-me` / `replace-with-...`），启动器会拒绝未替换的占位符。

## 3. 优先级规则

从高到低：

```
当前进程环境变量（CI/容器注入）
  > --env-file 指定的文件
  > --env <名称> 对应的 scripts/env.<名称>
  > scripts/env
  > 根目录 .env
```

- 已存在的环境变量**不会被文件覆盖**，便于容器编排与 CI Secret 覆盖单值；
- 同一层内先出现的生效，不会合并多个文件。

## 4. 加载逻辑

```bash
# Linux / macOS
./scripts/start-app.sh --env dev
./scripts/start-app.sh --env test
./scripts/start-app.sh --env staging
./scripts/start-app.sh --env prod
./scripts/start-app.sh --env-file /etc/ylysh/prod.env   # 显式路径，优先级更高
```

```powershell
# Windows
.\scripts\start-app.ps1 -Env dev
.\scripts\start-app.ps1 -Env prod
.\scripts\start-app.ps1 -EnvFile D:\cfg\prod.env
```

解析规则：
- `--env dev` → 查找 `scripts/env.dev`；不存在则报错并给出复制模板的命令，**不会**自动使用 `.example`（避免拿占位符启动）；
- 文件按行解析 `KEY=VALUE`，支持 `#` 整行注释与首尾引号，不做变量展开。

## 5. 首次初始化与切换

```bash
# 初始化某个环境（一次性）
cp scripts/env.prod.example scripts/env.prod
chmod 600 scripts/env.prod          # 仅本人可读写
vi scripts/env.prod                 # 填 DB_PASSWORD、JWT_SECRET

# 切换环境只需改参数
./scripts/start-app.sh --env staging
```

```powershell
Copy-Item scripts\env.prod.example scripts\env.prod
icacls scripts\env.prod /inheritance:r /grant:r "$($env:USERNAME):R"
notepad scripts\env.prod
.\scripts\start-app.ps1 -Env prod
```

## 6. 配置校验

启动器在拉起 Java 进程前完成以下校验，任一失败立即退出：

| 校验项 | 规则 | 失败退出码 |
| --- | --- | --- |
| 配置文件 | `--env` 对应文件必须存在 | 1 |
| 必填凭据 | `DB_URL` 或 `DB_HOST/DB_NAME/DB_USERNAME/DB_PASSWORD` | 1 |
| 占位符 | 拒绝 `change-me`、`replace...`、`your-...` 等 | 1 |
| JWT | `prod` profile 下 ≥32 位且非占位符 | 1 |
| JDK | 主版本 ≥17 | 2 |
| 产物 | jar 存在（或 `--build`） | 2 |
| 端口 | 目标端口未被占用 | 2 |
| 数据库 | TCP 可达 + 真实账号 `SELECT 1` | 3 |

示例错误：

```
[错误] 未找到 .../scripts/env.dev，请先执行 cp scripts/env.dev.example scripts/env.dev 并填写
[错误] JWT_SECRET 必须是 ≥32 位且非占位符的随机字符串（prod 必填）
[错误] 数据库凭据校验失败：DB_FAIL 1045 Access denied for user ...
```

## 7. 敏感凭据安全处理

1. **不入库**：`.gitignore` 已忽略 `scripts/env` 与 `scripts/env.*`，仅保留 `*.example`；
2. **最小权限**：Linux/macOS `chmod 600`；Windows `icacls` 仅当前用户可读；
3. **生产不落盘**：使用 KMS / Vault / 云密钥管理，启动时注入环境变量；
4. **不走命令行**：密码通过 `DB_CHECK_PASSWORD` 环境变量传给校验工具，避免进程列表泄漏；
5. **独立密钥**：dev/test/staging/prod 的 `JWT_SECRET` 与数据库账号互不复用；
6. **最小数据库权限**：Flyway 需 DDL，业务账号仅授予所需库的 DML/DDL，禁止 `GRANT ALL`；
7. **轮换**：`JWT_SECRET` 轮换会让已签发 token 失效，安排在低峰期并提前通知。

## 8. 容器化部署

```bash
# 直接用 env 文件注入（文件挂载为只读，避免打进镜像）
docker run -d --name ylysh-api \
  --env-file /etc/ylysh/prod.env \
  -p 8080:8080 \
  ylysh-api:1.0.0
```

`docker-compose.yml` 片段：

```yaml
services:
  api:
    image: ylysh-api:1.0.0
    env_file:
      - ./env/prod.env        # 不提交仓库，由部署机提供
    environment:
      - APP_PROFILE=prod
    ports:
      - "8080:8080"
```

要点：
- **不要** `COPY .env` 进镜像；镜像内不保存任何凭据；
- Kubernetes 用 `Secret` + `envFrom`，不要把值写进 ConfigMap；
- 容器内仍可使用启动器，但推荐直接 `java -jar`，由编排系统负责健康检查。

## 9. CI/CD 集成

GitHub Actions（Secret 注入，绝不打印）：

```yaml
jobs:
  deploy-test:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with: { distribution: temurin, java-version: '17' }
      - name: Build
        run: mvn -B -DskipTests package
      - name: Run with test env
        env:
          DB_HOST: ${{ secrets.TEST_DB_HOST }}
          DB_PORT: '3306'
          DB_NAME: ${{ secrets.TEST_DB_NAME }}
          DB_USERNAME: ${{ secrets.TEST_DB_USER }}
          DB_PASSWORD: ${{ secrets.TEST_DB_PASSWORD }}
          JWT_SECRET: ${{ secrets.TEST_JWT_SECRET }}
          APP_PROFILE: prod
        run: |
          chmod +x scripts/start-app.sh
          ./scripts/start-app.sh --timeout 180
```

说明：
- 环境变量直接由 secrets 注入时，无需生成 env 文件（优先级最高）；
- 若流水线要求文件方式，用 `umask 077` 写临时文件并在 job 结束删除；
- GitLab CI 使用 `variables:` + `masked`，Jenkins 使用 `withCredentials`。

## 10. 验证与回滚

```bash
# 启动后验证
curl -s http://127.0.0.1:8080/actuator/health
# 期望：{"status":"UP",...}

# 确认实际加载的环境（日志首行）
grep "DEPLOY_ENV" logs/app-*.out.log
# 或启动时输出：已加载 .../scripts/env.staging（DEPLOY_ENV=staging）
```

回滚：保留上一版本 `env.<环境>` 副本（权限 600），切回时恢复文件并重启；数据库回滚按 Flyway 迁移脚本执行，详见部署清单。

## 11. 常见误区

| 误区 | 正确做法 |
| --- | --- |
| 用 `APP_PROFILE=test` 启动 | 不存在的 profile 会导致配置缺失；test 环境用 `APP_PROFILE=prod` |
| 把 staging 密钥复制到 prod | 密钥必须独立，泄露影响面可控 |
| 在 CI 日志里 `echo $DB_PASSWORD` | 任何情况都不要打印凭据 |
| 直接改 `env.prod.example` 填真实值 | 模板会被提交；应复制成 `env.prod` 再填 |
| 多环境共用同一数据库 | 用 `DB_NAME` 隔离，避免测试数据污染生产 |