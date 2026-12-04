<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  deleteAlertRule,
  deleteNotifyRule,
  getAlertRules,
  getNotifyGovernanceDiagnose,
  getNotifyRules,
  importNotifyRulePresets,
  saveAlertRule,
  saveNotifyRule
} from '../api/admin'
import AdminMobileCard from '../components/admin/AdminMobileCard.vue'
import AdminDialog from '../components/admin/AdminDialog.vue'

const props = defineProps({
  /** 管理端窄屏：表格改为卡片流，避免横向滚动 */
  narrow: { type: Boolean, default: false }
})

const rules = ref([])
const alertRules = ref([])
const diagnose = ref({})
const loading = ref(false)
const importing = ref(false)
const saving = ref(false)
const dialogVisible = ref(false)
const editingId = ref(null)
const form = reactive(emptyRule())

const alertDialogVisible = ref(false)
const alertEditingId = ref(null)
const alertSaving = ref(false)
const alertForm = reactive(emptyAlertRule())

// 行点击先看只读详情，编辑/启停仍走显式按钮，避免误触
const ruleDetailVisible = ref(false)
const ruleDetail = ref(null)
const alertDetailVisible = ref(false)
const alertDetail = ref(null)

function openRuleDetail(row) {
  ruleDetail.value = row
  ruleDetailVisible.value = true
}

function editRuleFromDetail() {
  const row = ruleDetail.value
  ruleDetailVisible.value = false
  if (row) openRule(row)
}

function openAlertDetail(row) {
  alertDetail.value = row
  alertDetailVisible.value = true
}

function editAlertFromDetail() {
  const row = alertDetail.value
  alertDetailVisible.value = false
  if (row) openAlertRule(row)
}

const scopeOptions = [
  { value: 'all', label: '全部事件' },
  { value: 'event:box_open', label: '事件：药盒开盒' },
  { value: 'event:heart_rate', label: '事件：心率' },
  { value: 'event:offline', label: '事件：设备离线' },
  { value: 'device:BAND-WXL-001', label: '示例：指定设备' },
  { value: 'elder:1', label: '示例：指定老人' }
]

const enabledCount = computed(() => rules.value.filter((item) => item.enabled === 1).length)
const totalHits = computed(() => rules.value.reduce((sum, item) => sum + (item.hitCount || 0), 0))

function emptyRule() {
  return {
    pattern: '',
    mode: 'keyword',
    scope: 'all',
    enabled: 1,
    note: ''
  }
}

function emptyAlertRule() {
  return {
    name: '',
    eventType: 'heart_rate',
    expression: '#value > 120',
    level: 'warning',
    action: 'alert',
    title: '',
    content: '',
    enabled: 1,
    priority: 100,
    description: ''
  }
}

function fmt(value) {
  if (!value) return '—'
  return String(value).replace('T', ' ').slice(0, 19)
}

async function loadAll() {
  loading.value = true
  try {
    const [ruleList, alertRuleList, diagnoseData] = await Promise.all([
      getNotifyRules(),
      getAlertRules(),
      getNotifyGovernanceDiagnose()
    ])
    rules.value = ruleList
    alertRules.value = alertRuleList
    diagnose.value = diagnoseData || {}
  } catch (error) {
    ElMessage.error(error?.message || '通知治理数据加载失败')
  } finally {
    loading.value = false
  }
}

function openRule(row) {
  editingId.value = row?.id || null
  Object.assign(form, emptyRule())
  if (row) {
    Object.assign(form, {
      pattern: row.pattern || '',
      mode: row.mode || 'keyword',
      scope: row.scope || 'all',
      enabled: row.enabled ?? 1,
      note: row.note || ''
    })
  }
  dialogVisible.value = true
}

