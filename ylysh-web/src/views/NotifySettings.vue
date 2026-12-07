<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Bell, ChatDotRound, Delete, Edit, Iphone, Plus, Refresh } from '@element-plus/icons-vue'
import {
  ackAllNotify,
  ackNotify,
  deleteNotifyRoute,
  getNotifyDiagnose,
  getNotifyInbox,
  getNotifyLogs,
  getNotifyPreference,
  getNotifyRoutes,
  previewNotifyRouting,
  saveNotifyPreference,
  saveNotifyRoute,
  testNotify
} from '../api/notify'
import { getMyElders } from '../api/family'
import { getFamilyMessages, leaveFamilyMessage } from '../api/elderNurse'

const loading = ref(false)
const saving = ref(false)
const testing = ref(false)
const logsLoading = ref(false)
const logs = ref([])

// 亲情留言：家属写一句，老人端数字健康助手朗读
const elders = ref([])
const messageForm = reactive({ elderId: null, content: '' })
const messages = ref([])
const messageSending = ref(false)

async function loadElders() {
  try {
    const list = await getMyElders()
    elders.value = Array.isArray(list) ? list : []
    if (!messageForm.elderId && elders.value.length) {
      messageForm.elderId = elders.value[0].id
    }
    loadMessages()
  } catch {
    elders.value = []
  }
}

// 快速切换老人时丢弃过期响应，避免把上一位老人的留言显示在新老人下
let messagesSeq = 0

async function loadMessages() {
  const elderId = messageForm.elderId || undefined
  const seq = ++messagesSeq
  messages.value = []
  try {
    const list = await getFamilyMessages(elderId)
    if (seq !== messagesSeq) return
    messages.value = list
  } catch {
    if (seq !== messagesSeq) return
    messages.value = []
  }
}

async function sendMessage() {
  if (!messageForm.elderId) {
    ElMessage.warning('请先选择老人')
    return
  }
  const content = messageForm.content.trim()
  if (!content) {
    ElMessage.warning('请先写一句想说的话')
    return
  }
  messageSending.value = true
  try {
    await leaveFamilyMessage(messageForm.elderId, content)
    messageForm.content = ''
    ElMessage.success('留言已发送，老人打开数字健康助手就会听到')
    loadMessages()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '留言发送失败')
  } finally {
    messageSending.value = false
  }
}

const form = reactive({
  channels: [],
  feishuWebhook: '',
  phone: '',
  quietStart: '22:00',
  quietEnd: '07:00',
  minSeverity: 'warning',
  maxPerHour: 8
})

const severityOptions = [
  { value: 'info', label: '全部消息' },
  { value: 'warning', label: '警告及以上' },
  { value: 'critical', label: '仅紧急事件' }
]

const statusMeta = {
  1: { text: '成功', type: 'success' },
  0: { text: '失败待重试', type: 'danger' },
  2: { text: '模拟 / 跳过', type: 'info' },
  3: { text: '免打扰待发送', type: 'warning' }
}

// 通知收件箱：同一事件的飞书/短信合并展示，家属可逐条回执
const inbox = ref([])
const inboxLoading = ref(false)
const ackingId = ref(null)

async function loadInbox() {
  inboxLoading.value = true
  try {
    inbox.value = await getNotifyInbox({ limit: 20 })
  } catch {
    inbox.value = []
  } finally {
    inboxLoading.value = false
  }
}

async function ackOne(row) {
  ackingId.value = row.id
  try {
    await ackNotify(row.id)
    ElMessage.success('已标记为已知晓')
    await Promise.all([loadInbox(), loadLogs()])
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '确认失败')
  } finally {
    ackingId.value = null
  }
}

async function ackAll() {
  try {
    await ackAllNotify()
    ElMessage.success('已全部标记为已知晓')
    await Promise.all([loadInbox(), loadLogs()])
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '操作失败')
  }
}

const channelLabel = computed(() => ({
  feishu: '飞书群机器人',
  sms: '短信'
}))

function applyPreference(data) {
  if (!data) return
  form.channels = data.channels ? data.channels.split(',').filter(Boolean) : []
  form.feishuWebhook = data.feishuWebhook || ''
  form.phone = data.phone || ''
  form.quietStart = data.quietStart || '22:00'
  form.quietEnd = data.quietEnd || '07:00'
  form.minSeverity = data.minSeverity || 'warning'
  form.maxPerHour = data.maxPerHour ?? 8
}

