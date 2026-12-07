# H. 数字孪生审计（Phase 0 只读）

> 审计对象：灵犀守护（银铃药守）V2.0
> 方法：只读检索 + 逐文件核对；未修改任何业务代码（仅覆盖本文件）
> 口径：**数字孪生 ≠ 3D Avatar**。数字孪生必须基于真实采集数据，具备六类状态映射、数据来源、更新时间、可信度、过期状态的可追踪能力。
> 基线说明：任务书写 HEAD `04e8c3e`，实际仓库 HEAD 为 `2271970511bb64958cf1f22dc4153007c33d6ceb`（`04e8c3e` 之后有 4 个 Phase 1 提交：P1-1 主体抽象层、P1-2 GuardianSpace 适配主体层、P1-3 模式服务端化准备、P1-4 路由 meta 主体化）。本报告以**实际 HEAD**为准，并说明 P1-2 未引入孪生映射。

---

## 0. 结论摘要表

| 编号 | 结论 | 状态口径 | 证据位置 | 优先级 |
|---|---|---|---|---|
| H-C1 | 系统**没有数字孪生模型**：无主体/设备/环境/风险事件统一状态层，无孪生同步服务，无统一状态聚合接口 | **尚未实现** | `HomeOverviewService.java:61-126`；`GuardianSpace.vue:403-416`；全仓 `src/main` 无 `twin/孪生` 类 | P0 |
| H-C2 | 前端把 3D Avatar 当作「数字孪生三层视图」展示，Avatar 状态由语音交互驱动，与采集数据无关 | **仅有前端展示** | `GuardianSpace.vue:15,112-118,354,403-416`；`Avatar3D.vue:9` | P1 |
| H-C3 | 「环境与设备」层硬编码「未接入设备 · 不推断未采集数据」，不映射任何真实设备/环境数据 | **仅有前端展示** | `GuardianSpace.vue:408-411` | P0 |
| H-C4 | 模拟/演示数据与真实数据**同表同接口、无来源标记**，会触发真实告警、工单、推送并污染指标 | **仅模拟数据（与真实混同）** | `DeviceSimulator.vue:45-50,147-296`；`IotController.java:38-39,130-147`；`IotEvent.java:21-48` | P0 |
| H-C5 | 环境状态（温湿度/燃气/烟雾等）采集类型缺失，IoT 仅支持药盒/心率/体温/跌倒/SOS/定位/离线 | **尚未实现** | `IotIngestService.java:43-44`；`GuardianSpace.vue:409-410` | P1 |
| H-C6 | 数据可信度仅在管理端治理诊断中暴露（`trustOf`），不落库、不参与业务状态与前端展示 | **部分实现** | `IotEventDeduper.java:111-132`；`AdminNotifyController.java:143` | P1 |
| H-C7 | 数据过期仅局部实现：定位 15 分钟在线判定、社区端设备 24 小时 stale；无统一新鲜度分级 | **部分实现** | `LocationService.java:64,775-778`；`CommunityController.java:1008-1019` | P2 |
| H-C8 | IoT 事件只有入库时间 `createTime`，无设备采集时间与来源字段，无法做端到端新鲜度追踪 | **部分实现** | `IotEvent.java:47-48`；`IotDevice.java:23-46` | P1 |
| H-C9 | 事件驱动与风险联动是真实闭环（规则引擎→紧急事件→社区工单→推送），但输入来源未区分模拟器 | **已实现（但来源混杂）** | `IotIngestService.java:112-258`；`IotEventDeduper.java:53-89` | P1（叠加 H-C4） |

**一句话结论**：当前系统的「数字孪生」实质是**3D 形象 + 用药计划进度 + 硬编码文案**，不是数字孪生；真实采集数据（设备、位置、生命体征、风险事件）虽有存储与联动，但**未形成统一状态映射，且模拟数据与真实数据边界不清**，存在演示数据冒充真实数据的高风险。

