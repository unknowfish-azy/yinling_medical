# 银铃药守 · 上线前最终确认检查清单（已补全责任人与证据）

- 版本：V2.0（在模板 V1.0 基础上补全「验证证据」「责任人」字段）
- 生成日期：2026-12-06
- 适用发布：全端功能发布 / P0 紧急修复发布
- 模板来源：[pre-release-final-confirmation-checklist.md](./pre-release-final-confirmation-checklist.md)
- 回滚方案：[p0-release-checklist-and-rollback-20261206.md](./p0-release-checklist-and-rollback-20261206.md)
- 变更记录：[p0-defect-fix-change-record-20261206.md](./p0-defect-fix-change-record-20261206.md)

---

## 〇、填写说明与责任矩阵

### 0.1 证据目录规范

本次发布所有证据统一落盘，路径作为「验证证据」列的唯一引用：

```bash
# 发布前创建（服务器执行）
RELEASE_ID="<版本号>-$(date +%Y%m%d-%H%M%S)"
EVID="/opt/yinling/evidence/$RELEASE_ID"
mkdir -p "$EVID"
echo "$EVID" > /opt/yinling/evidence/.current
```

**标准证据文件命名**（后续表格直接引用）：

| 文件名 | 内容 | 生成方式 |
|---|---|---|
| `01-health.json` | 健康检查原始响应 | 见第五章 5.1 |
| `02-health-summary.txt` | 健康检查判定结果 | 见第五章 5.1 |
| `03-artifact-sha256.txt` | 制品哈希比对结果 | 见第五章 5.2 |
| `04-container-status.txt` | 容器状态与重启次数 | `docker ps` + `docker inspect` |
| `05-flyway-history.txt` | Flyway 迁移记录 | 第六章 SQL |
| `06-data-consistency.txt` | 工单/消息数据一致性 | 第六章 SQL |
| `07-backend-test.log` | 后端单测输出 | `mvn -o test` |
| `08-frontend-build.log` | 前端构建输出 | `vite build` |
| `09-frontend-test.log` | 前端单测输出 | `vitest run` |
| `10-error-log.txt` | 发布后 10 分钟错误日志 | `docker logs` |
| `11-loadtest-summary.txt` | 压测指标摘要 | 见 `docs/performance/` |

