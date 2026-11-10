# 银铃药守 · 后端接口文档

基础地址：`http://localhost:8080`
前端开发环境统一通过 Vite 代理访问：`/backend/**` → `http://localhost:8080/**`。

## 统一约定

- 返回结构：`{ "code": 0, "message": "ok", "data": ... }`，`code = 0` 表示成功，其他为失败。
- 鉴权：除 `/api/auth/**`、`/api/events/**`、`/api/emergency/sos`、`/api/iot/report` 外，均需请求头
  `Authorization: Bearer <token>`。
- 两套登录态：家属 token 存在 `ylysh_token`，老人 token 存在 `ylysh_elder_token`；
  老人端接口 `/api/voice/**`、`/api/elder/**`、`/api/avatar/**`、`/api/record/pending`
  使用老人 token。
- 时间格式：`yyyy-MM-dd HH:mm:ss`。

## 登录与账号

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/auth/login` | 家属登录，返回 token + 绑定老人 |
| POST | `/api/auth/register` | 家属注册 |
| GET | `/api/auth/me` | 当前登录家属信息 |
| POST | `/api/auth/elder/login` | 老人端登录，返回老人 token |

## 老人绑定

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/family/elders` | 当前家属绑定的老人列表 |
| GET | `/api/family/elders/all` | 全部老人（用于绑定选择） |
| POST | `/api/family/elders/bind` | 绑定老人 |
| DELETE | `/api/family/elders/bind/{elderId}` | 解绑老人 |
| GET | `/api/elder/family` | 老人端查看守护家属（老人 token） |

## 用药计划

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/medication-plan/list` | 计划列表，可按 `elderId` 过滤 |
| GET | `/api/medication-plan/conflict-check` | 用药时间冲突检测 |

## 用药记录

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/record/pending` | 老人最近一条待确认提醒（老人 token） |
| POST | `/api/voice/confirm` | 老人录音确认，`multipart/form-data`：`voiceRecordId`、`audio`、可选 `photo` |
| POST | `/api/voice/confirm-text` | 浏览器语音指令确认，JSON：`{ "voiceRecordId": 1, "text": "我吃药了" }` |
| GET | `/api/record/alerts` | 家属端预警列表 |
| GET | `/api/record/list` | 服务端分页：`page`、`size`、`status`、`keyword`、`elderId`，返回 `{ records, total, stats }` |
| GET | `/api/record/{id}/photo` | 服药照片（需家属 token） |

记录状态：`0` 待确认、`1` 转写中、`2` 审核中、`3` 已确认、`4` 失败、
`5` 需关注、`6` 疑似漏服、`7` 严重漏服。

## 统计看板

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/statistics/dashboard` | 今日用药、7 日趋势、异常分布 |
| GET | `/api/statistics/bigboard` | 驾驶舱 KPI、趋势、分布、排行、实时呼救 |

统计范围严格限定为当前家属绑定的老人；今日「应服药」只统计提醒时间已到的启用计划。

## 紧急呼救

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/emergency/sos` | 触发呼救，JSON：`{ "elderId": 1, "elderlyName": "王秀兰" }` |
| GET | `/api/emergency/list` | 事件列表（按绑定老人过滤），可选 `status` |
| POST | `/api/emergency/{id}/ack` | 我已知晓，记录已读人与时间 |
| POST | `/api/emergency/{id}/handle` | 标记已处理，JSON：`{ "remark": "已电话联系" }` |

事件字段包含：`elderId`、`elderlyName`、`phone`、`ackBy`、`ackTime`、`escalateTime`、
`handleBy`、`handleRemark`、`handleTime`、`notifyLevel`。
未处理事件超过 3 分钟会由定时任务自动升级为 `notifyLevel = 2`。

## 实时事件流（SSE）

```
GET /api/events/subscribe?token=<家属 token>
```

- 事件名：`connected`（连接成功）、`sos`（呼救创建/升级）、`record`（用药确认/预警）。
- 前端断线后按指数退避重连（2s → 30s），并保留 60 秒兜底轮询。
- 因 EventSource 无法自定义请求头，token 通过 query 传递，接口内部手动校验。

## 华为云能力中心

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/cloud/status` | 凭据配置状态（AK 脱敏）、四项能力的最近自检结果 |
| POST | `/api/cloud/probe` | 真实调用 SIS TTS/ASR、OCR、Moderation，返回耗时与结果 |

自检说明：TTS 合成一段提醒文本 → 同一段音频送 ASR 做端到端验证；OCR 使用本地生成的药盒示意图；
内容审核发送一条无害短文本。任一能力失败只返回失败原因，业务侧自动降级，不影响老人使用。
AK/SK 通过环境变量 `HUAWEI_AK` / `HUAWEI_SK` / `HUAWEI_PROJECT_ID` 注入，本地演示值仅放在 `application-dev.yml`。

## AI 用药风险预测

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/risk/prediction` | 返回当前家属绑定老人的风险明细 `elders` 与风险最高的 `overall` |
| POST | `/api/risk/elder/{elderId}/work-order` | 高风险一键转社区工单，自动派单并计算 SLA |

风险明细包含：`score`（0-100）、`level`、`factors`（可解释因素）、`baseline`（个体基线）、
`forecast`（未来 24 小时漏服概率与重点时段）、`trend`（近 14 天趋势）。

## IoT 设备接入

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/iot/devices` | 当前家属绑定老人的设备列表 |
| GET | `/api/iot/events` | 设备事件流水，可按 `deviceSn` 过滤 |
| POST | `/api/iot/devices/{deviceSn}/secret` | 家属鉴权后下发设备 HMAC 密钥 |
| POST | `/api/iot/report` | 设备统一上报入口（免登录，靠签名识别设备） |

上报头：`X-IoT-Timestamp`（秒级时间戳）、`X-IoT-Nonce`（唯一随机数）、`X-IoT-Signature`（HMAC-SHA256 十六进制）。
签名串：`deviceSn\ntimestamp\nnonce\neventType\nvalueInt\nvalueText`。
时间窗 ±300 秒；nonce 落唯一键去重，重复上报返回 `duplicate = true`。
本地联调可用 `IOT_SIGNATURE_REQUIRED=false` 临时关闭签名。

## 安全审计

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/audit/list` | 最近审计记录，支持 `action` 关键字与 `limit`（最大 200） |

已落库动作：`record.photo.view`、`record.photo.denied`、`iot.device.secret`、
`risk.work_order.create`、`voice.confirm.denied`。

## 数字人 / 演示工具

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/avatar/broadcast` | 数字人播报，`type = remind / comfort` |
| POST | `/api/demo/sos` | 模拟一次呼救 |
| POST | `/api/demo/reset` | 重置今日演示数据 |
| POST | `/api/demo/reset-all` | 重建两位老人近 14 天演示数据与历史呼救 |

## 本地运行

```bash
# 后端（默认 dev profile，连接 localhost:3306/ylysh_db）
mvn spring-boot:run

# 前端
cd ylysh-web && npm install && npm run dev
```

数据库初始化参照 `sql/schema.sql`；已有库按顺序执行 `sql/upgrade_emergency_event.sql`、
`sql/upgrade_community_iot.sql`、`sql/upgrade_security.sql`。