---

## 1. 现状：Avatar/3D 与数据映射

### 1.1 3D Avatar 是纯渲染层，被包装成「数字孪生」

- `ylysh-web/src/components/Avatar3D.vue:9` 自述：
  > `这个文件只负责「渲染 + 动画」；造型全在 three/agentAvatar3d.js 里`
  即 Avatar3D 不消费任何后端采集数据。
- `ylysh-web/src/views/GuardianSpace.vue:15` `import Avatar3D from '../components/Avatar3D.vue'`，`:354` 渲染 `<Avatar3D>`。
- `GuardianSpace.vue:112-118` 形象状态由语音交互推导，与孪生无关：
  ```js
  // 形象状态：说话 > 聆听 > 思考中 > 待机
  const effectiveAvatarState = computed(() => {
    if (speaking.value) return 'speaking'
    if (listening.value) return 'listening'
    if (confirmBusy.value) return 'thinking'
    return 'idle'
  })
  ```
- `GuardianSpace.vue:403-416` 将该形象与两张卡片一起命名为「数字孪生三层视图」：
  ```html
  <section class="g-twin" aria-label="数字孪生三层视图">
    <article class="g-twin-card"><h2>个体状态</h2>
      <p>今日 {{ todaySummary.total }} 次 · 已确认 {{ todaySummary.taken }} 次 · 剩余 {{ todaySummary.remaining }} 次</p>
    </article>
    <article class="g-twin-card"><h2>环境与设备</h2>
      <p>未接入设备 · 不推断未采集数据</p>
    </article>
    <article class="g-twin-card"><h2>照护关系</h2>
      <p>{{ online ? `${mode.careChannelLabel}已连接` : `${mode.careChannelLabel}离线 · 紧急情况请拨打 120` }}</p>
    </article>
  </section>
  ```
- 「个体状态」数据来源是 `getTodayPlans()`（`:183-194`），即**用药计划进度**（`/api/elder/today-plans`），不是生命体征、行为、环境等孪生状态。
- 「照护关系」的 `online` 在 `:83` 直接 `const online = ref(true)`，是**本地常量**，无 SSE/连接状态来源。
- P1-2 提交（`2271970`）仅把 `GuardianSpace.vue` 接入 `useCareSubject()`（`:32-34`），未新增任何 iot/location/risk 数据接口（该文件无 `api/iot`、`api/location`、`api/risk` 引用）。

**现状**：Avatar/3D 是 UI 形象；「数字孪生三层视图」中仅「个体状态」有真实数据（用药计划），另两层为硬编码文案。
**问题**：把 3D Avatar 等同于数字孪生，会向用户/评审传递「已实现孪生」的错误信号；且该命名进入需求与验收语境。
**建议**：Phase 1 将命名改为「守护概览」，并显式标注每张卡片的**数据来源 / 更新时间 / 新鲜度**；真正的孪生状态层列入 Phase 3。
**优先级**：P1（H-C2/H-C3 合并为展示层纠偏，其中「环境与设备」无映射为 P0）。

### 1.2 无统一孪生模型与聚合接口

- `src/main` 全仓检索 `twin|孪生` 仅命中前端构建产物与文档，无 Java 类、无表、无状态字段。
- 最接近「聚合」的是 `HomeOverviewService.overview()`（`home/HomeOverviewService.java:61-126`），聚合的是**用药依从 + 风险分 + 知识掌握度 + 模块提示**，返回 `brief/elderCount/assessed/moduleHints`，**不含设备状态、环境状态、位置、生命体征**，且字段面向「每日小结文案」，非孪生状态模型。
- `GuardianSpace.vue` 依赖接口仅：`/api/record/pending`、`/api/elder/today-plans`、`/api/elderNurse/*`、`/api/emergency/sos`（`:22-25`）。数据来源常量 `dataSource = ref('用药提醒 · 今日计划')`（`:86`）。