async function submitRule() {
  if (!form.pattern.trim()) {
    ElMessage.warning('请填写关键词或正则表达式')
    return
  }
  saving.value = true
  try {
    await saveNotifyRule({
      id: editingId.value || undefined,
      pattern: form.pattern.trim(),
      mode: form.mode,
      scope: form.scope.trim(),
      enabled: form.enabled ? 1 : 0,
      note: form.note.trim()
    })
    ElMessage.success('规则已保存')
    dialogVisible.value = false
    await loadAll()
  } catch (error) {
    ElMessage.error(error?.message || '保存规则失败')
  } finally {
    saving.value = false
  }
}

async function toggleRule(row) {
  try {
    await saveNotifyRule({ ...row, enabled: row.enabled ? 0 : 1 })
    ElMessage.success(row.enabled ? '规则已停用' : '规则已启用')
    await loadAll()
  } catch (error) {
    ElMessage.error(error?.message || '状态切换失败')
  }
}

async function removeRule(row) {
  try {
    await ElMessageBox.confirm(`确定删除规则「${row.pattern}」？`, '删除规则', { type: 'warning' })
  } catch {
    return
  }
  try {
    await deleteNotifyRule(row.id)
    ElMessage.success('规则已删除')
    await loadAll()
  } catch (error) {
    ElMessage.error(error?.message || '删除规则失败')
  }
}

function actionLabel(action) {
  return { emergency: '触发呼救', alert: '仅告警', ignore: '忽略' }[action] || action || '仅告警'
}

function actionTag(action) {
  return { emergency: 'danger', alert: 'warning', ignore: 'info' }[action] || 'info'
}

async function importPresets() {
  importing.value = true
  try {
    const result = await importNotifyRulePresets()
    ElMessage.success(`已导入 ${result?.created ?? 0} 条常用规则模板`)
    await loadAll()
  } catch (error) {
    ElMessage.error(error?.message || '导入模板失败')
  } finally {
    importing.value = false
  }
}

onMounted(loadAll)

function openAlertRule(row) {
  alertEditingId.value = row?.id || null
  Object.assign(alertForm, emptyAlertRule())
  if (row) {
    Object.assign(alertForm, {
      name: row.name || '',
      eventType: row.eventType || 'heart_rate',
      expression: row.expression || '',
      level: row.level || 'warning',
      action: row.action || 'alert',
      title: row.title || '',
      content: row.content || '',
      enabled: row.enabled ?? 1,
      priority: row.priority ?? 100,
      description: row.description || ''
    })
  }
  alertDialogVisible.value = true
}

async function submitAlertRule() {
  if (!alertForm.name.trim() || !alertForm.expression.trim()) {
    ElMessage.warning('请填写规则名称和条件表达式')
    return
  }
  alertSaving.value = true
  try {
    await saveAlertRule({
      id: alertEditingId.value || undefined,
      name: alertForm.name.trim(),
      eventType: alertForm.eventType.trim(),
      expression: alertForm.expression.trim(),
      level: alertForm.level,
      action: alertForm.action,
      title: alertForm.title.trim() || undefined,
      content: alertForm.content.trim() || undefined,
      enabled: alertForm.enabled ? 1 : 0,
      priority: Number(alertForm.priority) || 100,
      description: alertForm.description.trim() || undefined
    })
    ElMessage.success('告警规则已保存，新的设备上报立即生效')
    alertDialogVisible.value = false
    await loadAll()
  } catch (error) {
    ElMessage.error(error?.message || '保存告警规则失败')
  } finally {
    alertSaving.value = false
  }
}

async function toggleAlertRule(row) {
  try {
    await saveAlertRule({ ...row, enabled: row.enabled ? 0 : 1 })
    ElMessage.success(row.enabled ? '规则已停用' : '规则已启用')
    await loadAll()
  } catch (error) {
    ElMessage.error(error?.message || '状态切换失败')
  }
}

async function removeAlertRule(row) {
  try {
    await ElMessageBox.confirm(`确定删除告警规则「${row.name}」？`, '删除告警规则', { type: 'warning' })
  } catch {
    return
  }
  try {
    await deleteAlertRule(row.id)
    ElMessage.success('告警规则已删除')
    await loadAll()
  } catch (error) {
    ElMessage.error(error?.message || '删除告警规则失败')
  }
}
</script>

