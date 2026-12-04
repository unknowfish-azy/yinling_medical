<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  getAiCost,
  getFeatureFlags,
  getRuleCenter,
  getRuleVersions,
  publishRuleVersion,
  rollbackRule,
  saveFeatureFlag,
  testRule,
  toggleFeatureFlag,
  toggleRule
} from '../../api/adminExt'
import AdminMobileCard from './AdminMobileCard.vue'
import AdminDialog from './AdminDialog.vue'

const props = defineProps({
  /** 管理端窄屏：表格改为卡片流 */
  narrow: { type: Boolean, default: false }
})

const ruleList = ref([])
const ruleVersionDialog = ref(false)
const ruleVersionList = ref([])
const ruleVersionRule = ref(null)
const ruleTestDialog = ref(false)
const ruleTestForm = reactive({ ruleId: null, expression: '', value: 100, result: null, error: '' })
const ruleDetailVisible = ref(false)
const ruleDetail = ref(null)

const flags = ref([])
const flagDialog = ref(false)
const flagDetailVisible = ref(false)
const flagDetail = ref(null)
const flagForm = reactive({
  id: null,
  flagKey: '',
  name: '',
  description: '',
  enabled: 1,
  communities: '',
  rolloutPercent: 100
})

const aiCostDays = ref(30)
const aiCost = ref({ rows: [], prices: [], total: 0 })

async function loadRules() {
  try {
    ruleList.value = await getRuleCenter()
  } catch (error) {
    ElMessage.error(error?.message || '规则加载失败')
  }
}

async function toggleRuleRow(row) {
  try {
    await toggleRule(row.id, row.enabled === 1 ? 0 : 1)
    await loadRules()
  } catch (error) {
    ElMessage.error(error?.message || '启停失败')
  }
}

function openRuleTest(row) {
  ruleTestForm.ruleId = row.id
  ruleTestForm.expression = row.expression
  ruleTestForm.value = 100
  ruleTestForm.result = null
  ruleTestForm.error = ''
  ruleTestDialog.value = true
}

async function runRuleTest() {
  try {
    const data = await testRule({ expression: ruleTestForm.expression, value: ruleTestForm.value })
    ruleTestForm.result = data
    ruleTestForm.error = ''
  } catch (error) {
    ruleTestForm.result = null
    ruleTestForm.error = error?.message || '试算失败'
  }
}

async function openRuleVersions(row) {
  ruleVersionRule.value = row
  try {
    ruleVersionList.value = await getRuleVersions(row.id)
    ruleVersionDialog.value = true
  } catch (error) {
    ElMessage.error(error?.message || '版本加载失败')
  }
}

async function publishRuleVersionRow(row) {
  try {
    await publishRuleVersion(row.id)
    ElMessage.success('已记录当前版本')
    await openRuleVersions(row)
  } catch (error) {
    ElMessage.error(error?.message || '记录版本失败')
  }
}

async function rollbackRuleVersion(version) {
  try {
    await rollbackRule(ruleVersionRule.value.id, version.id)
    ElMessage.success('已回滚到该版本')
    ruleVersionDialog.value = false
    await loadRules()
  } catch (error) {
    ElMessage.error(error?.message || '回滚失败')
  }
}

async function loadFlags() {
  try {
    flags.value = await getFeatureFlags()
  } catch (error) {
    ElMessage.error(error?.message || '灰度开关加载失败')
  }
}

function openFlagDialog(row = null) {
  flagForm.id = row?.id ?? null
  flagForm.flagKey = row?.flagKey ?? ''
  flagForm.name = row?.name ?? ''
  flagForm.description = row?.description ?? ''
  flagForm.enabled = row?.enabled ?? 1
  flagForm.communities = row?.communities ?? ''
  flagForm.rolloutPercent = row?.rolloutPercent ?? 100
  flagDialog.value = true
}

// 行/卡片点开先看只读详情，避免在列表里误触启停或改阈值
function openRuleDetail(row) {
  ruleDetail.value = row
  ruleDetailVisible.value = true
}

function ruleDetailAction(action) {
  const row = ruleDetail.value
  ruleDetailVisible.value = false
  if (!row) return
  if (action === 'test') openRuleTest(row)
  else if (action === 'versions') openRuleVersions(row)
  else if (action === 'toggle') toggleRuleRow(row)
}

function openFlagDetail(row) {
  flagDetail.value = row
  flagDetailVisible.value = true
}