**现状**：尚未实现。
**问题**：六类状态散落各表各接口，无统一主体状态视图，无法回答「这个老人现在整体状态如何、数据可不可信、是不是过期」。
**建议**：Phase 1 先做**只读聚合接口**（`/api/twin/overview?subjectId=`）或前端组合既有接口并标注元数据；Phase 3 再建统一状态层。
**优先级**：P0。

---

## 2. 六类状态与来源追踪

> 状态口径：已实现 / 部分实现 / 仅有前端展示 / 仅模拟数据 / 尚未实现 / 无法确认。

### 2.1 用户基本状态 —— 部分实现（数据存在，孪生视图未映射）

- 数据：`entity/Elder.java`（姓名/年龄/家庭住址/家坐标）、`entity/ElderClinical.java`、`HealthController` 健康档案。
- 视图：`GuardianSpace.vue:405-407` 的「个体状态」仅展示用药计划次数，未展示老人基本状态/健康档案。
- 来源：`MedicationEvent.java:85` `sourceType`（服药事件来源）、`ElderLocationPoint.java:39` `source`（gps/wifi/lbs/manual）。
- **现状**：部分实现。
- **问题**：基本状态与用药、健康档案未进入同一状态视图；来源字段仅局部存在。
- **建议**：聚合接口纳入 subject 基本状态 + 最近一次生命体征，并回传 `source`。
- **优先级**：P1。

### 2.2 设备状态 —— 部分实现（缺新鲜度与模拟器标记）

- `entity/IotDevice.java:23-46`：`deviceSn / elderId / deviceType / status / battery / lastSeen`，**无 simulator/demo 标记、无 source、无采集时间**。
- `IotController.java:80-86` 设备列表返回 `status/battery/lastSeen`，**无 stale/新鲜度判定**。
- 对比：`CommunityController.java:1008-1019` 有 24 小时 stale 判定（`device.getLastSeen().isBefore(now.minusHours(24))`），但仅社区端局部。
- **现状**：部分实现。
- **问题**：设备状态无统一新鲜度口径；无法区分「设备离线」与「演示设备」。
- **建议**：设备列表统一返回 `stale`（阈值按设备类型区分）与 `source`。
- **优先级**：P1。

### 2.3 环境状态 —— 尚未实现

- `IotIngestService.java:43-44` 支持的事件类型仅有：
  ```java
  private static final Set<String> SUPPORTED_TYPES = Set.of(
          "box_open", "heart_rate", "temp", "fall", "sos", "location", "offline");
  ```
  `temp` 在 `:171-175` 明确为**体温**（`value/10.0` ℃），不是环境温度。无湿度/CO2/燃气/烟雾/门窗等环境类型。
- 前端无环境状态页面（检索 `环境|humidity|co2|smoke|燃气|烟雾|温湿度` 仅命中 3D 渲染「环境光」注释）。
- `GuardianSpace.vue:409-410` 硬编码「未接入设备 · 不推断未采集数据」。
- **现状**：尚未实现（采集层缺失，前端占位）。
- **问题**：孪生所需环境维度完全空白；占位文案虽诚实，但命名仍称「数字孪生」。
- **建议**：Phase 1 保留占位并标注「未接入」；Phase 3 定义环境采集物模型。
- **优先级**：P1。

### 2.4 照护任务状态 —— 部分实现（无孪生映射）

- `entity/AgentCareTask.java:45-66`：`status / source / dueAt / completedAt / lastRemindAt / createdAt / updatedAt`。
- `DoseTask` 有状态与应服/确认口径（`HomeOverviewService.java:159-162` 经 `DoseTaskService.snapshotOf`）。
- 视图：`GuardianSpace` 只展示今日计划进度，不展示任务状态机（待提醒/已提醒/已完成/逾期）。
- **现状**：部分实现。
- **问题**：任务状态字段齐备但未被孪生视图消费；`source` 仅部分任务有。
- **建议**：聚合接口返回最近任务状态与来源。
- **优先级**：P2。