async function loadPreference() {
  loading.value = true
  try {
    applyPreference(await getNotifyPreference())
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '通知偏好加载失败')
  } finally {
    loading.value = false
  }
}

async function loadLogs() {
  logsLoading.value = true
  try {
    logs.value = await getNotifyLogs(20)
  } catch {
    // 静默失败，避免打断设置流程
  } finally {
    logsLoading.value = false
  }
}

async function save() {
  if (form.channels.includes('feishu') && !form.feishuWebhook.trim()) {
    ElMessage.warning('已启用飞书通道，请填写群机器人 Webhook')
    return
  }
  if (form.channels.includes('feishu') && !form.feishuWebhook.startsWith('https://open.')) {
    ElMessage.warning('Webhook 需为飞书官方地址（https://open.feishu.cn/...）')
    return
  }
  if (form.channels.includes('sms') && !form.phone.trim()) {
    ElMessage.warning('已启用短信通道，请填写接收手机号')
    return
  }
  saving.value = true
  try {
    const data = await saveNotifyPreference({
      channels: form.channels.join(','),
      feishuWebhook: form.feishuWebhook.trim(),
      phone: form.phone.trim(),
      quietStart: form.quietStart,
      quietEnd: form.quietEnd,
      minSeverity: form.minSeverity,
      maxPerHour: form.maxPerHour
    })
    applyPreference(data)
    ElMessage.success('通知设置已保存')
    loadLogs()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '保存失败')
  } finally {
    saving.value = false
  }
}

async function sendTest() {
  if (!form.channels.length) {
    ElMessage.warning('请先勾选至少一个通知通道并保存')
    return
  }
  testing.value = true
  try {
    const results = await testNotify()
    const failed = results.filter((item) => !item.ok)
    if (failed.length) {
      ElMessage.warning(failed.map((item) => `${channelLabel.value[item.channel] || item.channel}：${item.reason}`).join('；'))
    } else {
      ElMessage.success('测试通知已发送，请查看飞书群或短信记录')
    }
    loadLogs()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '测试发送失败')
  } finally {
    testing.value = false
  }
}

// ---------------- 通知路由：按事件类型分流 ----------------
const routes = ref([])
const routesLoading = ref(false)
const routeDialogVisible = ref(false)
const routeSaving = ref(false)
const editingRouteId = ref(null)
const routeForm = reactive(emptyRoute())

const routeSeverityOptions = [
  { value: 'info', label: '全部事件' },
  { value: 'warning', label: '警告及以上' },
  { value: 'critical', label: '仅紧急事件' }
]

const quietPolicies = [
  { value: 'inherit', label: '沿用免打扰设置' },
  { value: 'bypass', label: '紧急穿透免打扰' },
  { value: 'batch', label: '免打扰时段转早间聚合' },
  { value: 'drop', label: '免打扰时段直接丢弃' }
]

function emptyRoute() {
  return {
    name: '',
    enabled: 1,
    priority: 100,
    eventTypes: '',
    minSeverity: 'info',
    keywords: '',
    channels: [],
    quietPolicy: 'inherit',
    templatePrefix: '',
    minIntervalMinutes: 0,
    description: ''
  }
}

function severityLabel(value) {
  return { info: '全部', warning: '警告+', critical: '仅紧急' }[value] || value || '—'
}

function quietPolicyLabel(value) {
  return { inherit: '沿用', bypass: '穿透', batch: '转聚合', drop: '丢弃' }[value] || value || '—'
}

async function loadRoutes() {
  routesLoading.value = true
  try {
    routes.value = await getNotifyRoutes()
  } catch {
    routes.value = []
  } finally {
    routesLoading.value = false
  }
}

function openRoute(row) {
  editingRouteId.value = row?.id || null
  Object.assign(routeForm, emptyRoute())
  if (row) {
    Object.assign(routeForm, {
      name: row.name || '',
      enabled: row.enabled ?? 1,
      priority: row.priority ?? 100,
      eventTypes: row.eventTypes || '',
      minSeverity: row.minSeverity || 'info',
      keywords: row.keywords || '',
      channels: row.channels ? row.channels.split(',').filter(Boolean) : [],
      quietPolicy: row.quietPolicy || 'inherit',
      templatePrefix: row.templatePrefix || '',
      minIntervalMinutes: row.minIntervalMinutes ?? 0,
      description: row.description || ''
    })
  }
  routeDialogVisible.value = true
}

