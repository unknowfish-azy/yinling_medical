# Phase 0 · 前后端接口清单

> 目标：建立「后端端—前端 API 模块」对照，供 V2.0 接口改造与回归范围界定。
> 完整逐端点机器清单建议由脚本生成（见 §4），本文件给分组与关键项。

## 1. 后端控制器前缀分组

共 63 个 `@RestController`（`src/main/java/com/example/ylysh/controller/`）。前缀总表见 `authorization-matrix.md` §3。按域归纳：

| 域 | 前缀 | 代表 Controller |
| --- | --- | --- |
| 认证 | `/api/auth`、`/api/admin/auth`、`/api/community/auth` | AuthController、AdminAuthController、CommunityAuthController |
| 老人端 | `/api/elder/**`、`/api/record/pending`、`/api/voice`、`/api/avatar`、`/api/evidence` | ElderCheckin/Family/Location/Nurse/Reminder、Record、VoiceCommand、Avatar、Evidence |
| 家属端 | `/api/family/**` | FamilyShare/Depth/Knowledge/Gaps/Feedback/CarePlan/Medication/Elders/Extend |
| 社区端 | `/api/community/**` | CommunityRisk/Safety/Visit/Message/Drugs/Health/Perf、Event/Trajectory |
| 平台 | `/api/admin/**`、`/api/eda/**`、`/api/model`、`/api/cloud` | Admin*、EdaAdmin*、Model、CloudCapability |
| 急救 | `/api/emergency` | EmergencyController |
| 设备 | `/api/iot` | IotController |
| 临床 | `/api/clinical`、`/api/case-doc`、`/api/ocr`、`/api/medical-case` | Clinical、CaseDoc、Ocr、MedicalCase |
| 用药 | `/api/medications`、`/api/medication-plan`、`/api/medication-events`、`/api/dose-task` | MedicationDict、MedicationPlan、MedicationEvent、DoseTask |
| 风险/健康 | `/api/risk`、`/api/vitals`、`/api/statistics`、`/api/report`、`/api/home`、`/api/location` | 对应 Controller |
| 智能体 | `/api/agent`、`/api/agent/voice` | AgentController、VoiceCommandController |
| 治理 | `/api/audit`、`/api/notify`、`/api/kg`、`/api/rehearsal`、`/api/events` | 对应 Controller |
| 演示 | `/api/demo` | DemoController |

## 2. 前端 API 模块（`ylysh-web/src/api/`，36 个）

| 模块 | 对应后端域 | 备注 |
| --- | --- | --- |
| `request.js` | - | axios 实例 + token 路由（`:7-29,78-86`） |
| `auth.js` | `/api/auth` | 家庭/老人登录 |
| `elder.js` | `/api/elder`、`/api/record/pending` | 4 导出 |
| `elderNurse.js` | `/api/elder/nurse` | 10 导出 |
| `record.js` | `/api/record`、`/api/voice` | 待确认/pending 确认 |
| `emergency.js` | `/api/emergency` | `triggerSos` 等 |
| `agent.js` | `/api/agent` | 智能体 |
| `family.js` / `familyExt.js` | `/api/family/**` | 家属端 |
| `community.js` / `communityExt.js` | `/api/community/**` | 社区端 |
| `admin.js` / `adminExt.js` | `/api/admin/**` | 管理端 |
| `medication` 相关 `plan.js`、`care.js`、`caseDoc.js` | `/api/medication-*`、`/api/case-doc` | 用药与病例 |
| `risk.js`、`report.js`、`statistics.js`、`home.js` | 风险/报表/首页 | - |
| `location.js`、`evidence.js`、`avatar.js`、`ocr.js`、`iot.js`、`kg.js`、`depth.js`、`audit.js`、`notify.js`、`model.js`、`cloud.js`、`eda.js`、`demo.js` | 对应域 | - |

## 3. 关键接口（已确认）

| 端 | 方法 | 路径 | 授权 | 证据 |
| --- | --- | --- | --- | --- |
| 公开 | POST | `/api/emergency/sos` | 无（放行） | `AuthInterceptor.java:42-45`；`EmergencyController.java:57-58` |
| 公开 | POST | `/api/iot/report` | 设备业务校验 | `AuthInterceptor.java:46-49` |
| 公开 | POST | `/api/auth/elder/login` | 限流 | `AuthController.java:57,150-157` |
| 老人端 | POST | `/api/voice/command` | 端隔离 | `VoiceCommandController`（`/api/voice/command`） |
| 老人端 | GET/POST | `/api/record/pending` | 端隔离 | `RecordController`（`/api/record/pending`） |
| 老人端 | - | `/api/elder/nurse/**` | 端隔离 | `ElderNurseController` |
| 家属端 | - | `/api/family/**` | 对象级 | `FamilyCarePlanController` 等 |
| 社区端 | - | `/api/community/**` | 对象级 | `CommunityRiskController` 等 |
| 管理端 | - | `/api/admin/**` | 角色 admin | `AdminElderController` 等 |

- `待补证`：上表未列出的方法级路径与授权调用点，需逐控制器扫描。

## 4. 机器清单生成方式（建议）

```powershell
# 后端：类级前缀 + 方法级路径
Select-String -Path src/main/java/com/example/ylysh/controller/*.java `
  -Pattern '@(RequestMapping|GetMapping|PostMapping|PutMapping|Delete)\("([^"]+)"\)'
```

```powershell
# 前端：API 模块导出
Select-String -Path ylysh-web/src/api/*.js -Pattern '^export (async )?function (\w+)'
```

- 建议把扫描结果落成 `docs/v2/api-inventory.generated.md`，并纳入 CI 差异检查，防止新增端点绕过权限评审。
- 该脚本为**建议**，本轮未创建；如需可后续单独提 PR。