### 2.5 风险事件状态 —— 部分实现（有状态机，无孪生视图）

- `entity/EmergencyEvent.java:31-65`：`status / notifyLevel / ackTime / ackBy / handleBy / handleRemark / escalateTime / handleTime / createTime / clientEventId`。
- `EmergencyController.java:155-170` 支持按 `status` 过滤呼救事件列表。
- 风险识别：`AlertRuleService` + `IotIngestService.triggerEmergency`（`:169-192`），`RiskScoringService` 风险分（`HomeOverviewService.java:76-104`）。
- 视图：`GuardianSpace` 无风险事件卡片，仅 `:82-86` 数据来源与 `:83` 本地 `online`。
- **现状**：部分实现。
- **问题**：风险事件状态未映射到孪生视图；家属端看到的风险分口径（近 14 天）与事件状态口径不统一。
- **建议**：聚合接口返回最近风险事件 + 状态 + 处理时效，并标注数据窗口。
- **优先级**：P1。

### 2.6 数据来源 —— 部分实现（边界不清，见 §5）

- 有来源字段：`MedicationEvent.sourceType`（`:85`）、`ElderLocationPoint.source`（`:39`）、`AgentCareTask.source`（`:50`）。
- **无来源字段**：`IotEvent`（`:21-48`）与 `IotDevice`（`:23-46`）——真实设备与网页模拟器共用同一上报协议（`IotController.java:38-39,130-147`），落库后无法区分。
- **现状**：部分实现。
- **问题**：来源追踪不完整，IoT 链路（占守护核心）缺失来源与模拟器标记。
- **建议**：`iot_event` 增加 `source_type ∈ {device, simulator, demo, manual}`；`iot_device` 增加 `simulator` 标记。
- **优先级**：P0。

---

## 3. 数据新鲜度 / 可信度 / 过期

### 3.1 数据更新时间 —— 部分实现

- 有采集时间：`ElderLocationPoint.recordTime`（`:46-47`）、`ElderVital.measuredAt`（`:48`）、`EmergencyEvent.createTime`（`:58`）。
- **IoT 事件缺采集时间**：`IotEvent` 只有 `createTime`（`:47-48`），无 `collected_at`/`report_time`。设备上报时间被服务端入库时间替代，无法判断设备时钟偏移或补报。
- 位置接口返回 `lastReportTime`（`LocationService.java:261`）与 `online`（`:262`）。
- 前端 `GuardianSpace.vue:89-95` 的 `updatedAt` 取**浏览器本地时间**（`new Date().toLocaleTimeString`），不是服务端数据时间，会随客户端时钟漂移。
- **现状**：部分实现。
- **问题**：IoT 无采集时间；前端更新时间非数据时间，可信度存疑。
- **建议**：`iot_event` 增 `collected_at`；前端展示服务端 `updatedAt`。
- **优先级**：P1。

### 3.2 数据可信度 —— 部分实现（仅管理端诊断）

- `IotEventDeduper.trustOf`（`:111-132`）按设备类型基础分（box 0.92 / band 0.82 / 其他 0.7）扣减近 7 天离线次数、低电量、超 24 小时未上报，落在 `0.10~0.99`。
- 可信度**仅在** `AdminNotifyController.java:143` 治理诊断中暴露：
  ```java
  view.put("trust", Math.round(eventDeduper.trustOf(device) * 100) / 100.0);
  ```
- `IotIngestService.java:112,129,258` 仅把 `dedupe.trust()` 放进**响应体**，`IotEvent` **无 trust 字段**（`:21-48`），即不可信度落库、不参与告警分级、前端状态不可见。
- **现状**：部分实现（管理端诊断可见，业务链路不可见）。
- **问题**：可信度不随事件持久化，无法在事件列表/孪生视图解释「为什么这条数据可信/不可信」。
- **建议**：`iot_event` 增 `trust` 字段；状态卡展示可信度与扣减原因（复用 deduper 已有口径）。
- **优先级**：P1。