<template>
  <div class="notify-governance" v-loading="loading">
    <div class="panel-head">
      <div>
        <h3 class="section-title">通知治理</h3>
        <p class="section-sub">
          一套规则同时作用于事件入库、通知发送与失败重试；SOS 与跌倒事件永远不受屏蔽规则影响。
        </p>
      </div>
      <div class="head-actions">
        <el-button @click="loadAll">刷新</el-button>
        <el-button :loading="importing" @click="importPresets">导入常用模板</el-button>
        <el-button type="primary" @click="openRule()">新增规则</el-button>
      </div>
    </div>

    <div class="stat-grid">
      <div class="stat-card">
        <span>启用规则</span>
        <b>{{ enabledCount }} / {{ rules.length }}</b>
      </div>
      <div class="stat-card">
        <span>累计命中</span>
        <b>{{ totalHits }}</b>
      </div>
      <div class="stat-card">
        <span>24h 跨源合并</span>
        <b>{{ diagnose.duplicate24h ?? 0 }}</b>
      </div>
      <div class="stat-card">
        <span>设备可信度样本</span>
        <b>{{ (diagnose.devices || []).length }}</b>
      </div>
    </div>

    <h4 class="block-title">统一屏蔽规则</h4>
    <el-table
      v-if="!props.narrow"
      :data="rules"
      size="small"
      class="is-clickable-table"
      empty-text="还没有规则，可先导入常用模板"
      @row-click="openRuleDetail"
    >
      <el-table-column prop="pattern" label="关键词 / 正则" min-width="160" show-overflow-tooltip />
      <el-table-column label="模式" width="90">
        <template #default="{ row }">
          <el-tag size="small" :type="row.mode === 'regex' ? 'warning' : 'info'" effect="plain">
            {{ row.mode === 'regex' ? '正则' : '关键词' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="scope" label="生效范围" width="150" show-overflow-tooltip />
      <el-table-column prop="note" label="说明" min-width="160" show-overflow-tooltip />
      <el-table-column prop="hitCount" label="命中" width="80" />
      <el-table-column label="最近命中" width="160">
        <template #default="{ row }">{{ fmt(row.lastHitAt) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="80">
        <template #default="{ row }">
          <el-tag size="small" :type="row.enabled ? 'success' : 'info'" effect="plain">
            {{ row.enabled ? '启用' : '停用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="150" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" size="small" @click.stop="openRule(row)">编辑</el-button>
          <el-button link size="small" @click.stop="toggleRule(row)">{{ row.enabled ? '停用' : '启用' }}</el-button>
          <el-button link type="danger" size="small" @click.stop="removeRule(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <div v-else class="admin-mobile-cards">
      <AdminMobileCard
        v-for="row in rules"
        :key="row.id"
        clickable
        @click="openRuleDetail(row)"
      >
        <div class="mc-head">
          <b class="mc-action">{{ row.pattern }}</b>
          <el-tag size="small" :type="row.mode === 'regex' ? 'warning' : 'info'" effect="plain">
            {{ row.mode === 'regex' ? '正则' : '关键词' }}
          </el-tag>
        </div>
        <p class="mc-detail">{{ row.note || '未填写说明' }}</p>
        <div class="mc-meta">
          <span><em>范围</em>{{ row.scope || 'all' }}</span>
          <span><em>命中</em>{{ row.hitCount ?? 0 }}</span>
          <span><em>最近</em>{{ fmt(row.lastHitAt) }}</span>
          <span><em>状态</em>{{ row.enabled ? '启用' : '停用' }}</span>
        </div>
        <div class="mc-actions">
          <el-button size="small" @click.stop="openRule(row)">编辑</el-button>
          <el-button size="small" @click.stop="toggleRule(row)">{{ row.enabled ? '停用' : '启用' }}</el-button>
          <el-button size="small" type="danger" plain @click.stop="removeRule(row)">删除</el-button>
        </div>
      </AdminMobileCard>
      <div v-if="!rules.length" class="admin-mobile-empty">还没有规则，可先导入常用模板</div>
    </div>

    <div class="block-head">
      <h4 class="block-title">告警规则（设备阈值）</h4>
      <el-button size="small" type="primary" plain @click="openAlertRule()">新增告警规则</el-button>
    </div>
    <el-table
      v-if="!props.narrow"
      :data="alertRules"
      size="small"
      class="is-clickable-table"
      empty-text="暂无告警规则，可新增心率 / 体温阈值"
      @row-click="openAlertDetail"
    >
      <el-table-column prop="name" label="规则" min-width="130" show-overflow-tooltip />
      <el-table-column prop="eventType" label="事件" width="110" />
      <el-table-column prop="expression" label="条件" min-width="180" show-overflow-tooltip />
      <el-table-column label="动作" width="110">
        <template #default="{ row }">
          <el-tag size="small" :type="actionTag(row.action)" effect="plain">{{ actionLabel(row.action) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="level" label="级别" width="90" />
      <el-table-column prop="priority" label="优先级" width="80" />
      <el-table-column prop="hitCount" label="命中" width="70" />
      <el-table-column label="状态" width="80">
        <template #default="{ row }">
          <el-tag size="small" :type="row.enabled ? 'success' : 'info'" effect="plain">
            {{ row.enabled ? '启用' : '停用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="150" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" size="small" @click.stop="openAlertRule(row)">编辑</el-button>
          <el-button link size="small" @click.stop="toggleAlertRule(row)">{{ row.enabled ? '停用' : '启用' }}</el-button>
          <el-button link type="danger" size="small" @click.stop="removeAlertRule(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <div v-else class="admin-mobile-cards">
      <AdminMobileCard
        v-for="row in alertRules"
        :key="row.id"
        clickable
        @click="openAlertDetail(row)"
      >
        <div class="mc-head">
          <div class="mc-title">
            <b>{{ row.name }}</b>
            <em>{{ row.eventType }} · {{ row.expression }}</em>
          </div>
          <el-tag size="small" :type="actionTag(row.action)" effect="plain">
            {{ actionLabel(row.action) }}
          </el-tag>
        </div>
        <div class="mc-meta">
          <span><em>级别</em>{{ row.level || '—' }}</span>
          <span><em>优先级</em>{{ row.priority ?? 100 }}</span>
          <span><em>命中</em>{{ row.hitCount ?? 0 }}</span>
          <span><em>状态</em>{{ row.enabled ? '启用' : '停用' }}</span>
        </div>
        <div class="mc-actions">
          <el-button size="small" @click.stop="openAlertRule(row)">编辑</el-button>
          <el-button size="small" @click.stop="toggleAlertRule(row)">{{ row.enabled ? '停用' : '启用' }}</el-button>
          <el-button size="small" type="danger" plain @click.stop="removeAlertRule(row)">删除</el-button>
        </div>
      </AdminMobileCard>
      <div v-if="!alertRules.length" class="admin-mobile-empty">暂无告警规则，可新增心率 / 体温阈值</div>
    </div>

    <AdminDialog v-model="ruleDetailVisible" title="屏蔽规则详情" width="min(520px, 94vw)">
      <el-descriptions v-if="ruleDetail" :column="1" border size="small">
        <el-descriptions-item label="关键词 / 正则">{{ ruleDetail.pattern || '—' }}</el-descriptions-item>
        <el-descriptions-item label="匹配模式">
          {{ ruleDetail.mode === 'regex' ? '正则匹配' : '关键词包含' }}
        </el-descriptions-item>
        <el-descriptions-item label="生效范围">{{ ruleDetail.scope || 'all' }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{ ruleDetail.enabled ? '启用' : '停用' }}</el-descriptions-item>
        <el-descriptions-item label="累计命中">{{ ruleDetail.hitCount ?? 0 }} 次</el-descriptions-item>
        <el-descriptions-item label="最近命中">{{ fmt(ruleDetail.lastHitAt) }}</el-descriptions-item>
        <el-descriptions-item label="说明">{{ ruleDetail.note || '—' }}</el-descriptions-item>
      </el-descriptions>
      <template #footer>
        <el-button @click="ruleDetailVisible = false">关闭</el-button>
        <el-button type="primary" @click="editRuleFromDetail">编辑规则</el-button>
      </template>
    </AdminDialog>

    <AdminDialog v-model="alertDetailVisible" title="告警规则详情" width="min(520px, 94vw)">
      <el-descriptions v-if="alertDetail" :column="1" border size="small">
        <el-descriptions-item label="规则名称">{{ alertDetail.name || '—' }}</el-descriptions-item>
        <el-descriptions-item label="事件类型">{{ alertDetail.eventType || '—' }}</el-descriptions-item>
        <el-descriptions-item label="条件表达式">{{ alertDetail.expression || '—' }}</el-descriptions-item>
        <el-descriptions-item label="命中动作">{{ actionLabel(alertDetail.action) }}</el-descriptions-item>
        <el-descriptions-item label="事件级别">{{ alertDetail.level || '—' }}</el-descriptions-item>
        <el-descriptions-item label="优先级">{{ alertDetail.priority ?? 100 }}</el-descriptions-item>
        <el-descriptions-item label="累计命中">{{ alertDetail.hitCount ?? 0 }} 次</el-descriptions-item>
        <el-descriptions-item label="状态">{{ alertDetail.enabled ? '启用' : '停用' }}</el-descriptions-item>
        <el-descriptions-item label="事件标题">{{ alertDetail.title || '—' }}</el-descriptions-item>
        <el-descriptions-item label="事件说明">{{ alertDetail.content || '—' }}</el-descriptions-item>
        <el-descriptions-item label="配置说明">{{ alertDetail.description || '—' }}</el-descriptions-item>
      </el-descriptions>
      <template #footer>
        <el-button @click="alertDetailVisible = false">关闭</el-button>
        <el-button type="primary" @click="editAlertFromDetail">编辑规则</el-button>
      </template>
    </AdminDialog>

    <el-dialog
      v-model="alertDialogVisible"
      class="admin-dialog"
      append-to-body
      :title="alertEditingId ? '编辑告警规则' : '新增告警规则'"
      width="min(560px, 94vw)"
    >
      <el-form label-width="96px">
        <el-form-item label="规则名称" required>
          <el-input v-model="alertForm.name" maxlength="64" placeholder="如 心率严重异常" />
        </el-form-item>
        <el-form-item label="事件类型" required>
          <el-select v-model="alertForm.eventType" filterable allow-create style="width: 100%">
            <el-option label="心率 heart_rate" value="heart_rate" />
            <el-option label="体温 temp" value="temp" />
            <el-option label="开盒 box_open" value="box_open" />
            <el-option label="离线 offline" value="offline" />
          </el-select>
        </el-form-item>
        <el-form-item label="条件表达式" required>
          <el-input
            v-model="alertForm.expression"
            type="textarea"
            :rows="2"
            maxlength="500"
            placeholder="#value > 120 || #value < 45"
          />
          <div class="form-tip">
            使用 SpEL，变量 #value 为上报值；体温以 0.1℃ 为单位，同时提供 #display 便于展示。
          </div>
        </el-form-item>
        <el-form-item label="命中动作">
          <el-radio-group v-model="alertForm.action">
            <el-radio value="emergency">触发呼救</el-radio>
            <el-radio value="alert">仅告警</el-radio>
            <el-radio value="ignore">忽略</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="事件级别">
          <el-select v-model="alertForm.level" style="width: 160px">
            <el-option label="normal" value="normal" />
            <el-option label="info" value="info" />
            <el-option label="warning" value="warning" />
            <el-option label="danger" value="danger" />
          </el-select>
        </el-form-item>
        <el-form-item label="优先级">
          <el-input-number v-model="alertForm.priority" :min="1" :max="999" />
          <span class="form-tip inline-tip">数字越小越先匹配</span>
        </el-form-item>
        <el-form-item label="事件标题">
          <el-input v-model="alertForm.title" maxlength="128" placeholder="紧急事件标题，可留空" />
        </el-form-item>
        <el-form-item label="事件说明">
          <el-input
            v-model="alertForm.content"
            type="textarea"
            :rows="2"
            maxlength="255"
            placeholder="支持占位符，如：检测到体温 {display} ℃"
          />
        </el-form-item>
        <el-form-item label="配置说明">
          <el-input v-model="alertForm.description" type="textarea" :rows="2" maxlength="255" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="alertForm.enabled" :active-value="1" :inactive-value="0" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="alertDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="alertSaving" @click="submitAlertRule">保存规则</el-button>
      </template>
    </el-dialog>

    <div class="two-col">
      <div>
        <h4 class="block-title">最近跨源合并</h4>
        <el-table v-if="!props.narrow" :data="diagnose.recentDuplicates || []" size="small" empty-text="暂无重复上报">
          <el-table-column prop="event_type" label="类型" width="100" />
          <el-table-column prop="device_sn" label="设备" width="130" show-overflow-tooltip />
          <el-table-column prop="canonical_id" label="主事件" width="80" />
          <el-table-column prop="dedupe_note" label="仲裁说明" min-width="220" show-overflow-tooltip />
        </el-table>
        <div v-else class="admin-mobile-cards">
          <article
            v-for="(row, index) in diagnose.recentDuplicates || []"
            :key="index"
            class="admin-mobile-card"
          >
            <div class="mc-head">
              <b class="mc-action">{{ row.event_type }}</b>
              <span class="mc-time">主事件 {{ row.canonical_id }}</span>
            </div>
            <p class="mc-detail">{{ row.dedupe_note || '—' }}</p>
            <div class="mc-meta">
              <span><em>设备</em>{{ row.device_sn || '—' }}</span>
            </div>
          </article>
          <div v-if="!(diagnose.recentDuplicates || []).length" class="admin-mobile-empty">暂无重复上报</div>
        </div>
      </div>
      <div>
        <h4 class="block-title">设备可信度</h4>
        <el-table v-if="!props.narrow" :data="diagnose.devices || []" size="small" empty-text="暂无设备数据">
          <el-table-column prop="deviceName" label="设备" min-width="120" show-overflow-tooltip />
          <el-table-column prop="deviceType" label="类型" width="80" />
          <el-table-column prop="battery" label="电量" width="70" />
          <el-table-column prop="trust" label="可信度" width="80" />
          <el-table-column label="最近上报" width="160">
            <template #default="{ row }">{{ fmt(row.lastSeen) }}</template>
          </el-table-column>
        </el-table>
        <div v-else class="admin-mobile-cards">
          <article v-for="(row, index) in diagnose.devices || []" :key="index" class="admin-mobile-card">
            <div class="mc-head">
              <b class="mc-action">{{ row.deviceName || '未命名设备' }}</b>
              <span class="mc-time">{{ row.deviceType || '—' }}</span>
            </div>
            <div class="mc-meta">
              <span><em>电量</em>{{ row.battery ?? '—' }}</span>
              <span><em>可信度</em>{{ row.trust ?? '—' }}</span>
              <span><em>最近上报</em>{{ fmt(row.lastSeen) }}</span>
            </div>
          </article>
          <div v-if="!(diagnose.devices || []).length" class="admin-mobile-empty">暂无设备数据</div>
        </div>
      </div>
    </div>

    <div class="two-col">
      <div>
        <h4 class="block-title">路由使用分布（近 7 天）</h4>
        <el-table v-if="!props.narrow" :data="diagnose.routeUsage || []" size="small" empty-text="暂无路由命中记录">
          <el-table-column prop="name" label="路由" min-width="160" show-overflow-tooltip />
          <el-table-column prop="total" label="条数" width="90" />
        </el-table>
        <div v-else class="admin-mobile-cards">
          <article v-for="(row, index) in diagnose.routeUsage || []" :key="index" class="admin-mobile-card">
            <div class="mc-head">
              <b class="mc-action">{{ row.name }}</b>
              <span class="mc-time">{{ row.total ?? 0 }} 条</span>
            </div>
          </article>
          <div v-if="!(diagnose.routeUsage || []).length" class="admin-mobile-empty">暂无路由命中记录</div>
        </div>
      </div>
      <div>
        <h4 class="block-title">最近被拦截</h4>
        <el-table v-if="!props.narrow" :data="diagnose.recentBlocked || []" size="small" empty-text="暂无拦截记录">
          <el-table-column prop="title" label="标题" min-width="140" show-overflow-tooltip />
          <el-table-column prop="channel" label="环节" width="80" />
          <el-table-column prop="reason" label="原因" min-width="180" show-overflow-tooltip />
        </el-table>
        <div v-else class="admin-mobile-cards">
          <article v-for="(row, index) in diagnose.recentBlocked || []" :key="index" class="admin-mobile-card">
            <div class="mc-head">
              <b class="mc-action">{{ row.title || '未命名通知' }}</b>
              <span class="mc-time">{{ row.channel || '—' }}</span>
            </div>
            <p class="mc-detail">{{ row.reason || '—' }}</p>
          </article>
          <div v-if="!(diagnose.recentBlocked || []).length" class="admin-mobile-empty">暂无拦截记录</div>
        </div>
      </div>
    </div>

    <el-dialog
      v-model="dialogVisible"
      class="admin-dialog"
      append-to-body
      :title="editingId ? '编辑屏蔽规则' : '新增屏蔽规则'"
      width="min(520px, 94vw)"
    >
      <el-form label-width="92px">
        <el-form-item label="关键词/正则" required>
          <el-input v-model="form.pattern" maxlength="80" placeholder="如 测试 / 心跳 / ^系统公告" />
        </el-form-item>
        <el-form-item label="匹配模式">
          <el-radio-group v-model="form.mode">
            <el-radio value="keyword">关键词包含</el-radio>
            <el-radio value="regex">正则匹配</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="生效范围">
          <el-select v-model="form.scope" filterable allow-create style="width: 100%">
            <el-option v-for="item in scopeOptions" :key="item.value" :label="item.label" :value="item.value" />
          </el-select>
          <div class="form-tip">支持 all / event:类型 / device:序列号 / elder:老人ID。</div>
        </el-form-item>
        <el-form-item label="说明">
          <el-input v-model="form.note" type="textarea" :rows="2" maxlength="255" placeholder="命中后写进通知日志，便于追溯" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" :active-value="1" :inactive-value="0" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitRule">保存规则</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.notify-governance {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.panel-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.section-title {
  margin: 0 0 4px;
  font-size: 16px;
  color: var(--app-text);
}

.section-sub {
  margin: 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--app-text-muted);
  max-width: 720px;
}

.head-actions {
  display: flex;
  gap: 8px;
}

.block-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.inline-tip {
  margin-left: 8px;
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}

.stat-card {
  padding: 14px 16px;
  border-radius: var(--app-radius-sm);
  background: #f6f9fa;
}

.stat-card span {
  display: block;
  font-size: 12px;
  color: var(--app-text-muted);
}

.stat-card b {
  display: block;
  margin-top: 6px;
  font-size: 22px;
  color: var(--app-text);
}

.block-title {
  margin: 4px 0 0;
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text-sub);
}

.two-col {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 18px;
}

.form-tip {
  margin-top: 6px;
  font-size: 12px;
  color: var(--app-text-muted);
}

@media (max-width: 1200px) {
  .stat-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .two-col {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