本地证据目录：`E:\ICT\Medical\target\surefire-reports\`（后端）、`E:\ICT\Medical\docs\performance\`（压测）。

### 0.2 责任岗位与签字人

| 代码 | 岗位 | 默认责任人 | 备份人 | 签字职责 |
|---|---|---|---|---|
| TL | 技术负责人 | ＿＿＿＿ | ＿＿＿＿ | 终审、回滚决策 |
| BE | 后端负责人 | ＿＿＿＿ | ＿＿＿＿ | 后端代码与接口证据 |
| FE | 前端负责人 | ＿＿＿＿ | ＿＿＿＿ | 前端构建与页面证据 |
| QA | 测试负责人 | ＿＿＿＿ | ＿＿＿＿ | 功能、回归、兼容性 |
| DBA | 数据库管理员 | ＿＿＿＿ | ＿＿＿＿ | 迁移、备份、数据一致性 |
| OPS | 运维负责人 | ＿＿＿＿ | ＿＿＿＿ | 发布、监控、健康检查 |
| SEC | 安全负责人 | ＿＿＿＿ | ＿＿＿＿ | 扫描、敏感数据、权限 |
| PM | 产品负责人 | ＿＿＿＿ | ＿＿＿＿ | 需求验收、影响范围 |
| PMO | 项目经理 | ＿＿＿＿ | ＿＿＿＿ | 通知、归档、时间线 |

### 0.3 结论口径

`✅ 通过` / `⚠️ 有条件通过（注明条件与批准人）` / `❌ 不通过`。任一 ❌ 禁止上线；⚠️ 须 TL 书面批准。

---

## 一、功能验证确认

| 编号 | 检查项 | 确认标准 | 验证证据（路径 / 命令 / 产出） | 责任岗位 | 执行人签字 | 确认时间 | 结论 |
|---|---|---|---|---|---|---|---|
| F-01 | 需求点测试覆盖 | 全部需求点有用例，执行率与通过率 100% | `$EVID/f01-cases.csv`（用例编号、执行结果）；测试报告链接：＿＿ | QA | ＿＿ | ＿＿ | ☐ |
| F-02 | 缺陷收敛 | P0/P1 遗留 0；P2 遗留有规避方案 | 缺陷系统导出 `$EVID/f02-defects.csv`；P2 规避说明链接：＿＿ | QA / PM | ＿＿ | ＿＿ | ☐ |
| F-03 | 家属端全链路 | 登录→绑定→首页→计划→记录→预警→报告全通 | 录屏 `$EVID/f03-family.mp4`；关键页截图 `$EVID/f03-*.png` | QA | ＿＿ | ＿＿ | ☐ |
| F-04 | 社区端全链路 | 工作台→工单接/完/转/升级→消息→档案→上门存证全通 | 录屏 `$EVID/f04-community.mp4`；截图 `$EVID/f04-*.png` | QA | ＿＿ | ＿＿ | ☐ |
| F-05 | 老人端全链路 | 提醒→语音/拍照打卡→SOS→撤销/补记全通 | 真机录屏 `$EVID/f05-elder.mp4` | QA | ＿＿ | ＿＿ | ☐ |
| F-06 | 管理端关键功能 | 登录、机构/人员/药品库/审计查询可用 | 截图 `$EVID/f06-admin-*.png` | QA / BE | ＿＿ | ＿＿ | ☐ |
| F-07 | 统计一致性 | 看板分项之和 = 全部；标红数 = 超时统计 | `$EVID/06-data-consistency.txt`（见 6.3 SQL） | BE | ＿＿ | ＿＿ | ☐ |
| F-08 | 边界场景 | 空数据/多绑定/跨社区/超长文本/重复提交无 500 | 用例执行记录 `$EVID/f08-boundary.txt` | QA / BE | ＿＿ | ＿＿ | ☐ |
| F-09 | 异常场景 | 断网/超时/DB 不可用/三方失败均可降级并有提示 | 演练记录 `$EVID/f09-degrade.txt`；断网录屏 | QA / BE | ＿＿ | ＿＿ | ☐ |
| F-10 | 权限与越权 | 跨老人/跨社区/无令牌均拒绝，审计有记录 | 用例结果 `$EVID/f10-authz.txt`；审计表导出 | QA / SEC | ＿＿ | ＿＿ | ☐ |
| F-11 | 回归测试 | 核心用例集 100% 通过，无新增失败 | `$EVID/f11-regression.txt`；报告链接：＿＿ | QA | ＿＿ | ＿＿ | ☐ |
| F-12 | 模块抽检 | 未触碰模块抽检通过 | `$EVID/f12-spotcheck.txt` | QA | ＿＿ | ＿＿ | ☐ |

---

## 二、质量与性能确认

| 编号 | 检查项 | 确认标准 | 验证证据（路径 / 命令 / 产出） | 责任岗位 | 执行人签字 | 确认时间 | 结论 |
|---|---|---|---|---|---|---|---|
| Q-01 | 后端编译与单测 | 失败 0、错误 0 | `$EVID/07-backend-test.log`；本地 `target/surefire-reports/` | BE | ＿＿ | ＿＿ | ☐ |
| Q-02 | 前端构建与单测 | build 成功、216 例通过 | `$EVID/08-frontend-build.log`、`09-frontend-test.log` | FE | ＿＿ | ＿＿ | ☐ |
| Q-03 | 接口响应时间 | p95 与基线偏差 ≤5% | `$EVID/11-loadtest-summary.txt`；[压测报告](file:///E:/ICT/Medical/docs/performance/loadtest-30conc-report-20261206.md) | QA | ＿＿ | ＿＿ | ☐ |
| Q-04 | 并发承载 | 1.5 倍峰值压测错误率 0 | 同上，附 `$EVID/11-loadtest-*.log` | QA / OPS | ＿＿ | ＿＿ | ☐ |
| Q-05 | 资源水位 | CPU <80%、内存不超限、无 OOM | `docker stats` 采样 `$EVID/q05-stats.txt`；`docker logs yinling-api | grep -i oom` | OPS | ＿＿ | ＿＿ | ☐ |
| Q-06 | 浏览器兼容 | Chrome/Edge/Safari 最新两版通过 | 兼容矩阵 `$EVID/q06-browsers.xlsx` | QA | ＿＿ | ＿＿ | ☐ |
| Q-07 | 终端兼容 | 1440/1920/768/390/375 无横向滚动；iOS/Android 真机各 1 台 | 截图 `$EVID/q07-*.png`；真机录屏 | QA | ＿＿ | ＿＿ | ☐ |
| Q-08 | 安全扫描 | 无高危/严重漏洞，无硬编码密钥 | 扫描报告 `$EVID/q08-scan.pdf`；`grep -rn "password=" src/` 结果 | SEC | ＿＿ | ＿＿ | ☐ |
| Q-09 | 敏感数据 | 日志无手机号/住址/密码明文；接口按权限裁剪 | 抽样日志 `$EVID/q09-log-sample.txt`；代码审查记录 | SEC | ＿＿ | ＿＿ | ☐ |
| Q-10 | 代码审查 | 每个变更 ≥1 名非作者评审通过 | MR 链接：＿＿；评审导出 `$EVID/q10-review.txt` | TL | ＿＿ | ＿＿ | ☐ |

---

## 三、配置与环境确认

| 编号 | 检查项 | 确认标准 | 验证证据（路径 / 命令 / 产出） | 责任岗位 | 执行人签字 | 确认时间 | 结论 |
|---|---|---|---|---|---|---|---|
| E-01 | 生产配置项 | 无演示默认值、无占位符、无硬编码密钥 | `$EVID/e01-env.txt`：`grep -E 'change-me|localhost|123456' /opt/yinling/.env` 应为空 | OPS | ＿＿ | ＿＿ | ☐ |
| E-02 | 配置差异核对 | 预发与生产逐项比对，差异有说明 | `$EVID/e02-config-diff.txt`（脱敏后） | OPS | ＿＿ | ＿＿ | ☐ |
| E-03 | 第三方连通性 | 华为云 OCR/SIS/TTS/SMS、大模型可用且可降级 | `$EVID/e03-thirdparty.txt`；探测接口返回码 | BE / OPS | ＿＿ | ＿＿ | ☐ |
| E-04 | 数据库迁移 | 版本连续；预发布已成功执行 | `$EVID/05-flyway-history.txt`（见 6.2） | DBA | ＿＿ | ＿＿ | ☐ |
| E-05 | 数据完整性 | 迁移前后关键表行数与抽样字段一致 | `$EVID/06-data-consistency.txt` | DBA | ＿＿ | ＿＿ | ☐ |
| E-06 | 数据备份 | 库表与制品备份可解压、可恢复 | `/opt/yinling/backups/<BK>/` 清单；`gunzip -t` 结果 `$EVID/e06-backup.txt` | DBA | ＿＿ | ＿＿ | ☐ |
| E-07 | 静态资源版本 | dist 与制品哈希一致 | `$EVID/03-artifact-sha256.txt`（含 dist/index.html 哈希） | FE / OPS | ＿＿ | ＿＿ | ☐ |
| E-08 | 发布配置核对 | jar 路径、挂载、端口、健康检查与方案一致 | `docker compose config > $EVID/e08-compose.txt`；与备份 diff | OPS | ＿＿ | ＿＿ | ☐ |
| E-09 | 灰度/全量策略 | 灰度比例、观察时长、放量条件明确；或确认全量 | 方案链接：＿＿；`$EVID/e09-strategy.md` | TL | ＿＿ | ＿＿ | ☐ |
| E-10 | 域名与证书 | 证书剩余 >30 天、解析正确、80→443 跳转可用 | `$EVID/e10-cert.txt`：`openssl x509 -enddate`、`curl -I http://域名` | OPS | ＿＿ | ＿＿ | ☐ |