### 3.3 数据过期状态 —— 部分实现

- 定位在线判定：`LocationService.java:64` `ONLINE_MINUTES = 15`，`:775-778` `isOnline` 按 `recordTime` 计算。
- 社区端设备 stale：`CommunityController.java:1008-1019`（24 小时）。
- 无统一「新鲜度分级/过期」字段，家属端与孪生视图不可见。
- **现状**：部分实现（口径分裂：定位 15 分钟、设备 24 小时）。
- **问题**：阈值按端各自实现，同一设备在不同页面「在线/离线」可能不一致。
- **建议**：统一 `freshness` 枚举（fresh/stale/offline/unknown）与阈值配置。
- **优先级**：P2。

---

## 4. 事件驱动与风险识别

- 上报入口：`IotController.report`（`:133-147`）→ `IotIngestService.report`。
- 规则引擎：`IotIngestService.java:171-192` 对 `temp` 等调用 `AlertRuleService.evaluate`，命中后 `applyDecision` / `triggerEmergency`，写 `EmergencyEvent` 并生成社区工单（`:169` `setHandled`）。
- 跨源去重：`IotEventDeduper.inspect`（`:53-89`）按「老人+类型+数值分桶+时间窗」生成指纹，合并重复上报并写 `canonicalId`（`IotEvent.java:41-42`）与 `dedupeNote`（`:44-45`）。
- 屏蔽规则：`IotEventDeduper.java:60-68` 明确「已被屏蔽规则拦下的事件不作为去重主事件」，说明存在告警屏蔽治理。
- 该闭环是**真实联动**（会触发家属推送、社区工单、SSE），但输入端未区分模拟器（见 §5）。

**现状**：已实现。
**问题**：真实联动被模拟数据复用，演示一次「模拟心率异常」即产生真实紧急事件与工单，污染呼救响应时长、告警量等指标。
**建议**：事件落库时携带 `source_type`；指标统计与看板默认排除 `simulator/demo`；模拟器触发的事件打「演示」标签并走独立通道。
**优先级**：P0（叠加 H-C4）。

---

## 5. 模拟数据与真实数据边界（重点）

### 5.1 网页模拟器复用真实设备与真实接口

- `DeviceSimulator.vue:45-50` 直接调用 `reportIotEvent`（`POST /api/iot/report`），`deviceSn` 使用**真实绑定设备**（如 `BAND-WXL-001`，见 `:300-302` 的报文示例）。
- `DeviceSimulator.vue:147-296` 提供「模拟开盒取药 / 模拟离线 / 模拟正常心率 / 模拟心率偏高 / 模拟心率异常 / 模拟检测到跌倒 / 模拟一键呼救 / 模拟走出围栏」按钮；`:149` 明示这些操作会「实时推送家属并自动生成社区工单」。
- `IotController.java:38-39,130-147` 注释确认：上报接口**同时服务真实设备与网页模拟器**，网页模拟器复用同一协议。
- 落库后**无来源标记**：`IotEvent.java:21-48` 无 `source_type`；`IotDevice.java:23-46` 无 `simulator` 标记。唯一可区分线索是 `valueText` 含「模拟…」字样（如 `DeviceSimulator.vue:195` `模拟开盒：老人取药`）与设备 SN，但无结构化字段、无查询过滤、无统计排除。

**现状**：仅模拟数据（与真实混同）。
**问题**：演示数据可触发真实告警/工单/推送，污染真实指标（依从率、呼救响应时长、围栏告警），且家属端无法分辨。
**建议**：上报协议增加 `source_type`，模拟器密钥/设备 SN 前缀隔离，统计口径排除演示数据。
**优先级**：P0。