function flagDetailAction(action) {
  const row = flagDetail.value
  flagDetailVisible.value = false
  if (!row) return
  if (action === 'edit') openFlagDialog(row)
  else if (action === 'toggle') toggleFlagRow(row)
}

async function submitFlag() {
  if (!flagForm.flagKey.trim() || !flagForm.name.trim()) {
    ElMessage.warning('请填写开关标识与名称')
    return
  }
  try {
    await saveFeatureFlag({ ...flagForm })
    ElMessage.success('已保存')
    flagDialog.value = false
    await loadFlags()
  } catch (error) {
    ElMessage.error(error?.message || '保存失败')
  }
}

async function toggleFlagRow(row) {
  try {
    await toggleFeatureFlag(row.id, row.enabled === 1 ? 0 : 1)
    await loadFlags()
  } catch (error) {
    ElMessage.error(error?.message || '切换失败')
  }
}

async function loadAiCost() {
  try {
    aiCost.value = await getAiCost(aiCostDays.value)
  } catch (error) {
    ElMessage.error(error?.message || '成本数据加载失败')
  }
}

function formatMoney(value) {
  return `¥${Number(value ?? 0).toFixed(2)}`
}

function reload() {
  loadRules()
  loadFlags()
  loadAiCost()
}

onMounted(reload)
defineExpose({ reload })
</script>

