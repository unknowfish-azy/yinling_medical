# 生产部署与验证报告（2026-12-06）

- 目标服务器：47.110.73.0（生产演示环境）
- 部署开始：2026-12-06 10:14:23（服务器时间）
- 部署方式：本地制品打包 → SFTP 上传 → 服务器备份 → 切换 jar / 发布 dist → 健康门禁 → 接口验证
- 结论：**部署成功，本次修复项已生效，无阻断性残留问题**

## 一、部署制品

| 制品 | 版本指纹 | 说明 |
| --- | --- | --- |
| 后端 jar | SHA256 `8c135304…12b179`（68.64 MiB） | 含 V37 隐私同意迁移、/alerts 口径修复、首页小结兜底 |
| 前端 dist | index.html `2c43361d…c0487e`（135 个文件） | 含登录协议拦截、适老化、数字人收起、文案清理等修复 |
| dist 包 | `web-dist-20261206-v3.tar.gz` SHA256 `a74990e1…415ed1` | 1.32 MiB |

部署后服务器制品校验：

- `/opt/yinling/app/app.jar` = `8c135304…`（与本地一致）
- `/opt/yinling/web/dist/index.html` = `2c43361d…`（与本地、容器内 nginx 挂载一致）
- 构建产物内含新文案：`用户协议`（LoginView）、`展开剩余`（HomeIndex）、`收起数字人`（AiRobot）

## 二、部署流程与结果

1. **代码/制品准备**：`mvn -o "-Dmaven.test.skip=true" package`、`npm run build` 均成功。
2. **备份**（`/opt/yinling/backups/deploy-20261206-101423/`）：
   - `app.jar.prev`（`82837551…`）
   - `web-dist-prev.tar.gz`
   - `ylysh_db.post-v37.sql.gz`（399 KB，已通过 `gzip -t` 校验）
   - `SHA256SUMS`、`db-counts-after.txt`
   - 另有 jar 副本 `/opt/yinling/app/app.jar.bak-20261206-101423`、dist 副本 `/opt/yinling/web/dist.bak-20261206-101423`
3. **数据库迁移**：Flyway v36 → v37（`privacy consent`，仅新增 2 个可空列），耗时 0.071s，`success=1`。
4. **服务启动**：`Started YlyshApplication in 15.08 seconds`；健康检查第 18 秒转为 `UP`。
5. **前端发布**：清空旧 dist 后解包新包，135 个文件，首页 200。

## 三、专项功能验证

### 1. 待关注闭环（P0）

| 检查项 | 结果 |
| --- | --- |
| `GET /api/family/context` | `severeCount=24`、`sosCount=1`、`pendingCount=0`、7 条计划 |
| `GET /api/record/alerts` | HTTP 200、`total=24`、24 条记录全部为 `status=7`，`statusDesc=严重漏服`，`elderCount=1` |
| `GET /api/record/list?status=7` | `total=24`，`stats.severe=24` |
| 三处口径一致性 | 首页上下文 24 = 预警页 24 = 记录页 24，**已对齐** |

说明：接口返回字段为 `records`，前端 `getAlertList()` 已做 `data.records → list` 映射，页面可正常渲染。

### 2. 首页小结兜底（P1）

`GET /api/home/overview` 返回：

- `brief.attention` = **「有 24 条需关注的记录，建议看看具体说了什么。」**
- 不再出现「暂时没有需要关注的异常记录」；`facts.risk=65`、`facts.missed=7`、`facts.alerts=24` 与文案一致。

### 3. 绑定老人初始化（P0）

`POST /api/auth/login`（wang/123456）返回 `elders` 数组含 1 位老人（王秀兰），前端初始化逻辑已改为启动即拉取，不再依赖访问 /elders。

### 4. 其余接口

| 接口 | 结果 |
| --- | --- |
| `GET /api/medication-plan/list` | code=0，返回 7 条计划 |
| `GET /api/auth/me` | code=0 |
| `POST /api/auth/elder/login`（elder1） | code=0，正常返回 token |
| `GET /api/home/overview` | code=0，brief/facts 完整 |

### 5. 边界与鉴权

| 场景 | 期望 | 实测 |
| --- | --- | --- |
| 错误密码 | 业务失败提示 | HTTP 200 / code=1「账号或密码错误」 |
| 无 token 访问记录 | 401 | HTTP 401 / code=401「未登录，请先登录」 |
| 分页越界 `page=0&size=99999` | 参数归一化，不报 500 | HTTP 200 / code=0，page=1、size=50、返回 24 条 |
| 越权 `elderId=999999` | 拒绝 | code=1「无权查看该老人的数据」 |

### 6. 静态资源

- `/` = 200，`assets/index-Dn5Uyw-J.js` = 200，SPA 路由 `/records` = 200
- 首页哈希与本地 dist 完全一致（nginx 只读挂载已生效）

## 四、运行状态与资源

| 指标 | 数值 |
| --- | --- |
| 容器 | yinling-api Up / yinling-mysql Up (healthy) / yinling-web Up |
| 内存 | 总 1756 MB，已用 938 MB，可用 663 MB |
| 容器内存 | api 361.5 MiB (20.6%)、mysql 335.9 MiB (19.1%)、web 3.8 MiB |
| CPU | api 0.5%、mysql 0.7%，load 0.20 |
| 磁盘 | 40G 总量，剩余 27G（使用 30%） |
| 日志 | 近 30 分钟 `ERROR` 计数 = 0（仅 09:55 部署前一条 JSON 解析 WARN） |
| 数据量 | elder 3、medication_plan 10、dose_task 267、family_user 10、emergency_event 16，与部署前基线一致 |

## 五、残留问题与建议

1. **预部署数据库备份失效一次**：首次 `mysqldump` 因 `MYSQL_PWD` 转义失败生成 20 字节空文件；发现后已重新导出有效备份（`ylysh_db.post-v37.sql.gz`，399 KB）。V37 为纯新增可空列，且部署前后核心表行数一致，未造成数据影响。回滚脚本 `docs/db/rollback/U37__privacy_consent_rollback.sql` 可用。
2. **本次随代码上线了未提交的隐私同意功能**（V37、AuthController、前端登录门禁）：登录响应中 `privacyConsented=false`，家属首次登录会被要求同意协议，属预期但需产品确认。
3. **HTTPS 未启用**：仍为 `http://47.110.73.0`，账号密码明文传输，需绑定域名并配置证书后解决（部署侧，非代码）。
4. **前端交互未做浏览器 E2E**：本次以构建产物字符串与接口行为验证为主；数字人 z-index/收起、SOS 稍后处理、时间判定等 UI 行为建议上线后人工回归一次。
5. **演示账号仍默认展示**：需以 `VITE_DEMO_MODE=false` 重新构建才能在正式环境隐藏演示账号与管理入口。