### 5.2 后端演示接口写真实表

- `DemoController.java:43` `DEMO_TAG = "DEMO-SEED"`；`:58` `simulateLocationTrail`、`:83` `simulateLocationAway`、`:99` `simulateSos`、`:126` `reset`、`:225` `resetAll`。
- `:190` 注释自述：「演示接口会写入轨迹、呼救与用药记录，`/reset-all` 还会物理删除近 60 天数据」。
- 演示数据仅靠 `deviceSn=DEMO-SEED` / `DEMO-TRACE` 弱标记，业务表无 `demo` 字段。

### 5.3 演示定位轨迹写入真实定位表

- `LocationService.java:677-696` `insertDemoPoint` 直接 `pointMapper.insert(point)`，写入 `elder_location_point`，且 `setSource("gps")`（`:689`），`deviceSn="DEMO-TRACE"`（`:684`）。
- `LocationService.java:637-658` `seedDemoAway` 用 `source="gps"`（`:650`）上报越界点，触发真实围栏告警。
- 这些点与真实轨迹同表同结构，`LocationService.latest`（`:238-265`）会将其当作真实位置返回（仅 `deviceSn` 可辨）。

**现状**：仅模拟数据（与真实混同）。
**问题**：定位/围栏/轨迹演示数据进入真实位置链路与告警链路。
**建议**：演示点写入独立表或加 `demo=1`；`latest`/轨迹/围栏计算默认过滤演示数据。
**优先级**：P0（与 5.1 合并）。

---

## 6. 风险清单（按优先级）

| 编号 | 风险 | 证据（文件:行 / 组件.方法） | 现状 | 建议 | 优先级 |
|---|---|---|---|---|---|
| H-R1 | 模拟/演示数据与真实数据同表同接口且无来源标记，可触发真实告警/工单/推送并污染指标 | `DeviceSimulator.vue:45-50,147-296`；`IotController.java:38-39,130-147`；`IotEvent.java:21-48`；`DemoController.java:43,190,225`；`LocationService.java:677-696` | 仅模拟数据（与真实混同） | 上报协议加 `source_type`；演示数据隔离/打标；统计排除 demo | **P0** |
| H-R2 | 无统一数字孪生状态层与聚合接口；前端「数字孪生三层视图」为硬编码文案，环境与设备层零映射 | `HomeOverviewService.java:61-126`；`GuardianSpace.vue:403-416` | 尚未实现 / 仅有前端展示 | Phase 1 建只读聚合接口或组合既有接口并标注元数据；Phase 3 建状态层 | **P0** |
| H-R3 | 3D Avatar 被等同数字孪生，命名误导 | `GuardianSpace.vue:15,354,403`；`Avatar3D.vue:9`；`GuardianSpace.vue:112-118` | 仅有前端展示 | 更名「守护概览」，明确 Avatar ≠ 孪生 | P1 |
| H-R4 | IoT 事件缺采集时间与来源字段，无法端到端追踪新鲜度/来源 | `IotEvent.java:47-48`；`IotDevice.java:23-46` | 部分实现 | 增 `collected_at`、`source_type`、`trust` | P1 |
| H-R5 | 数据可信度不落库、不参与业务判定，仅管理端诊断可见 | `IotEventDeduper.java:111-132`；`AdminNotifyController.java:143`；`IotIngestService.java:112,129,258` | 部分实现 | `iot_event` 增 `trust` 并对外暴露扣减原因 | P1 |
| H-R6 | 环境状态采集缺失（无温湿度/燃气/烟雾等） | `IotIngestService.java:43-44`；`GuardianSpace.vue:409-410` | 尚未实现 | Phase 1 保留占位；Phase 3 定义环境物模型 | P1 |
| H-R7 | 设备/数据过期口径分裂（定位 15 分钟 vs 社区 24 小时），无统一新鲜度 | `LocationService.java:64,775-778`；`CommunityController.java:1008-1019` | 部分实现 | 统一 `freshness` 枚举与阈值配置 | P2 |
| H-R8 | 前端更新时间取客户端本地时间，非服务端数据时间 | `GuardianSpace.vue:89-95` | 部分实现 | 展示服务端 `updatedAt` | P2 |