<template>
  <section class="panel">
    <div class="effect-toolbar">
      <span class="muted">规则改动立即生效；改阈值前先用「试算」验证表达式</span>
      <el-button size="small" @click="loadRules">刷新规则</el-button>
    </div>
    <el-table
      v-if="!props.narrow"
      :data="ruleList"
      size="small"
      class="is-clickable-table"
      empty-text="暂无告警规则"
      @row-click="openRuleDetail"
    >
      <el-table-column prop="name" label="规则" min-width="140" />
      <el-table-column prop="eventType" label="事件类型" width="110" />
      <el-table-column prop="expression" label="条件表达式" min-width="190" show-overflow-tooltip />
      <el-table-column prop="level" label="级别" width="80" />
      <el-table-column prop="action" label="动作" width="90" />
      <el-table-column prop="hitCount" label="命中" width="70" align="right" />
      <el-table-column label="状态" width="80">
        <template #default="{ row }">
          <el-tag size="small" :type="row.enabled === 1 ? 'success' : 'info'" effect="plain">
            {{ row.enabled === 1 ? '启用' : '停用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="230" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" size="small" @click.stop="toggleRuleRow(row)">
            {{ row.enabled === 1 ? '停用' : '启用' }}
          </el-button>
          <el-button link type="primary" size="small" @click.stop="openRuleTest(row)">试算</el-button>
          <el-button link size="small" @click.stop="openRuleVersions(row)">版本</el-button>
          <el-button link size="small" @click.stop="publishRuleVersionRow(row)">记录</el-button>
        </template>
      </el-table-column>
    </el-table>

    <div v-else class="admin-mobile-cards">
      <AdminMobileCard
        v-for="(row, index) in ruleList"
        :key="row.id ?? index"
        clickable
        :off="row.enabled !== 1"
        @click="openRuleDetail(row)"
      >
        <div class="mc-head">
          <div class="mc-title">
            <b>{{ row.name }}</b>
            <em>{{ row.eventType }} · {{ row.level }} · {{ row.action }}</em>
          </div>
          <el-tag size="small" :type="row.enabled === 1 ? 'success' : 'info'" effect="plain">
            {{ row.enabled === 1 ? '启用' : '停用' }}
          </el-tag>
        </div>
        <p class="mc-detail">{{ row.expression || '—' }}</p>
        <div class="mc-meta">
          <span><em>命中</em>{{ row.hitCount ?? 0 }}</span>
          <span><em>事件类型</em>{{ row.eventType || '—' }}</span>
        </div>
        <div class="mc-actions">
          <el-button size="small" @click.stop="toggleRuleRow(row)">
            {{ row.enabled === 1 ? '停用' : '启用' }}
          </el-button>
          <el-button size="small" @click.stop="openRuleTest(row)">试算</el-button>
          <el-button size="small" @click.stop="openRuleVersions(row)">版本</el-button>
          <el-button size="small" @click.stop="publishRuleVersionRow(row)">记录</el-button>
        </div>
      </AdminMobileCard>
      <div v-if="!ruleList.length" class="admin-mobile-empty">暂无告警规则</div>
    </div>

    <h3 class="section-title">灰度开关</h3>
    <div class="effect-toolbar">
      <span class="muted">按社区与比例灰度，出问题可一键停用回退</span>
      <el-button size="small" type="primary" plain @click="openFlagDialog()">新增开关</el-button>
    </div>
    <el-table
      v-if="!props.narrow"
      :data="flags"
      size="small"
      class="is-clickable-table"
      empty-text="暂无灰度开关"
      @row-click="openFlagDetail"
    >
      <el-table-column prop="name" label="名称" min-width="140" />
      <el-table-column prop="flagKey" label="标识" min-width="150" />
      <el-table-column prop="description" label="说明" min-width="200" show-overflow-tooltip />
      <el-table-column label="灰度社区" min-width="130">
        <template #default="{ row }">{{ row.communities || '全部社区' }}</template>
      </el-table-column>
      <el-table-column label="比例" width="70" align="right">
        <template #default="{ row }">{{ row.rolloutPercent }}%</template>
      </el-table-column>
      <el-table-column label="状态" width="80">
        <template #default="{ row }">
          <el-tag size="small" :type="row.enabled === 1 ? 'success' : 'info'" effect="plain">
            {{ row.enabled === 1 ? '开启' : '关闭' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="120">
        <template #default="{ row }">
          <el-button link type="primary" size="small" @click.stop="openFlagDialog(row)">编辑</el-button>
          <el-button link size="small" @click.stop="toggleFlagRow(row)">{{ row.enabled === 1 ? '停用' : '启用' }}</el-button>
        </template>
      </el-table-column>
    </el-table>

    <div v-else class="admin-mobile-cards">
      <AdminMobileCard
        v-for="(row, index) in flags"
        :key="row.id ?? index"
        clickable
        :off="row.enabled !== 1"
        @click="openFlagDetail(row)"
      >
        <div class="mc-head">
          <div class="mc-title">
            <b>{{ row.name }}</b>
            <em>{{ row.flagKey }}</em>
          </div>
          <el-tag size="small" :type="row.enabled === 1 ? 'success' : 'info'" effect="plain">
            {{ row.enabled === 1 ? '开启' : '关闭' }}
          </el-tag>
        </div>
        <p class="mc-detail">{{ row.description || '—' }}</p>
        <div class="mc-meta">
          <span><em>灰度社区</em>{{ row.communities || '全部社区' }}</span>
          <span><em>比例</em>{{ row.rolloutPercent }}%</span>
        </div>
        <div class="mc-actions">
          <el-button size="small" @click.stop="openFlagDialog(row)">编辑</el-button>
          <el-button size="small" @click.stop="toggleFlagRow(row)">{{ row.enabled === 1 ? '停用' : '启用' }}</el-button>
        </div>
      </AdminMobileCard>
      <div v-if="!flags.length" class="admin-mobile-empty">暂无灰度开关</div>
    </div>

    <h3 class="section-title">AI 成本核算</h3>
    <div class="effect-toolbar">
      <el-radio-group :model-value="aiCostDays" size="small" @change="(value) => { aiCostDays = value; loadAiCost() }">
        <el-radio-button :value="7">近 7 天</el-radio-button>
        <el-radio-button :value="30">近 30 天</el-radio-button>
        <el-radio-button :value="90">近 90 天</el-radio-button>
      </el-radio-group>
      <span class="muted">合计 <b>{{ formatMoney(aiCost.total) }}</b></span>
    </div>
    <div class="price-editor">
      <div v-for="price in aiCost.prices || []" :key="price.scene" class="price-chip">
        <span>{{ price.name }}</span>
        <b>¥{{ price.unitPrice }}/次</b>
      </div>
    </div>
    <el-table v-if="!props.narrow" :data="aiCost.rows || []" size="small" empty-text="暂无调用数据">
      <el-table-column prop="community" label="社区" min-width="120" />
      <el-table-column prop="sis" label="语音识别" width="90" align="right" />
      <el-table-column prop="ocr" label="OCR" width="80" align="right" />
      <el-table-column prop="llm" label="大模型" width="80" align="right" />
      <el-table-column prop="sms" label="短信" width="80" align="right" />
      <el-table-column label="估算成本" width="120" align="right">
        <template #default="{ row }"><b>{{ formatMoney(row.cost) }}</b></template>
      </el-table-column>
    </el-table>

    <div v-else class="admin-mobile-cards">
      <AdminMobileCard v-for="(row, index) in aiCost.rows || []" :key="row.community + index">
        <div class="mc-head">
          <b class="mc-action">{{ row.community }}</b>
          <b>{{ formatMoney(row.cost) }}</b>
        </div>
        <div class="mc-meta">
          <span><em>语音识别</em>{{ row.sis ?? 0 }}</span>
          <span><em>OCR</em>{{ row.ocr ?? 0 }}</span>
          <span><em>大模型</em>{{ row.llm ?? 0 }}</span>
          <span><em>短信</em>{{ row.sms ?? 0 }}</span>
        </div>
      </AdminMobileCard>
      <div v-if="!(aiCost.rows || []).length" class="admin-mobile-empty">暂无调用数据</div>
    </div>

    <AdminDialog v-model="ruleTestDialog" title="规则表达式试算" width="460px">
      <el-form label-width="80px">
        <el-form-item label="表达式">
          <el-input v-model="ruleTestForm.expression" type="textarea" :rows="2" />
        </el-form-item>
        <el-form-item label="测试值">
          <el-input-number v-model="ruleTestForm.value" :step="1" />
        </el-form-item>
      </el-form>
      <div class="rule-test-result">
        <el-tag v-if="ruleTestForm.result" :type="ruleTestForm.result.matched ? 'danger' : 'success'" effect="plain">
          {{ ruleTestForm.result.matched ? '命中规则' : '未命中' }}
        </el-tag>
        <span v-if="ruleTestForm.result" class="muted">测试值 {{ ruleTestForm.result.value }}</span>
        <span v-if="ruleTestForm.error" class="rule-test-error">{{ ruleTestForm.error }}</span>
      </div>
      <template #footer>
        <el-button @click="ruleTestDialog = false">关闭</el-button>
        <el-button type="primary" @click="runRuleTest">试算</el-button>
      </template>
    </AdminDialog>

    <AdminDialog v-model="ruleVersionDialog" :title="`规则版本 · ${ruleVersionRule?.name || ''}`" width="620px">
      <el-table :data="ruleVersionList" size="small" empty-text="暂无版本记录">
        <el-table-column prop="action" label="动作" width="90" />
        <el-table-column prop="operator" label="操作人" width="100" />
        <el-table-column prop="createdAt" label="时间" width="170" />
        <el-table-column label="操作" width="90">
          <template #default="{ row }">
            <el-button link type="warning" size="small" @click="rollbackRuleVersion(row)">回滚</el-button>
          </template>
        </el-table-column>
      </el-table>
      <template #footer>
        <el-button @click="ruleVersionDialog = false">关闭</el-button>
      </template>
    </AdminDialog>

    <AdminDialog v-model="ruleDetailVisible" :title="`告警规则 · ${ruleDetail?.name || ''}`" width="520px">
      <div v-if="ruleDetail" class="info-detail">
        <div class="info-detail-grid">
          <div class="info-detail-row"><span>事件类型</span><b>{{ ruleDetail.eventType || '—' }}</b></div>
          <div class="info-detail-row"><span>级别</span><b>{{ ruleDetail.level || '—' }}</b></div>
          <div class="info-detail-row"><span>联动动作</span><b>{{ ruleDetail.action || '—' }}</b></div>
          <div class="info-detail-row"><span>累计命中</span><b>{{ ruleDetail.hitCount ?? 0 }} 次</b></div>
          <div class="info-detail-row">
            <span>状态</span>
            <b :class="{ 'text-danger': ruleDetail.enabled !== 1 }">{{ ruleDetail.enabled === 1 ? '启用中' : '已停用' }}</b>
          </div>
        </div>
        <p class="info-detail-note">条件表达式：{{ ruleDetail.expression || '—' }}</p>
        <p class="info-detail-note">规则改动立即生效；调阈值前建议先试算，确认命中结果后再启停。</p>
        <div class="info-detail-actions">
          <el-button @click="ruleDetailVisible = false">关闭</el-button>
          <el-button @click="ruleDetailAction('test')">试算</el-button>
          <el-button @click="ruleDetailAction('versions')">版本记录</el-button>
          <el-button
            :type="ruleDetail.enabled === 1 ? 'danger' : 'success'"
            @click="ruleDetailAction('toggle')"
          >
            {{ ruleDetail.enabled === 1 ? '停用规则' : '启用规则' }}
          </el-button>
        </div>
      </div>
    </AdminDialog>

    <AdminDialog v-model="flagDetailVisible" :title="`灰度开关 · ${flagDetail?.name || ''}`" width="500px">
      <div v-if="flagDetail" class="info-detail">
        <div class="info-detail-grid">
          <div class="info-detail-row"><span>开关标识</span><b>{{ flagDetail.flagKey || '—' }}</b></div>
          <div class="info-detail-row">
            <span>状态</span>
            <b :class="{ 'text-danger': flagDetail.enabled !== 1 }">{{ flagDetail.enabled === 1 ? '开启' : '关闭' }}</b>
          </div>
          <div class="info-detail-row"><span>灰度社区</span><b>{{ flagDetail.communities || '全部社区' }}</b></div>
          <div class="info-detail-row"><span>灰度比例</span><b>{{ flagDetail.rolloutPercent }}%</b></div>
        </div>
        <p class="info-detail-note">说明：{{ flagDetail.description || '—' }}</p>
        <p class="info-detail-note">出问题时先停用开关回退，再继续排查；停用只影响命中判断，不删除配置。</p>
        <div class="info-detail-actions">
          <el-button @click="flagDetailVisible = false">关闭</el-button>
          <el-button @click="flagDetailAction('edit')">编辑配置</el-button>
          <el-button
            :type="flagDetail.enabled === 1 ? 'danger' : 'success'"
            @click="flagDetailAction('toggle')"
          >
            {{ flagDetail.enabled === 1 ? '停用开关' : '启用开关' }}
          </el-button>
        </div>
      </div>
    </AdminDialog>

    <AdminDialog v-model="flagDialog" :title="flagForm.id ? '编辑灰度开关' : '新增灰度开关'" width="480px">
      <el-form label-width="90px">
        <el-form-item label="标识">
          <el-input v-model="flagForm.flagKey" maxlength="64" placeholder="如 visit_family_confirm" />
        </el-form-item>
        <el-form-item label="名称">
          <el-input v-model="flagForm.name" maxlength="64" />
        </el-form-item>
        <el-form-item label="说明">
          <el-input v-model="flagForm.description" type="textarea" :rows="2" maxlength="200" />
        </el-form-item>
        <el-form-item label="灰度社区">
          <el-input v-model="flagForm.communities" placeholder="逗号分隔；留空表示全部社区" />
        </el-form-item>
        <el-form-item label="灰度比例">
          <el-input-number v-model="flagForm.rolloutPercent" :min="0" :max="100" :step="10" />
          <span class="muted" style="margin-left: 8px">%</span>
        </el-form-item>
        <el-form-item label="状态">
          <el-switch v-model="flagForm.enabled" :active-value="1" :inactive-value="0" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="flagDialog = false">取消</el-button>
        <el-button type="primary" @click="submitFlag">保存</el-button>
      </template>
    </AdminDialog>
  </section>
</template>

<style scoped>
.panel {
  padding: 20px 22px 22px;
  background: var(--glass-surface);
  border: 1px solid var(--glass-stroke);
  border-radius: 22px;
  box-shadow: var(--glass-shadow);
  backdrop-filter: blur(var(--glass-blur)) saturate(1.25);
  -webkit-backdrop-filter: blur(var(--glass-blur)) saturate(1.25);
}

.muted {
  color: var(--app-text-muted);
}

.section-title {
  margin: 22px 0 10px;
  font-size: 15px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: var(--app-text);
}

.effect-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 16px;
}

.is-clickable-table {
  --el-table-row-hover-bg-color: #eef6ff;
}

.is-clickable-table :deep(.el-table__row) {
  cursor: pointer;
}

.text-danger {
  color: #dc2626;
  font-weight: 600;
}

.price-editor {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 10px 0 4px;
}

.price-chip {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 10px;
  border-radius: 8px;
  border: 1px solid rgba(148, 163, 184, 0.25);
  font-size: 12px;
  color: var(--app-text-sub);
}

.price-chip b {
  color: var(--app-text);
}

.rule-test-result {
  display: flex;
  align-items: center;
  gap: 10px;
  min-height: 28px;
}

.rule-test-error {
  color: #dc2626;
  font-size: 12px;
}

.info-detail-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 12px;
}

.info-detail-row {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px 12px;
  background: rgba(219, 234, 254, 0.32);
  border: 1px solid rgba(148, 183, 209, 0.22);
  border-radius: 10px;
}

.info-detail-row span {
  font-size: 11.5px;
  color: #7c98ab;
}

.info-detail-row b {
  font-size: 13px;
  font-weight: 600;
  color: #163243;
}

.info-detail-note {
  margin: 0;
  padding: 10px 12px;
  font-size: 12px;
  line-height: 1.7;
  color: #5b7a8f;
  background: rgba(239, 246, 255, 0.6);
  border: 1px solid rgba(148, 183, 209, 0.22);
  border-radius: 10px;
}

.info-detail-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 8px;
}

@media (max-width: 560px) {
  .info-detail-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