---

## 四、发布准备确认

| 编号 | 检查项 | 确认标准 | 验证证据（路径 / 命令 / 产出） | 责任岗位 | 执行人签字 | 确认时间 | 结论 |
|---|---|---|---|---|---|---|---|
| R-01 | 回滚方案有效 | 触发条件量化、步骤可执行、预发布演练成功 | [回滚方案](file:///E:/ICT/Medical/docs/release/p0-release-checklist-and-rollback-20261206.md)；演练记录 `$EVID/r01-drill.md` | TL | ＿＿ | ＿＿ | ☐ |
| R-02 | 回滚时限 | 前端/配置/应用三级均 ≤5 分钟启动 | 演练计时 `$EVID/r02-timing.txt`（A/B/C 三级各一行） | OPS | ＿＿ | ＿＿ | ☐ |
| R-03 | 发布操作手册 | 准备/执行/验证/回滚四节齐全 | 手册链接：＿＿；版本号：＿＿ | OPS | ＿＿ | ＿＿ | ☐ |
| R-04 | 发布账号权限 | 可执行 compose、目录写、mysqldump | `$EVID/r04-perm.txt`：`docker compose version`、`touch /opt/yinling/.permtest` | OPS | ＿＿ | ＿＿ | ☐ |
| R-05 | 协作方通知 | 客服/运营/值班研发/DBA 确认收到 | 群通知截图 `$EVID/r05-notify.png` | PMO | ＿＿ | ＿＿ | ☐ |
| R-06 | 值班安排 | 研发/运维/DBA/测试各 1 人在线 | 值班表 `$EVID/r06-oncall.md` | PMO | ＿＿ | ＿＿ | ☐ |
| R-07 | 监控告警 | 5xx、p95、重启、连接数、消息增速告警已启用 | 告警配置截图 `$EVID/r07-alerts.png` | OPS | ＿＿ | ＿＿ | ☐ |
| R-08 | 观察看板 | 错误率/延迟/业务量看板可打开 | 看板链接：＿＿；截图 `$EVID/r08-dashboard.png` | OPS | ＿＿ | ＿＿ | ☐ |

---

## 五、应急与兜底确认

| 编号 | 检查项 | 确认标准 | 验证证据（路径 / 命令 / 产出） | 责任岗位 | 执行人签字 | 确认时间 | 结论 |
|---|---|---|---|---|---|---|---|
| B-01 | 故障响应预案 | 分级、上报路径、决策人、对外口径明确 | 预案链接：＿＿；`$EVID/b01-plan.md` | TL | ＿＿ | ＿＿ | ☐ |
| B-02 | 回滚演练 | 至少完成一次真实回滚，恢复时间达标 | `$EVID/r01-drill.md`、`$EVID/r02-timing.txt` | OPS / QA | ＿＿ | ＿＿ | ☐ |
| B-03 | 数据回滚边界 | 明确可恢复/不可恢复，不可恢复项书面确认 | 确认单 `$EVID/b03-data-risk.pdf` | DBA / TL | ＿＿ | ＿＿ | ☐ |
| B-04 | 业务影响范围 | 受影响用户/页面/接口及降级能力明确 | 清单 `$EVID/b04-impact.md` | PM / TL | ＿＿ | ＿＿ | ☐ |
| B-05 | 止血手段 | 每个高风险变更至少 1 个可立即执行的止血手段 | `$EVID/b05-mitigation.md`（含开关/限流/停任务/回滚命令） | BE | ＿＿ | ＿＿ | ☐ |
| B-06 | 外部依赖兜底 | 短信/OCR/模型失败可降级并有提示 | 降级验证 `$EVID/f09-degrade.txt` | BE | ＿＿ | ＿＿ | ☐ |
| B-07 | 值班支持 | 发布后 2 小时保持原班人马 | `$EVID/r06-oncall.md` | PMO | ＿＿ | ＿＿ | ☐ |
| B-08 | 升级机制 | P0 故障 5 分钟上报、10 分钟决定回滚 | 预案条款截图 `$EVID/b08-escalation.png` | TL | ＿＿ | ＿＿ | ☐ |

---

## 六、专项命令：健康检查与制品哈希校验

以下能力已固化为可执行脚本（仓库内路径 → 生产部署路径）：

| 脚本 | 仓库路径 | 生产路径 | 适用环境 |
|---|---|---|---|
| 健康检查 | `scripts/release/verify-health.sh` | `/opt/yinling/scripts/release/verify-health.sh` | Linux / Docker |
| 健康检查（本地） | `scripts/release/verify-health.ps1` | — | Windows PowerShell 7 |
| 制品哈希 | `scripts/release/verify-artifact.sh` | `/opt/yinling/scripts/release/verify-artifact.sh` | Linux / Docker |
| 制品哈希（本地） | `scripts/release/verify-artifact.ps1` | — | Windows PowerShell 7 |

脚本统一约定：退出码 `0`=通过、`1`=失败、`2`=证据目录不可写；证据目录通过 `EVID` 环境变量或 `-EvidenceDir` 参数指定。以下为等价的命令说明，便于评审时逐行核对。

### 6.1 健康检查（完整参数 + 校验逻辑）

```bash
#!/usr/bin/env bash
# 用途：发布后健康检查，产出 01-health.json / 02-health-summary.txt
# 执行：bash -c "$(cat <<'EOF' ... EOF)" 或保存为 /opt/yinling/scripts/verify-health.sh
set -uo pipefail

EVID="${EVID:-$(cat /opt/yinling/evidence/.current 2>/dev/null)}"
[ -d "$EVID" ] || { echo "[FAIL] 证据目录不存在：$EVID"; exit 2; }

BASE="http://127.0.0.1:8080"          # 后端直连地址
PROXY="http://127.0.0.1/backend"      # 经 Nginx 的地址（/backend/ → /）
TIMEOUT=5                             # 单次超时（秒）
RETRIES=12                            # 最多重试次数
INTERVAL=5                            # 重试间隔（秒）

check() {                             # $1=名称 $2=URL $3=输出文件
  local name="$1" url="$2" out="$3" code body i
  for ((i=1; i<=RETRIES; i++)); do
    code=$(curl -sS -o "$out" -w '%{http_code}' --max-time "$TIMEOUT" "$url" 2>/dev/null || echo 000)
    if [ "$code" = "200" ] && grep -q '"status":"UP"' "$out"; then
      echo "[PASS] $name HTTP=$code 第 ${i} 次探测成功 URL=$url"
      return 0
    fi
    sleep "$INTERVAL"
  done
  echo "[FAIL] $name HTTP=$code 连续 ${RETRIES} 次未通过 URL=$url"
  return 1
}

rc=0
check "后端直连"        "$BASE/actuator/health"        "$EVID/01-health.json"        || rc=1
check "Nginx 反向代理"  "$PROXY/actuator/health"       "$EVID/01-health-proxy.json"  || rc=1

# 依赖组件判定：application.yml 开启 show-details=always，响应含 components.db / components.redis
if grep -q '"db":{"status":"UP"' "$EVID/01-health.json" 2>/dev/null; then
  echo "[PASS] 数据库组件 UP"
else
  echo "[FAIL] 数据库组件非 UP，请检查 DB_URL/账号/连接数"; rc=1
fi

# 容器健康状态（compose healthcheck）
healthy=$(docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' yinling-api 2>/dev/null)
if [ "$healthy" = "healthy" ] || [ "$healthy" = "none" ]; then
  echo "[PASS] 容器健康状态=$healthy"
else
  echo "[FAIL] 容器健康状态=$healthy"; rc=1
fi

# 前端入口可用（HTTP 200）
home=$(curl -s -o /dev/null -w '%{http_code}' --max-time "$TIMEOUT" http://127.0.0.1/ 2>/dev/null)
[ "$home" = "200" ] && echo "[PASS] 首页 HTTP=$home" || { echo "[FAIL] 首页 HTTP=$home"; rc=1; }

{
  echo "检查时间：$(date '+%F %T %Z')"
  echo "后端直连：$BASE/actuator/health"
  echo "代理地址：$PROXY/actuator/health"
  echo "最终结论：$([ $rc -eq 0 ] && echo PASS || echo FAIL)"
} > "$EVID/02-health-summary.txt"

echo "证据已写入：$EVID/01-health.json、$EVID/02-health-summary.txt"
exit "$rc"
```

**结果校验逻辑**

| 判定 | 条件 | 处理 |
|---|---|---|
| 通过 | HTTP 200 且响应含 `"status":"UP"`，且 `components.db.status=UP`，容器状态 `healthy`/`none`，首页 200 | 记 ✅，证据写入 `01/02` |
| 失败 | 12 次（约 60 秒）内未满足任一条 | 记 ❌，触发回滚决策（见回滚方案 4.1） |
| 退出码 | `0`=通过，`1`=失败，`2`=证据目录缺失 | CI/发布脚本据此阻断 |

**常见失败定位**

```bash
docker logs --tail 100 yinling-api | grep -Ei "error|exception|validate failed"
docker exec -i yinling-mysql mysqladmin ping -uroot -p"$DB_ROOT_PASSWORD"
curl -sS -i http://127.0.0.1:8080/actuator/health | head -20
```

### 6.2 制品哈希校验（完整参数 + 校验逻辑）

**A. 本地构建产物（Windows / PowerShell）**

```powershell
cd E:\ICT\Medical
$jar = "target\yinling-medguard-1.0.0-SNAPSHOT.jar"
if (-not (Test-Path $jar)) { throw "未找到构建产物：$jar" }
$hash = (Get-FileHash $jar -Algorithm SHA256).Hash.ToLower()
$size = (Get-Item $jar).Length
"$hash  $jar  size=$size" | Tee-Object -FilePath target\artifact-sha256.txt
```

**B. 服务器端比对（Linux bash）**

```bash
#!/usr/bin/env bash
# 用途：发布制品一致性校验，产出 03-artifact-sha256.txt
set -uo pipefail

EVID="${EVID:-$(cat /opt/yinling/evidence/.current 2>/dev/null)}"
[ -d "$EVID" ] || { echo "[FAIL] 证据目录不存在：$EVID"; exit 2; }

APP_JAR="/opt/yinling/app/app.jar"                     # 容器实际挂载的 jar
REL_JAR="/opt/yinling/releases/current/app.jar"        # 发布包中的 jar
WEB_IDX="/opt/yinling/web/dist/index.html"             # 前端入口
EXPECTED="${EXPECTED_SHA256:-}"                        # 由发布单提供的基线哈希

rc=0
hash_of() { sha256sum "$1" 2>/dev/null | awk '{print $1}'; }

[ -f "$APP_JAR" ] || { echo "[FAIL] 缺少 $APP_JAR"; exit 1; }
[ -f "$REL_JAR" ] || { echo "[FAIL] 缺少 $REL_JAR"; exit 1; }

APP_SHA=$(hash_of "$APP_JAR")
REL_SHA=$(hash_of "$REL_JAR")
APP_SIZE=$(stat -c '%s' "$APP_JAR")
APP_MTIME=$(stat -c '%y' "$APP_JAR")

echo "APP_JAR  = $APP_JAR"
echo "APP_SHA  = $APP_SHA"
echo "REL_SHA  = $REL_SHA"
echo "APP_SIZE = $APP_SIZE bytes"
echo "APP_MTIME= $APP_MTIME"

# 1) 运行制品与发布包必须一致
if [ "$APP_SHA" = "$REL_SHA" ]; then
  echo "[PASS] 运行 jar 与发布包一致"
else
  echo "[FAIL] 运行 jar 与发布包不一致"; rc=1
fi

# 2) 与发布单基线哈希比对（未提供基线视为不通过）
if [ -z "$EXPECTED" ]; then
  echo "[FAIL] 未提供 EXPECTED_SHA256 基线，无法确认制品来源"; rc=1
elif [ "$APP_SHA" = "$(echo "$EXPECTED" | tr 'A-Z' 'a-z')" ]; then
  echo "[PASS] 与发布单基线哈希一致"
else
  echo "[FAIL] 与发布单基线哈希不一致：expected=$EXPECTED"; rc=1
fi

# 3) 容器内 jar 与宿主机一致（jar 以只读方式挂载到 /app/app.jar）
IN_SHA=$(docker exec yinling-api sha256sum /app/app.jar 2>/dev/null | awk '{print $1}')
if [ "$IN_SHA" = "$APP_SHA" ]; then
  echo "[PASS] 容器内 jar 与宿主机一致"
else
  echo "[FAIL] 容器内 jar 不一致：in=$IN_SHA host=$APP_SHA"; rc=1
fi

# 4) 前端入口哈希（用于与发布单比对）
if [ -f "$WEB_IDX" ]; then
  IDX_SHA=$(hash_of "$WEB_IDX")
  echo "WEB_INDEX_SHA = $IDX_SHA"
  echo "[INFO] 请与发布包 dist/index.html 的哈希比对"
else
  echo "[FAIL] 缺少 $WEB_IDX"; rc=1
fi

{
  echo "校验时间：$(date '+%F %T %Z')"
  echo "APP_JAR=$APP_JAR"
  echo "APP_SHA256=$APP_SHA"
  echo "REL_SHA256=$REL_SHA"
  echo "EXPECTED_SHA256=${EXPECTED:-<未提供>}"
  echo "WEB_INDEX_SHA256=${IDX_SHA:-<缺失>}"
  echo "SIZE_BYTES=$APP_SIZE"
  echo "MTIME=$APP_MTIME"
  echo "最终结论：$([ $rc -eq 0 ] && echo PASS || echo FAIL)"
} > "$EVID/03-artifact-sha256.txt"

echo "证据已写入：$EVID/03-artifact-sha256.txt"
exit "$rc"
```

**执行示例**

```bash
# 从本地构建日志或发布单摘取基线哈希后执行
EXPECTED_SHA256="<发布单登记的 sha256>" \
  EVID="$(cat /opt/yinling/evidence/.current)" \
  bash /opt/yinling/scripts/verify-artifact.sh
```

**结果校验逻辑**

| 判定 | 条件 | 处理 |
|---|---|---|
| 通过 | 运行 jar = 发布包 jar = 发布单基线；容器内 jar 一致；`03-artifact-sha256.txt` 结论为 PASS | 记 ✅ |
| 失败 | 任一哈希不一致或未提供基线 | 记 ❌，停止发布并重新上传制品 |
| 退出码 | `0`=通过，`1`=不一致，`2`=证据目录缺失 | 作为发布脚本门禁 |

### 6.3 数据一致性校验（配套证据 `06-data-consistency.txt`）

```bash
docker exec -i yinling-mysql mysql -uroot -p"$DB_ROOT_PASSWORD" ylysh_db --table <<'SQL' \
  | tee "$EVID/06-data-consistency.txt"
-- 1) 工单分项（互斥口径下应等于 total）
SELECT COUNT(*) AS total,
       SUM(status = 0) AS pending,
       SUM(status = 1) AS processing,
       SUM(status = 2) AS done,
       SUM(status = 3) AS overdue
FROM community_work_order;

-- 2) 未读消息重复组（应为 0）
SELECT COUNT(*) AS duplicate_groups FROM (
  SELECT user_id, order_id, type
  FROM community_notification
  WHERE read_flag = 0 AND order_id IS NOT NULL
  GROUP BY user_id, order_id, type
  HAVING COUNT(*) > 1
) t;

-- 3) 迁移记录
SELECT version, description, success, execution_time
FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 5;
SQL
```

---

## 七、一票否决项（红线）

- [ ] 存在未修复的 P0 缺陷
- [ ] 登录 / 打卡 / SOS / 工单处置任一不可用
- [ ] 数据库迁移未在预发布成功执行
- [ ] 发布前备份未完成或不可恢复
- [ ] 回滚方案未演练或无法 5 分钟内启动
- [ ] 生产配置存在默认值、占位符或硬编码密钥
- [ ] 健康检查未通过（`02-health-summary.txt` 非 PASS）
- [ ] 制品哈希不一致或未提供基线（`03-artifact-sha256.txt` 非 PASS）
- [ ] 无监控告警或告警未通知到值班人
- [ ] 发布窗口内无值班研发/运维/DBA

---

## 八、最终上线审批

| 角色 | 审批意见 | 签字 | 时间 |
|---|---|---|---|
| 后端负责人（BE） | ＿＿＿＿＿＿＿＿ | ＿＿ | ＿＿ |
| 前端负责人（FE） | ＿＿＿＿＿＿＿＿ | ＿＿ | ＿＿ |
| 测试负责人（QA） | ＿＿＿＿＿＿＿＿ | ＿＿ | ＿＿ |
| 安全负责人（SEC） | ＿＿＿＿＿＿＿＿ | ＿＿ | ＿＿ |
| DBA | ＿＿＿＿＿＿＿＿ | ＿＿ | ＿＿ |
| 运维负责人（OPS） | ＿＿＿＿＿＿＿＿ | ＿＿ | ＿＿ |
| 产品负责人（PM） | ＿＿＿＿＿＿＿＿ | ＿＿ | ＿＿ |
| 技术负责人（TL，终审） | ＿＿＿＿＿＿＿＿ | ＿＿ | ＿＿ |

**上线结论**：□ 批准上线　□ 有条件批准（条件：＿＿＿＿）　□ 不批准
**批准时间**：20＿＿年＿＿月＿＿日 ＿＿:＿＿

---

## 九、发布后 30 分钟观察（证据回填）

| 观察项 | 通过标准 | 实测值 | 证据文件 | 确认人 | 时间 |
|---|---|---|---|---|---|
| 健康检查 | 01/02 均 PASS | ＿＿ | `01-health.json`、`02-health-summary.txt` | OPS | ＿＿ |
| 制品哈希 | 03 PASS | ＿＿ | `03-artifact-sha256.txt` | OPS | ＿＿ |
| 5xx 比例 | <0.5% | ＿＿% | 监控截图 `$EVID/obs-5xx.png` | OPS | ＿＿ |
| 核心接口 p95 | 与基线偏差 ≤5% | ＿＿ms | `11-loadtest-summary.txt` | QA | ＿＿ |
| 错误日志 | 无 ERROR 突增 | ＿＿条 | `10-error-log.txt` | BE | ＿＿ |
| 业务量 | 与昨日同时段偏差 ≤20% | ＿＿ | 看板截图 | PM | ＿＿ |
| 数据一致性 | 分项之和=全部 | ＿＿ | `06-data-consistency.txt` | BE | ＿＿ |
| 容器稳定 | 无重启/OOM | ＿＿ | `04-container-status.txt` | OPS | ＿＿ |

**发布经理签字**：＿＿＿＿　**时间**：＿＿＿＿　**结论**：□ 成功　□ 观察中　□ 已回滚（等级：＿＿）

---

## 十、归档

| 归档项 | 存放位置 | 归档人 | 时间 |
|---|---|---|---|
| 本清单（签字版） | ＿＿＿＿ | PMO | ＿＿ |
| 证据目录 `$EVID` | `/opt/yinling/evidence/<RELEASE_ID>/` | OPS | ＿＿ |
| 测试/压测报告 | `docs/performance/` | QA | ＿＿ |
| 回滚演练记录 | `$EVID/r01-drill.md` | OPS | ＿＿ |
| 备份清单 | `/opt/yinling/backups/<BK>/` | DBA | ＿＿ |