---

## 7. 对 Phase 1 的输入

> 原则：Phase 1（双空间前端体验）只做**展示层真实化与边界纠偏**，不新建孪生状态层，不新增模拟数据。`PHASE_1_IMPLEMENTATION_PLAN.md:162` 已将「数字孪生统一状态层（H-R1~R3）」列为 **Phase 3 延后项**，与本节一致。

1. **（P0）展示层数据来源与新鲜度标注**：为每张状态卡标注数据来源、服务端更新时间、新鲜度（fresh/stale/offline/unknown）；未接入时显式降级文案（延续 `GuardianSpace.vue:409-410` 的诚实占位，但不要称「孪生」）。
2. **（P0）不新增模拟数据冒充真实数据**：Phase 1 不得把演示/模拟数据接入真实状态卡；现有 `DeviceSimulator` / `DemoController` 的演示数据链路应加来源标记或隔离（H-R1）。
3. **（P1）命名纠偏**：将「数字孪生三层视图」改为「守护概览」，文档与前端统一口径，明确 Avatar 是虚拟形象而非孪生（H-R3）。
4. **（P1）只读聚合接口（可选）**：若 Phase 1 需要一屏概览，新增只读 `/api/twin/overview`（或前端组合 `/api/iot/devices`、`/api/location/latest`、`/api/health/latest`、`/api/risk/history`），返回六类状态 + `source` + `updatedAt` + `freshness` + `trust`；**不写库、不改权限语义**。
5. **（P1）来源字段补齐**：`iot_event` 增 `source_type`（device/simulator/demo/manual）与 `collected_at`；`iot_device` 增 `simulator` 标记（H-R4）。这是 Phase 1 与 Phase 3 的共同前置，建议 Phase 1 顺带落地（低风险迁移）。
6. **（P2）统一新鲜度口径**：定位 15 分钟与社区 24 小时阈值收敛为可配置枚举，避免同设备跨页状态不一致（H-R7）。
7. **明确不做**：不在 Phase 1 建主体—设备—环境—风险的统一孪生模型；不把 Avatar 动画包装成孪生；不让前端主题/模式决定数据可见性（对齐 `multi-population-domain.md:320`）。

---

## 附：本审计检索范围

- 后端控制器：`IotController`、`AvatarController`、`ElderLocationController`、`LocationController`、`HealthController`、`FamilyVitalController`、`CommunityController`、`DemoController`、`EmergencyController`、`HomeController`、`FamilyCareController`、`AdminNotifyController`
- 后端服务/去重：`IotIngestService`、`IotEventDeduper`、`LocationService`、`HomeOverviewService`、`AlertRuleService`（经引用核对）
- 实体：`IotDevice`、`IotEvent`、`ElderLocationPoint`、`ElderVital`、`MedicationEvent`、`EmergencyEvent`、`AgentCareTask`、`Elder`（字段级核对）
- 前端：`views/GuardianSpace.vue`、`views/DeviceSimulator.vue`、`components/Avatar3D.vue`、`three/agentAvatar3d.js`（仅确认渲染职责）、`composables/useCareContext.js`、`config/careModes.js`（经引用核对）
- 既有审计：`docs/v2/guardian-ui-inventory.md`、`docs/v2/elder-coupling-inventory.md`、`docs/v2/api-inventory.md`、`docs/v2/audit/frontend-architecture.md`、`docs/v2/audit/multi-population-domain.md`、`docs/v2/PHASE_1_IMPLEMENTATION_PLAN.md`
- 未修改任何业务代码；仅覆盖本文件。