async function submitRoute() {
  if (!routeForm.name.trim()) {
    ElMessage.warning('请填写路由名称')
    return
  }
  routeSaving.value = true
  try {
    await saveNotifyRoute({
      id: editingRouteId.value || undefined,
      name: routeForm.name.trim(),
      enabled: routeForm.enabled ? 1 : 0,
      priority: routeForm.priority,
      eventTypes: routeForm.eventTypes.trim(),
      minSeverity: routeForm.minSeverity,
      keywords: routeForm.keywords.trim(),
      channels: routeForm.channels.join(','),
      quietPolicy: routeForm.quietPolicy,
      templatePrefix: routeForm.templatePrefix.trim(),
      minIntervalMinutes: routeForm.minIntervalMinutes,
      description: routeForm.description.trim()
    })
    ElMessage.success('路由已保存')
    routeDialogVisible.value = false
    await Promise.all([loadRoutes(), loadDiagnose()])
  } catch (error) {
    ElMessage.error(error?.message || '保存路由失败')
  } finally {
    routeSaving.value = false
  }
}

async function removeRoute(row) {
  try {
    await ElMessageBox.confirm(`确定删除路由「${row.name}」？`, '删除路由', { type: 'warning' })
  } catch {
    return
  }
  try {
    await deleteNotifyRoute(row.id)
    ElMessage.success('路由已删除')
    await Promise.all([loadRoutes(), loadDiagnose()])
  } catch (error) {
    ElMessage.error(error?.message || '删除路由失败')
  }
}

// ---------------- 路由诊断与近 7 天链路诊断 ----------------
const diagnose = ref(null)
const diagnoseLoading = ref(false)
const routeRows = computed(() =>
  Object.entries(diagnose.value?.byRoute || {}).map(([name, total]) => ({ name, total }))
)

async function loadDiagnose() {
  diagnoseLoading.value = true
  try {
    diagnose.value = await getNotifyDiagnose()
  } catch {
    diagnose.value = null
  } finally {
    diagnoseLoading.value = false
  }
}

const previewForm = reactive({
  eventType: 'missed',
  severity: 'warning',
  title: '疑似漏服：降压药',
  content: '老人到点后 15 分钟未确认用药'
})
const previewResult = ref(null)
const previewLoading = ref(false)

async function runPreview() {
  previewLoading.value = true
  try {
    previewResult.value = await previewNotifyRouting({
      bizKey: `${previewForm.eventType}:preview`,
      eventType: previewForm.eventType,
      severity: previewForm.severity,
      title: previewForm.title,
      content: previewForm.content
    })
  } catch (error) {
    ElMessage.error(error?.message || '诊断预览失败')
    previewResult.value = null
  } finally {
    previewLoading.value = false
  }
}

onMounted(() => {
  loadPreference()
  loadLogs()
  loadInbox()
  loadElders()
  loadRoutes()
  loadDiagnose()
})
</script>

<template>
  <div class="page notify-page" v-loading="loading">
    <div class="page-header">
      <div>
        <h2>通知设置</h2>
        <p class="sub">紧急呼救、严重漏服与主动巡检预警会按这里的配置推送到家属，不再只停留在站内消息。</p>
      </div>
      <el-button :icon="Refresh" @click="loadPreference">重新加载</el-button>
    </div>

    <el-alert class="privacy-entry" type="info" :closable="false" show-icon>
      <template #title>
        隐私与协议
        <router-link to="/privacy" class="privacy-link">查看《灵犀守护隐私协议》→</router-link>
      </template>
      <span>健康与用药数据仅在家庭/社区授权范围内使用，可随时查看协议全文。</span>
    </el-alert>

    <div class="notify-layout">
      <el-card class="form-card" shadow="never">
        <template #header>
          <div class="card-head">
            <span>触达通道</span>
            <el-tag type="success" effect="plain" size="small">多通道</el-tag>
          </div>
        </template>

        <el-form label-position="top" class="notify-form">
          <el-form-item label="启用通道">
            <el-checkbox-group v-model="form.channels" class="channel-group">
              <el-checkbox-button value="feishu">
                <el-icon><ChatDotRound /></el-icon>
                飞书群机器人
              </el-checkbox-button>
              <el-checkbox-button value="sms">
                <el-icon><Iphone /></el-icon>
                短信
              </el-checkbox-button>
            </el-checkbox-group>
          </el-form-item>

          <el-form-item label="飞书群机器人 Webhook">
            <el-input
              v-model="form.feishuWebhook"
              placeholder="https://open.feishu.cn/open-apis/bot/v2/hook/..."
              clearable
            />
            <div class="field-tip">在飞书群设置中添加「自定义机器人」后复制 Webhook 地址。</div>
          </el-form-item>

          <el-form-item label="接收短信的手机号">
            <el-input v-model="form.phone" maxlength="20" placeholder="例如 13800000000" clearable />
            <div class="field-tip">演示环境短信通道为模拟发送，会在发送记录中留痕。</div>
          </el-form-item>

          <el-form-item label="免打扰时段">
            <div class="quiet-row">
              <el-time-select
                v-model="form.quietStart"
                start="00:00"
                step="00:30"
                end="23:30"
                placeholder="开始"
              />
              <span class="quiet-sep">至</span>
              <el-time-select
                v-model="form.quietEnd"
                start="00:00"
                step="00:30"
                end="23:30"
                placeholder="结束"
              />
            </div>
            <div class="field-tip">免打扰期间仅紧急呼救等 critical 事件会继续推送。</div>
          </el-form-item>

          <el-form-item label="推送级别">
            <el-radio-group v-model="form.minSeverity">
              <el-radio v-for="item in severityOptions" :key="item.value" :value="item.value">
                {{ item.label }}
              </el-radio>
            </el-radio-group>
          </el-form-item>

          <el-form-item label="每小时上限">
            <el-input-number v-model="form.maxPerHour" :min="0" :max="120" :step="1" />
            <span class="inline-tip">条/小时（各通道合计），0 表示不限</span>
            <div class="field-tip">超出预算的非紧急消息会顺延到下一整点聚合发送；呼救与跌倒不受限制。</div>
          </el-form-item>

          <div class="form-actions">
            <el-button type="primary" :loading="saving" @click="save">保存设置</el-button>
            <el-button :loading="testing" @click="sendTest">发送测试通知</el-button>
          </div>
        </el-form>
      </el-card>

      <div class="side-column">
        <el-card shadow="never" class="tip-card">
          <template #header>
            <div class="card-head">
              <el-icon><Bell /></el-icon>
              <span>触达规则</span>
            </div>
          </template>
          <ul class="rule-list">
            <li><b>紧急呼救</b>：立即推送，忽略免打扰时段。</li>
            <li><b>严重漏服</b>：超时 30 分钟未确认时推送，并自动转社区工单。</li>
            <li><b>疑似漏服</b>：超时 15 分钟按警告级别推送。</li>
            <li><b>主动巡检</b>：风险分 ≥ 60 按紧急级别推送。</li>
            <li><b>去重保护</b>：同一事件同一通道只发送一次，避免重复打扰。</li>
            <li><b>刷屏保护</b>：非紧急消息超出每小时上限后顺延聚合，呼救与跌倒不受限。</li>
          </ul>
        </el-card>

        <el-card shadow="never" class="tip-card">
          <template #header>
            <div class="card-head">
              <span>短信通道说明</span>
            </div>
          </template>
          <p class="tip-text">
            当前演示环境未接入真实短信网关，启用后会生成完整短信内容并记录到发送日志，
            方便比赛演示完整链路。接入运营商网关时只需配置
            <code>SmsService</code> 的华为云短信凭据，无需改动业务代码。
          </p>
        </el-card>
      </div>
    </div>

    <el-card shadow="never" class="log-card route-card">
      <template #header>
        <div class="card-head">
          <span>通知路由</span>
          <el-tag type="success" effect="plain" size="small">按事件分流</el-tag>
          <el-button text size="small" type="primary" :icon="Plus" @click="openRoute()">新增路由</el-button>
          <el-button text size="small" :icon="Refresh" :loading="routesLoading" @click="loadRoutes">刷新</el-button>
        </div>
      </template>
      <p class="route-hint">
        路由按优先级从小到大匹配，先命中先生效。未命中任何路由时，沿用上方的全局通道与免打扰设置。
      </p>
      <el-table v-loading="routesLoading" :data="routes" size="small" empty-text="暂无路由">
        <el-table-column prop="priority" label="优先级" width="76" />
        <el-table-column prop="name" label="路由名称" width="140" show-overflow-tooltip />
        <el-table-column label="事件类型" min-width="170" show-overflow-tooltip>
          <template #default="{ row }">{{ row.eventTypes || '不限' }}</template>
        </el-table-column>
        <el-table-column label="最低级别" width="92">
          <template #default="{ row }">{{ severityLabel(row.minSeverity) }}</template>
        </el-table-column>
        <el-table-column label="通道" width="116">
          <template #default="{ row }">
            {{ row.channels ? row.channels.split(',').map((c) => channelLabel[c] || c).join(' / ') : '沿用全局' }}
          </template>
        </el-table-column>
        <el-table-column label="免打扰" width="92">
          <template #default="{ row }">{{ quietPolicyLabel(row.quietPolicy) }}</template>
        </el-table-column>
        <el-table-column label="节流" width="86">
          <template #default="{ row }">{{ row.minIntervalMinutes ? `${row.minIntervalMinutes} 分钟` : '不限' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="72">
          <template #default="{ row }">
            <el-tag size="small" :type="row.enabled ? 'success' : 'info'" effect="plain">
              {{ row.enabled ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="120" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" size="small" :icon="Edit" @click="openRoute(row)">编辑</el-button>
            <el-button link type="danger" size="small" :icon="Delete" @click="removeRoute(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <div class="governance-grid">
      <el-card shadow="never" class="log-card">
        <template #header>
          <div class="card-head">
            <span>路由诊断预览</span>
            <el-tag type="info" effect="plain" size="small">只读回放</el-tag>
          </div>
        </template>
        <el-form label-position="top" class="preview-form">
          <div class="preview-row">
            <el-form-item label="事件类型">
              <el-input v-model="previewForm.eventType" placeholder="如 missed / sos / geofence" />
            </el-form-item>
            <el-form-item label="级别">
              <el-select v-model="previewForm.severity" style="width: 100%">
                <el-option label="提醒 info" value="info" />
                <el-option label="警告 warning" value="warning" />
                <el-option label="紧急 critical" value="critical" />
              </el-select>
            </el-form-item>
          </div>
          <el-form-item label="标题">
            <el-input v-model="previewForm.title" maxlength="60" />
          </el-form-item>
          <el-form-item label="正文">
            <el-input v-model="previewForm.content" type="textarea" :rows="2" maxlength="200" />
          </el-form-item>
          <el-button type="primary" :loading="previewLoading" @click="runPreview">运行诊断</el-button>
        </el-form>

        <div v-if="previewResult" class="preview-result">
          <el-alert
            :type="previewResult.blocked ? 'error' : 'success'"
            :closable="false"
            show-icon
            :title="previewResult.blocked
              ? '会被屏蔽规则拦截，不会发送'
              : `将命中路由：${previewResult.route?.name || '未命中，沿用全局偏好'}`"
          />
          <div class="preview-meta">
            <span>最终标题：{{ previewResult.finalTitle }}</span>
            <span>通道：{{ (previewResult.channels || []).map((c) => channelLabel[c] || c).join(' / ') || '无可用通道' }}</span>
            <span>免打扰：{{ previewResult.quiet ? '是' : '否' }} · {{ quietPolicyLabel(previewResult.quietPolicy) }}</span>
          </div>
          <ul class="decision-list">
            <li v-for="(item, index) in previewResult.decisions || []" :key="index">{{ item }}</li>
          </ul>
        </div>
      </el-card>

      <el-card shadow="never" class="log-card" v-loading="diagnoseLoading">
        <template #header>
          <div class="card-head">
            <span>近 7 天链路诊断</span>
            <el-button text size="small" :icon="Refresh" @click="loadDiagnose">刷新</el-button>
          </div>
        </template>
        <div class="diag-stats">
          <div><b>{{ diagnose?.sent ?? 0 }}</b><span>已发送</span></div>
          <div><b>{{ diagnose?.failed ?? 0 }}</b><span>失败</span></div>
          <div><b>{{ diagnose?.blocked ?? 0 }}</b><span>规则拦截</span></div>
          <div><b>{{ diagnose?.quietPending ?? 0 }}</b><span>待聚合</span></div>
          <div><b>{{ diagnose?.routed ?? 0 }}</b><span>路由命中</span></div>
          <div><b>{{ diagnose?.unmatched ?? 0 }}</b><span>未命中路由</span></div>
          <div><b>{{ diagnose?.lastHourSent ?? 0 }}</b><span>近 1 小时触达</span></div>
          <div><b>{{ (diagnose?.budgetPerHour ?? 0) > 0 ? diagnose.budgetPerHour : '不限' }}</b><span>每小时预算</span></div>
        </div>
        <el-table :data="routeRows" size="small" empty-text="暂无路由命中记录">
          <el-table-column prop="name" label="路由" min-width="140" show-overflow-tooltip />
          <el-table-column prop="total" label="条数" width="80" />
        </el-table>
        <div v-if="diagnose?.recentBlocked?.length" class="blocked-block">
          <div class="blocked-title">最近被拦截</div>
          <div v-for="item in diagnose.recentBlocked" :key="item.id" class="blocked-item">
            <el-tag size="small" type="danger" effect="plain">{{ item.channel === 'route' ? '节流' : '规则' }}</el-tag>
            <span class="blocked-text">{{ item.title }} · {{ item.reason }}</span>
          </div>
        </div>
      </el-card>
    </div>

    <el-dialog
      v-model="routeDialogVisible"
      :title="editingRouteId ? '编辑通知路由' : '新增通知路由'"
      width="620px"
    >
      <el-form label-width="96px" class="route-form">
        <el-form-item label="路由名称" required>
          <el-input v-model="routeForm.name" maxlength="64" placeholder="如「紧急呼救直达」" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="routeForm.enabled" :active-value="1" :inactive-value="0" />
        </el-form-item>
        <el-form-item label="优先级">
          <el-input-number v-model="routeForm.priority" :min="1" :max="999" />
          <span class="inline-tip">数字越小越先匹配</span>
        </el-form-item>
        <el-form-item label="事件类型">
          <el-input v-model="routeForm.eventTypes" placeholder="逗号分隔，如 sos,fall,missed；留空表示全部" />
        </el-form-item>
        <el-form-item label="最低级别">
          <el-select v-model="routeForm.minSeverity" style="width: 100%">
            <el-option v-for="item in routeSeverityOptions" :key="item.value" :label="item.label" :value="item.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="关键词">
          <el-input v-model="routeForm.keywords" placeholder="逗号分隔；标题或正文命中任意一个即可" />
        </el-form-item>
        <el-form-item label="触达通道">
          <el-checkbox-group v-model="routeForm.channels">
            <el-checkbox value="feishu">飞书</el-checkbox>
            <el-checkbox value="sms">短信</el-checkbox>
          </el-checkbox-group>
          <div class="field-tip">不勾选表示沿用上方全局通道。</div>
        </el-form-item>
        <el-form-item label="免打扰策略">
          <el-select v-model="routeForm.quietPolicy" style="width: 100%">
            <el-option v-for="item in quietPolicies" :key="item.value" :label="item.label" :value="item.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="标题前缀">
          <el-input v-model="routeForm.templatePrefix" maxlength="32" placeholder="如【用药】" />
        </el-form-item>
        <el-form-item label="节流间隔">
          <el-input-number v-model="routeForm.minIntervalMinutes" :min="0" :max="1440" />
          <span class="inline-tip">分钟；0 表示不限制</span>
        </el-form-item>
        <el-form-item label="说明">
          <el-input v-model="routeForm.description" type="textarea" :rows="2" maxlength="255" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="routeDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="routeSaving" @click="submitRoute">保存路由</el-button>
      </template>
    </el-dialog>

    <el-card shadow="never" class="log-card message-card">
      <template #header>
        <div class="card-head">
          <span>亲情留言</span>
          <el-tag type="success" effect="plain" size="small">数字健康助手朗读</el-tag>
        </div>
      </template>
      <div class="message-form">
        <el-select
          v-model="messageForm.elderId"
          placeholder="选择老人"
          style="width: 150px"
          @change="loadMessages"
        >
          <el-option v-for="elder in elders" :key="elder.id" :label="elder.name" :value="elder.id" />
        </el-select>
        <el-input
          v-model="messageForm.content"
          class="message-input"
          type="textarea"
          :rows="2"
          maxlength="120"
          show-word-limit
          placeholder="例如：妈，今天降温，记得加件外套，晚上我给您打电话。"
        />
        <el-button type="primary" :loading="messageSending" @click="sendMessage">发送留言</el-button>
      </div>
      <el-table :data="messages" size="small" empty-text="还没有留言">
        <el-table-column prop="elderName" label="老人" width="90" />
        <el-table-column prop="content" label="留言" min-width="220" show-overflow-tooltip />
        <el-table-column prop="createdAt" label="时间" width="130" />
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="row.read ? 'success' : 'info'" effect="plain">
              {{ row.read ? '已听' : '未听' }}
            </el-tag>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-card shadow="never" class="log-card inbox-card">
      <template #header>
        <div class="card-head">
          <span>通知收件箱</span>
          <el-tag type="warning" effect="plain" size="small">需家属回执</el-tag>
          <el-button text size="small" :loading="inboxLoading" @click="loadInbox">刷新</el-button>
          <el-button text size="small" type="primary" @click="ackAll">全部已知晓</el-button>
        </div>
      </template>
      <el-table v-loading="inboxLoading" :data="inbox" size="small" empty-text="暂无通知">
        <el-table-column prop="createdAt" label="时间" width="160" />
        <el-table-column label="级别" width="80">
          <template #default="{ row }">
            <el-tag size="small" :type="row.severity === 'critical' ? 'danger' : row.severity === 'warning' ? 'warning' : 'info'" effect="plain">
              {{ row.severity === 'critical' ? '紧急' : row.severity === 'warning' ? '警告' : '提醒' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="title" label="标题" width="150" show-overflow-tooltip />
        <el-table-column prop="content" label="内容" min-width="220" show-overflow-tooltip />
        <el-table-column label="通道" width="110">
          <template #default="{ row }">{{ (row.channels || []).map((c) => channelLabel[c] || c).join(' / ') }}</template>
        </el-table-column>
        <el-table-column label="回执" width="150">
          <template #default="{ row }">
            <span v-if="row.ackAt" class="acked-text">{{ row.ackBy || '家属' }}已确认</span>
            <el-button v-else link type="primary" size="small" :loading="ackingId === row.id" @click="ackOne(row)">
              我已知晓
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-card shadow="never" class="log-card">
      <template #header>
        <div class="card-head">
          <span>最近发送记录</span>
          <el-button text size="small" :loading="logsLoading" @click="loadLogs">刷新</el-button>
        </div>
      </template>
      <el-table :data="logs" size="small" empty-text="还没有发送记录，点击「发送测试通知」试试">
        <el-table-column prop="createdAt" label="时间" width="170" />
        <el-table-column label="通道" width="130">
          <template #default="{ row }">
            <el-tag size="small" effect="plain">{{ channelLabel[row.channel] || row.channel }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="title" label="标题" width="150" show-overflow-tooltip />
        <el-table-column prop="content" label="内容" min-width="220" show-overflow-tooltip />
        <el-table-column label="状态" width="120">
          <template #default="{ row }">
            <el-tag size="small" :type="statusMeta[row.status]?.type || 'info'">
              {{ statusMeta[row.status]?.text || '未知' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="reason" label="结果说明" min-width="180" show-overflow-tooltip />
      </el-table>
    </el-card>
  </div>
</template>

<style scoped>
.privacy-entry {
  margin-bottom: 16px;
}
.privacy-link {
  margin-left: 8px;
  color: #0a84ff;
  font-size: 13px;
}
.notify-layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 340px;
  gap: 18px;
  margin-bottom: 18px;
}

.form-card,
.tip-card,
.log-card {
  border-radius: var(--app-radius-lg);
}

.message-card {
  margin-bottom: 18px;
}

.inbox-card {
  margin-bottom: 18px;
}

.acked-text {
  font-size: 12px;
  color: #0d9488;
  font-weight: 600;
}

.message-form {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: flex-start;
  margin-bottom: 12px;
}

.message-input {
  flex: 1;
  min-width: 220px;
}

.card-head {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 600;
  color: var(--app-text);
}

.channel-group {
  display: flex;
  gap: 10px;
}

.channel-group :deep(.el-checkbox-button__inner) {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 9px 16px;
  border-radius: var(--app-radius-sm) !important;
}

.quiet-row {
  display: flex;
  align-items: center;
  gap: 10px;
}

.quiet-sep {
  color: var(--app-text-muted);
  font-size: 13px;
}

.field-tip {
  margin-top: 6px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--app-text-muted);
}

.form-actions {
  display: flex;
  gap: 10px;
  padding-top: 6px;
}

.side-column {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.rule-list {
  margin: 0;
  padding-left: 18px;
  font-size: 13px;
  line-height: 1.9;
  color: var(--app-text-sub);
}

.rule-list b {
  color: var(--app-text);
}

.tip-text {
  margin: 0;
  font-size: 13px;
  line-height: 1.8;
  color: var(--app-text-sub);
}

.tip-text code {
  padding: 1px 5px;
  border-radius: 4px;
  background: #f1f5f7;
  font-size: 12px;
  color: #0f766e;
}

.route-card {
  margin-bottom: 18px;
}

.route-hint {
  margin: 0 0 10px;
  font-size: 12px;
  line-height: 1.7;
  color: var(--app-text-muted);
}

.governance-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 18px;
  margin-bottom: 18px;
}

.preview-form {
  margin-bottom: 12px;
}

.preview-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 160px;
  gap: 12px;
}

.preview-result {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-top: 10px;
  border-top: 1px dashed var(--app-border);
}

.preview-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 16px;
  font-size: 12px;
  color: var(--app-text-sub);
}

.decision-list {
  margin: 0;
  padding-left: 18px;
  font-size: 12px;
  line-height: 1.8;
  color: var(--app-text-sub);
}

.diag-stats {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 12px;
}

.diag-stats div {
  padding: 10px 12px;
  border-radius: var(--app-radius-sm);
  background: #f6f9fa;
  text-align: center;
}

.diag-stats b {
  display: block;
  font-size: 18px;
  color: var(--app-text);
}

.diag-stats span {
  font-size: 12px;
  color: var(--app-text-muted);
}

.blocked-block {
  margin-top: 12px;
}

.blocked-title {
  margin-bottom: 6px;
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text-sub);
}

.blocked-item {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 4px 0;
  font-size: 12px;
  color: var(--app-text-sub);
}

.blocked-text {
  line-height: 1.6;
}

.route-form .inline-tip {
  margin-left: 10px;
  font-size: 12px;
  color: var(--app-text-muted);
}

@media (max-width: 1100px) {
  .notify-layout {
    grid-template-columns: minmax(0, 1fr);
  }

  .side-column {
    flex-direction: row;
    flex-wrap: wrap;
  }

  .side-column > * {
    flex: 1;
    min-width: 260px;
  }

  .governance-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
.form-card,
.tip-card,
.log-card {
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  box-shadow: var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04), 0 10px 26px -20px rgba(10, 47, 43, 0.3));
}

.card-head {
  font-weight: 700;
  letter-spacing: -0.01em;
}

/* 卡片标题：15px、紧字距，和正文拉开层级 */
.card-head > span:first-child {
  font-size: 15px;
  font-weight: 700;
  letter-spacing: -0.015em;
  color: var(--app-text, #102724);
}

.field-tip,
.route-hint,
.quiet-sep {
  color: var(--app-text-muted, #8a9a94);
}

.rule-list,
.tip-text {
  color: var(--app-text-sub, #4d605b);
}

.rule-list b {
  font-weight: 700;
  color: var(--app-text, #102724);
}

.tip-text code {
  background: var(--app-surface-2, #faf7ef);
  color: var(--app-primary, #0f766e);
}

.channel-group :deep(.el-checkbox-button__inner) {
  font-weight: 600;
}

/* 诊断指标：暖白小格 + 等宽数字，替代冷灰底 */
.diag-stats div {
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-md, 14px);
}

.diag-stats b {
  font-size: 28px;
  font-weight: 750;
  line-height: 1.15;
  letter-spacing: -0.03em;
  color: var(--app-text, #102724);
  font-variant-numeric: tabular-nums;
}

.diag-stats span {
  font-size: 11px;
  letter-spacing: 0.01em;
  color: var(--app-text-muted, #8a9a94);
}

.preview-result {
  border-top-color: var(--app-border, rgba(16, 39, 36, 0.09));
}

.preview-meta,
.decision-list {
  color: var(--app-text-sub, #4d605b);
}

.blocked-title {
  font-weight: 700;
  color: var(--app-text-sub, #4d605b);
}

.blocked-item {
  color: var(--app-text-sub, #4d605b);
}

.acked-text {
  color: var(--app-primary, #0f766e);
}
</style>
