<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import echarts from '../utils/echarts'
import { getEffectReport, getInterventionEffect } from '../api/statistics'
import { getNurseStats } from '../api/elderNurse'
import { createRiskWorkOrder } from '../api/risk'

const router = useRouter()

const report = ref(null)
const intervention = ref({})
const nurseStats = ref({})
const loading = ref(false)
const monthlyRef = ref(null)
const compareRef = ref(null)
let monthlyChart = null
let compareChart = null

// 对比窗口：两个周期始终等长，窗口越短越贴近当下，越长样本越稳
const windowDays = ref(30)
const windowOptions = [
  { value: 7, label: '7 天' },
  { value: 14, label: '14 天' },
  { value: 30, label: '30 天' }
]

// KPI 下钻：点开说清这个数是怎么算出来的、能跳到哪张明细表
const kpiDrill = ref({ visible: false, item: null })

// 明细默认收起：首屏只放结论、四个数和一张图，其余等用户主动要
const showDetail = ref(false)

const current = computed(() => report.value?.period?.current || {})
const previous = computed(() => report.value?.period?.previous || {})
const delta = computed(() => report.value?.delta || {})
const rangeText = computed(() => {
  const period = report.value?.period
  if (!period) return ''
  return `本周期 ${period.currentRange} ／ 对比期 ${period.previousRange}`
})

const did = computed(() => report.value?.did || {})
const didArms = computed(() => did.value?.arms || {})
const didEstimate = computed(() => did.value?.did || {})
const didSamples = computed(() => (did.value?.samples || []).slice(0, 8))
const uplift = computed(() => report.value?.uplift || {})
const upliftItems = computed(() => uplift.value?.items || [])
const upliftCaveats = computed(() => uplift.value?.caveats || [])
const upliftSkipped = computed(() => uplift.value?.skipped || [])
const didCaveats = computed(() => did.value?.caveats || [])
const psm = computed(() => did.value?.psm || {})
// 把匹配前/后的平衡性拼成一张表：同一协变量左右对照，才看得出配对是否真的让两组变像
const psmBalanceRows = computed(() => {
  const before = psm.value.balanceBefore || []
  const after = psm.value.balanceAfter || []
  return before.map((item, index) => {
    const matched = after[index] || {}
    const beforeSmd = Number(item.smd ?? 0)
    const afterSmd = matched.smd == null ? null : Number(matched.smd)
    return {
      covariate: item.covariate,
      beforeTreated: item.treatedMean,
      beforeControl: item.controlMean,
      beforeSmd,
      afterTreated: matched.treatedMean,
      afterControl: matched.controlMean,
      afterSmd,
      improved: afterSmd != null && Math.abs(afterSmd) < Math.abs(beforeSmd)
    }
  })
})
const didRows = computed(() => {
  const arms = didArms.value
  return [
    { key: 'intervention', label: '干预组（确认转单）', ...(arms.intervention || {}) },
    { key: 'control', label: '对照组（同期忽略）', ...(arms.control || {}) }
  ]
})
const interventionSummary = computed(() => intervention.value?.summary || {})
const interventionRows = computed(() => (intervention.value?.samples || []).slice(0, 8))

const nurseTotal = computed(() => Number(nurseStats.value?.interactions) || 0)
const nurseIntents = computed(() => {
  const map = nurseStats.value?.byIntent || {}
  return Object.entries(map)
    .map(([key, value]) => ({ key, value }))
    .sort((a, b) => b.value - a.value)
    .slice(0, 6)
})
const nurseSatisfaction = computed(() =>
  nurseStats.value?.satisfactionAvg == null ? '—' : `${nurseStats.value.satisfactionAvg} / 3`
)

const kpis = computed(() => [
  {
    label: '用药依从率',
    // 两个周期里有一侧没有足够服药结果时后端返回 null：显示「—」，不显示 0%
    value: current.value.adherence == null ? '—' : current.value.adherence,
    suffix: current.value.adherence == null ? '' : '%',
    delta: delta.value.adherence ?? null,
    deltaSuffix: ' 个百分点',
    higherBetter: true,
    color: '#0d9488',
    hint:
      '分母取「应服剂次」与「已知结果剂次」中较大的那个，分子只算已确认服药的剂次。' +
      '没有确认也没有漏服记录的日子不会被当成按时服药，也不会被凑成 0%。两侧任一周期证据不足时显示「—」。',
    link: '/records',
    linkText: '查看用药记录'
  },
  {
    label: '漏服次数',
    value: current.value.missed ?? 0,
    suffix: ' 次',
    delta: delta.value.missed ?? 0,
    deltaSuffix: ' 次',
    higherBetter: false,
    color: '#dc2626',
    hint:
      '只统计已经标记为漏服的记录：语音记录状态 6（疑似漏服）与 7（严重漏服）。' +
      '「应服减已确认」属于待确认，不计入漏服——那是还没核对，不是已经确认没吃。',
    link: '/records',
    linkText: '查看漏服记录'
  },
  {
    label: '紧急呼救',
    value: current.value.sos ?? 0,
    suffix: ' 次',
    delta: delta.value.sos ?? 0,
    deltaSuffix: ' 次',
    higherBetter: false,
    color: '#ea580c',
    hint: '本期窗口内老人触发的紧急呼救次数。呼救本身不是坏事，能及时呼救说明设备可用、老人愿意用；关键看响应时长。',
    link: '/emergency',
    linkText: '查看呼救记录'
  },
  {
    label: '平均响应时长',
    value: current.value.avgResponseMinutes == null ? '—' : current.value.avgResponseMinutes,
    suffix: current.value.avgResponseMinutes == null ? '' : ' 分钟',
    delta: delta.value.avgResponseMinutes ?? null,
    deltaSuffix: ' 分钟',
    higherBetter: false,
    color: '#2563eb',
    hint: '只统计已处置的呼救：从呼救产生到第一次有人接单的时间均值。本期或上期没有已处置呼救时显示「—」。',
    link: '/emergency',
    linkText: '查看处置详情'
  }
])

/**
 * 首屏只回答两件事：「这期到底怎么样」和「现在先做哪一件」。
 * 判读是算出来的，不是写死的文案：语气（tone）与数值方向同源，
 * 避免出现「数字在跌、旁边文字说情况良好」这种自相矛盾。
 * 依从率为 null 就直说没证据——不能折算成 0% 再包装成一句结论。
 */
const verdict = computed(() => {
  const cur = current.value
  const change = delta.value.adherence
  const days = windowDays.value
  // 优先干预名单已按「预期提升」排过序，第一位就是今天最该联系的人
  const worst = upliftItems.value[0] || null

  if (cur.adherence == null) {
    return {
      tone: 'unknown',
      badge: '还看不出',
      title: `${days} 天里没攒出可信的依从率`,
      detail: '没有确认、也没有漏服记录的日子，既不算按时吃药，也不算漏服。先把确认补上，这一页才有数可看。',
      action: { text: '去补确认', run: () => router.push('/records') }
    }
  }

  let tone = 'flat'
  if (change != null && change <= -5) tone = 'bad'
  else if (change != null && change >= 5) tone = 'good'

  let detail
  if (change == null) {
    detail = '上一周期没有可比证据，这里只能看这一期的绝对值。'
  } else if (change <= -5) {
    detail = `比上一周期掉了 ${Math.abs(change)} 个百分点，共记录漏服 ${cur.missed ?? 0} 次。`
  } else if (change >= 5) {
    detail = `比上一周期提高 ${change} 个百分点，同期漏服 ${cur.missed ?? 0} 次。`
  } else {
    detail = `和上一周期基本持平（${change > 0 ? '+' : ''}${change} 个百分点），漏服 ${cur.missed ?? 0} 次。`
  }
  if (worst) {
    // 优先名单用的是它自己的短窗口（默认 14 天），跟顶部整周期不是一个分母，
    // 所以这里必须把窗口写出来，不能笼统说「这 N 天」
    const upliftDays = uplift.value.windowDays || 14
    detail += `最该先联系的是${worst.elderName}（名单按最近 ${upliftDays} 天口径）：依从率 ${worst.adherence}%，比目标低 ${worst.gap} 个百分点。`
  }

  return {
    tone,
    badge: tone === 'bad' ? '在往下掉' : tone === 'good' ? '在变好' : '基本没变',
    title: `近 ${days} 天依从率 ${cur.adherence}%`,
    detail,
    action: worst ? { text: `给${worst.elderName}转随访工单`, run: () => dispatch(worst) } : null
  }
})

/** 首屏四个数：第一个是主指标，其余三个都用来解释它，不再等宽并列 */
const sideKpis = computed(() => kpis.value.slice(1))

/** 从结论直接派单：二次确认后写工单，失败只说失败，不在前端假装成功 */
async function dispatch(item) {
  if (!item?.elderId) return
  try {
    await ElMessageBox.confirm(
      `给「${item.elderName}」生成随访工单？社区工作台会收到这条待办。`,
      '转随访工单',
      { type: 'info', confirmButtonText: '确认生成', cancelButtonText: '再想想' }
    )
  } catch {
    return
  }
  try {
    await createRiskWorkOrder(item.elderId)
    ElMessage.success(`已为「${item.elderName}」生成随访工单`)
  } catch (error) {
    ElMessage.error(error.friendlyMessage || error.message || '转工单失败')
  }
}

const rows = computed(() => [
  {
    name: '用药依从率',
    current: current.value.adherence == null ? '—' : `${current.value.adherence}%`,
    previous: previous.value.adherence == null ? '—' : `${previous.value.adherence}%`,
    delta: delta.value.adherence
  },
  { name: '漏服次数', current: `${current.value.missed ?? 0} 次`, previous: `${previous.value.missed ?? 0} 次`, delta: delta.value.missed },
  { name: '需关注记录', current: `${current.value.alert ?? 0} 条`, previous: `${previous.value.alert ?? 0} 条` },
  { name: '紧急呼救次数', current: `${current.value.sos ?? 0} 次`, previous: `${previous.value.sos ?? 0} 次`, delta: delta.value.sos },
  { name: '呼救处置率', current: fmtPct(current.value.interventionRate), previous: fmtPct(previous.value.interventionRate), delta: delta.value.interventionRate },
  { name: '平均响应时长', current: fmtMin(current.value.avgResponseMinutes), previous: fmtMin(previous.value.avgResponseMinutes), delta: delta.value.avgResponseMinutes },
  { name: '社区工单完成率', current: fmtPct(current.value.workOrderCompletionRate), previous: fmtPct(previous.value.workOrderCompletionRate), delta: delta.value.workOrderCompletionRate },
  { name: '工单数量', current: `${current.value.workOrders ?? 0} 单`, previous: `${previous.value.workOrders ?? 0} 单` }
])

// 后端对「没有样本」返回 null（键会整个消失），这里统一显示「—」而不是 0%
function fmtPct(value) {
  return value == null ? '—' : `${value}%`
}

function fmtMin(value) {
  return value == null ? '—' : `${value} 分钟`
}

function isImproved(item) {
  if (typeof item.delta !== 'number' || item.delta === 0) return null
  if (item.higherBetter) return item.delta > 0
  return item.delta < 0
}

function deltaText(item) {
  if (typeof item.delta !== 'number') return '—'
  if (item.delta === 0) return '持平'
  const sign = item.delta > 0 ? '+' : ''
  return `${sign}${item.delta}${item.deltaSuffix}`
}

async function load() {
  loading.value = true
  try {
    const [reportData, interventionData, nurseData] = await Promise.all([
      getEffectReport(windowDays.value),
      getInterventionEffect().catch(() => ({})),
      getNurseStats(30).catch(() => ({}))
    ])
    report.value = reportData
    intervention.value = interventionData || {}
    nurseStats.value = nurseData || {}
    await nextTick()
    renderCharts()
  } catch {
    // 拦截器已提示
  } finally {
    loading.value = false
  }
}

function switchWindow(value) {
  // v-model 已经把值改掉了，这里只负责重新取数，别再用相等判断提前返回
  windowDays.value = value
  load()
}

function openKpi(item) {
  kpiDrill.value = { visible: true, item }
}

/** 下钻面板里给出对比期的原始值，避免只看到"变化了多少"却不知道从哪变来的 */
function previousValueOf(label) {
  const prev = previous.value
  if (label === '用药依从率') return prev.adherence == null ? '—' : `${prev.adherence}%`
  if (label === '漏服次数') return `${prev.missed ?? 0} 次`
  if (label === '紧急呼救') return `${prev.sos ?? 0} 次`
  if (label === '平均响应时长') return prev.avgResponseMinutes == null ? '—' : `${prev.avgResponseMinutes} 分钟`
  return '—'
}

function gotoDrill() {
  const target = kpiDrill.value.item?.link
  if (target) router.push(target)
  kpiDrill.value.visible = false
}

function renderCharts() {
  const monthly = report.value?.monthly || []
  if (monthlyRef.value) {
    if (!monthlyChart) monthlyChart = echarts.init(monthlyRef.value)
    monthlyChart.setOption({
      grid: { left: 42, right: 42, top: 38, bottom: 28 },
      tooltip: { trigger: 'axis' },
      legend: { data: ['依从率', '漏服次数'], top: 0, textStyle: { fontSize: 11 } },
      xAxis: { type: 'category', data: monthly.map((item) => item.month) },
      yAxis: [
        { type: 'value', max: 100, name: '依从率 %', axisLabel: { formatter: '{value}%' }, splitLine: { lineStyle: { color: '#f1f5f9' } } },
        { type: 'value', name: '漏服', minInterval: 1, splitLine: { show: false } }
      ],
      series: [
        {
          name: '依从率',
          type: 'line',
          smooth: true,
          symbolSize: 7,
          data: monthly.map((item) => item.adherence),
          itemStyle: { color: '#0d9488' },
          areaStyle: { color: 'rgba(13,148,136,0.1)' }
        },
        {
          name: '漏服次数',
          type: 'bar',
          yAxisIndex: 1,
          barWidth: 16,
          data: monthly.map((item) => item.missed),
          itemStyle: { color: '#f59e0b', borderRadius: [4, 4, 0, 0] }
        }
      ]
    })
  }

  if (compareRef.value) {
    if (!compareChart) compareChart = echarts.init(compareRef.value)
    compareChart.setOption({
      grid: { left: 42, right: 16, top: 38, bottom: 28 },
      tooltip: { trigger: 'axis' },
      legend: { data: ['本周期', '上一周期'], top: 0, textStyle: { fontSize: 11 } },
      xAxis: {
        type: 'category',
        data: ['用药依从率', '呼救处置率', '工单完成率'],
        axisLabel: { fontSize: 11 }
      },
      yAxis: { type: 'value', max: 100, axisLabel: { formatter: '{value}%' }, splitLine: { lineStyle: { color: '#f1f5f9' } } },
      series: [
        {
          name: '本周期',
          type: 'bar',
          barWidth: 22,
          data: [current.value.adherence, current.value.interventionRate, current.value.workOrderCompletionRate],
          itemStyle: { color: '#0d9488', borderRadius: [4, 4, 0, 0] }
        },
        {
          name: '上一周期',
          type: 'bar',
          barWidth: 22,
          data: [previous.value.adherence, previous.value.interventionRate, previous.value.workOrderCompletionRate],
          itemStyle: { color: '#cbd5e1', borderRadius: [4, 4, 0, 0] }
        }
      ]
    })
  }
}

function exportCsv() {
  if (!report.value) {
    ElMessage.warning('暂无可导出的数据')
    return
  }
  const lines = [
    ['指标', '本周期', '上一周期'],
    ...rows.value.map((row) => [row.name, row.current, row.previous])
  ]
  const csv = lines.map((line) => line.map((cell) => `"${String(cell).replace(/"/g, '""')}"`).join(',')).join('\r\n')
  const blob = new Blob([`\ufeff${csv}`], { type: 'text/csv;charset=utf-8;' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = `灵犀守护效果评估_${new Date().toISOString().slice(0, 10)}.csv`
  link.click()
  URL.revokeObjectURL(url)
}

function handleResize() {
  monthlyChart?.resize()
  compareChart?.resize()
}

onMounted(() => {
  load()
  window.addEventListener('resize', handleResize)
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  if (monthlyChart) monthlyChart.dispose()
  if (compareChart) compareChart.dispose()
})
</script>

<template>
  <div class="effect page" v-loading="loading">
    <div class="page-header">
      <div>
        <h2>照护效果</h2>
        <p class="sub">{{ rangeText || '对比近 30 天与上一个 30 天，查看家人的用药依从、漏服与社区干预变化' }}</p>
      </div>
      <div class="head-actions">
        <el-segmented v-model="windowDays" :options="windowOptions" size="small" @change="switchWindow" />
        <el-button size="small" plain @click="load">刷新数据</el-button>
        <el-button size="small" type="primary" plain @click="exportCsv">导出 CSV</el-button>
      </div>
    </div>

    <!-- 第一层：一句话判读。结论放最近视线的位置，不让用户滚到页脚去找 -->
    <section class="verdict" :class="verdict.tone">
      <div class="verdict-text">
        <span class="verdict-badge">{{ verdict.badge }}</span>
        <h3>{{ verdict.title }}</h3>
        <p>{{ verdict.detail }}</p>
      </div>
      <div class="verdict-actions">
        <el-button v-if="verdict.action" size="small" type="primary" @click="verdict.action.run()">
          {{ verdict.action.text }}
        </el-button>
        <el-button size="small" plain @click="router.push('/records')">看用药记录</el-button>
      </div>
    </section>

    <!-- 第二层：四个数。第一个是主指标，其余三个解释它，不再等宽并列 -->
    <section class="kpi-grid">
      <div
        v-for="(item, index) in kpis"
        :key="item.label"
        class="kpi-card"
        :class="{ primary: index === 0 }"
        @click="openKpi(item)"
      >
        <div class="kpi-label">{{ item.label }}</div>
        <div class="kpi-value" :style="{ color: item.color }">
          {{ item.value }}<span class="kpi-suffix">{{ item.suffix }}</span>
        </div>
        <div
          class="kpi-delta"
          :class="{ good: isImproved(item) === true, bad: isImproved(item) === false }"
        >
          {{ deltaText(item) }}<template v-if="typeof item.delta === 'number'"> 较上一周期</template>
        </div>
        <div class="kpi-more">点开看这个数怎么来的 →</div>
      </div>
    </section>

    <!-- 第二层只留一张图：原来并排两张，右边那张的三根柱和上面四个卡说的是同一件事 -->
    <section class="panel trend-panel">
      <div class="panel-title">近 6 个月依从率与漏服次数</div>
      <div ref="monthlyRef" class="chart chart-tall"></div>
    </section>

    <!-- 第三层：明细全部折叠。默认收起，标题就带结论，不用点进去也知道里面是什么 -->
    <button class="more-bar" :class="{ open: showDetail }" @click="showDetail = !showDetail">
      <span class="more-main">{{ showDetail ? '收起详细分析' : '展开详细分析' }}</span>
      <span class="more-sub">
        干预工单 {{ interventionSummary.count || 0 }} 个 ·
        净效应 {{ didEstimate.available ? (didEstimate.absolute > 0 ? '+' : '') + didEstimate.absolute + ' 个百分点' : '样本不足' }} ·
        待联系 {{ upliftItems.length }} 人 · 数字健康助手 {{ nurseTotal }} 次对话 · 全指标 {{ rows.length }} 项
      </span>
      <span class="more-arrow">⌄</span>
    </button>

    <template v-if="showDetail">
    <section class="panel">
      <div class="panel-head">
        <div class="panel-title">
          社区干预前后对比（同一老人，干预点前后各 7 天）
          <el-tooltip
            content="这里的百分比只算单次工单前后各 7 天的小窗口，跟顶部整周期的依从率不是同一个分母，两者不能直接相减。"
            placement="top"
          >
            <span class="scope-tip">口径不同</span>
          </el-tooltip>
        </div>
        <div v-if="interventionSummary.count" class="intervene-summary">
          <span>可对比工单 <b>{{ interventionSummary.count }}</b> 个</span>
          <span>干预前均值 <b>{{ interventionSummary.avgBefore }}%</b></span>
          <span>干预后均值 <b class="good">{{ interventionSummary.avgAfter }}%</b></span>
          <span>
            平均变化
            <b :class="interventionSummary.avgDelta >= 0 ? 'good' : 'bad'">
              {{ interventionSummary.avgDelta > 0 ? '+' : '' }}{{ interventionSummary.avgDelta }} 个百分点
            </b>
          </span>
          <span>改善 {{ interventionSummary.improved }} ／ 持平 {{ interventionSummary.flat }} ／ 下降 {{ interventionSummary.worsened }}</span>
        </div>
      </div>
      <el-table :data="interventionRows" size="small" empty-text="暂无已完成工单">
        <el-table-column prop="elderName" label="老人" width="90" />
        <el-table-column prop="title" label="干预工单" min-width="170" show-overflow-tooltip />
        <el-table-column prop="finishTime" label="完成时间" width="140" />
        <el-table-column prop="beforeRate" label="干预前" width="90">
          <template #default="{ row }">{{ row.beforeRate }}%</template>
        </el-table-column>
        <el-table-column prop="afterRate" label="干预后" width="90">
          <template #default="{ row }">{{ row.afterRate }}%</template>
        </el-table-column>
        <el-table-column label="变化" width="100">
          <template #default="{ row }">
            <span :class="row.delta >= 0 ? 'good' : 'bad'">
              {{ row.delta > 0 ? '+' : '' }}{{ row.delta }} 个百分点
            </span>
          </template>
        </el-table-column>
      </el-table>
      <div class="generated">{{ intervention.message || '—' }}</div>
    </section>

    <section class="panel">
      <div class="panel-head">
        <div class="panel-title">双重差分：扣掉时间趋势后的净效应</div>
        <div v-if="did.available" class="intervene-summary">
          <span>前后各 <b>{{ did.windowDays || 7 }}</b> 天</span>
          <span>干预组 <b>{{ didArms.intervention?.elders || 0 }}</b> 位</span>
          <span>对照组 <b>{{ didArms.control?.elders || 0 }}</b> 位</span>
          <span v-if="didEstimate.available">
            净效应
            <b :class="didEstimate.absolute >= 0 ? 'good' : 'bad'">
              {{ didEstimate.absolute > 0 ? '+' : '' }}{{ didEstimate.absolute }} 个百分点
            </b>
          </span>
          <span v-if="didEstimate.available">
            95% 区间 {{ didEstimate.ciLower }} ~ {{ didEstimate.ciUpper }}
          </span>
          <el-tag v-if="didEstimate.available" size="small" :type="didEstimate.significant ? 'success' : 'info'">
            {{ didEstimate.significant ? '统计学显著' : '尚不显著' }}
          </el-tag>
        </div>
      </div>

      <template v-if="did.available">
        <el-table :data="didRows" size="small" empty-text="暂无对照数据">
          <el-table-column prop="label" label="组别" min-width="170" />
          <el-table-column prop="elders" label="老人数" width="90" />
          <el-table-column label="干预前依从率" width="130">
            <template #default="{ row }">{{ row.preRate == null ? '—' : row.preRate + '%' }}</template>
          </el-table-column>
          <el-table-column label="干预后依从率" width="130">
            <template #default="{ row }">{{ row.postRate == null ? '—' : row.postRate + '%' }}</template>
          </el-table-column>
          <el-table-column label="前后变化" width="120">
            <template #default="{ row }">
              <span v-if="row.delta == null">—</span>
              <span v-else :class="row.delta >= 0 ? 'good' : 'bad'">
                {{ row.delta > 0 ? '+' : '' }}{{ row.delta }} 个百分点
              </span>
            </template>
          </el-table-column>
        </el-table>

        <div class="did-note">
          <p v-if="didEstimate.interpretation" class="did-conclusion">{{ didEstimate.interpretation }}</p>
          <p class="generated">{{ did.method }}</p>
          <ul class="did-caveats">
            <li v-for="(line, index) in didCaveats" :key="index">{{ line }}</li>
          </ul>
        </div>

        <el-table v-if="didSamples.length" :data="didSamples" size="small" class="did-samples">
          <el-table-column prop="elderName" label="老人" width="90" />
          <el-table-column prop="anchorDate" label="干预日" width="110" />
          <el-table-column prop="arm" label="组别" width="110">
            <template #default="{ row }">
              {{ row.arm === 'intervention' ? '干预组' : '对照组' }}
            </template>
          </el-table-column>
          <el-table-column label="干预前" width="90">
            <template #default="{ row }">{{ row.preRate }}%</template>
          </el-table-column>
          <el-table-column label="干预后" width="90">
            <template #default="{ row }">{{ row.postRate }}%</template>
          </el-table-column>
          <el-table-column label="变化" width="110">
            <template #default="{ row }">
              <span :class="row.delta >= 0 ? 'good' : 'bad'">
                {{ row.delta > 0 ? '+' : '' }}{{ row.delta }} 个百分点
              </span>
            </template>
          </el-table-column>
        </el-table>
      </template>
      <div v-else class="generated">{{ did.note || '暂无已处置预警，暂无法做对照分析' }}</div>

      <div v-if="psm.method" class="psm-block">
        <div class="psm-head">
          <span class="psm-title">第二口径：倾向得分匹配（PSM）</span>
          <el-tag v-if="!psm.available" size="small" type="warning">样本不足</el-tag>
          <el-tag v-else-if="psm.significant" size="small" type="success">匹配后仍显著</el-tag>
          <el-tag v-else size="small" type="info">区间跨 0</el-tag>
          <span v-if="psm.available" class="generated">
            匹配 {{ psm.matchedPairs }} 对 · 卡钳 {{ psm.caliper }}
          </span>
          <span v-if="psm.caliperRelaxed" class="psm-warn">卡钳已放宽</span>
          <span v-if="psm.overfitRisk" class="psm-warn">样本偏少，可能过拟合</span>
        </div>
        <p v-if="psm.available && psm.interpretation" class="did-conclusion">{{ psm.interpretation }}</p>
        <el-table
          v-if="psm.available && psmBalanceRows.length"
          :data="psmBalanceRows"
          size="small"
          class="did-samples"
        >
          <el-table-column prop="covariate" label="协变量" width="130" />
          <el-table-column label="匹配前 SMD" width="110">
            <template #default="{ row }">{{ row.beforeSmd.toFixed(3) }}</template>
          </el-table-column>
          <el-table-column label="匹配后 SMD" width="110">
            <template #default="{ row }">
              <span v-if="row.afterSmd == null">—</span>
              <span v-else :class="row.improved ? 'good' : 'bad'">{{ row.afterSmd.toFixed(3) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="匹配后 干预组 / 对照组" min-width="180">
            <template #default="{ row }">
              <span v-if="row.afterTreated == null">—</span>
              <span v-else>{{ row.afterTreated }} / {{ row.afterControl }}</span>
            </template>
          </el-table-column>
        </el-table>
        <p v-if="psm.relationToDid" class="generated">{{ psm.relationToDid }}</p>
        <p v-if="psm.note" class="generated">{{ psm.note }}</p>
      </div>
    </section>

    <section class="panel">
      <div class="panel-head">
        <div class="panel-title">优先干预名单：今天先联系谁</div>
        <div v-if="uplift.available" class="intervene-summary">
          <span>近 <b>{{ uplift.windowDays || 14 }}</b> 天口径</span>
          <span>候选 <b>{{ uplift.candidateCount || 0 }}</b> 人</span>
          <span v-if="uplift.netEffect != null">
            净效应 <b class="good">+{{ uplift.netEffect }}</b> 个百分点
          </span>
          <el-tag size="small" :type="uplift.method === 'gap_only' ? 'info' : 'success'">
            {{ uplift.method === 'psm_att' ? '按匹配效应排序'
              : uplift.method === 'did_gap' ? '按效果估计排序' : '仅按缺口排序' }}
          </el-tag>
        </div>
      </div>

      <template v-if="upliftItems.length">
        <el-table :data="upliftItems" size="small">
          <el-table-column prop="rank" label="#" width="50" />
          <el-table-column prop="elderName" label="老人" width="90" />
          <el-table-column label="依从率" width="100">
            <template #default="{ row }">{{ row.adherence == null ? '—' : row.adherence + '%' }}</template>
          </el-table-column>
          <el-table-column label="差距" width="90">
            <template #default="{ row }">{{ row.gap }} 个百分点</template>
          </el-table-column>
          <el-table-column label="预期提升" width="110">
            <template #default="{ row }">
              <span v-if="row.expectedGain == null" class="muted">—</span>
              <span v-else class="good">+{{ row.expectedGain }} 个百分点</span>
            </template>
          </el-table-column>
          <el-table-column prop="riskScore" label="风险分" width="90" />
          <el-table-column prop="reason" label="为什么先找他" min-width="320" show-overflow-tooltip />
        </el-table>
        <div class="did-note">
          <p class="generated">{{ uplift.methodText }}</p>
          <ul class="did-caveats">
            <li v-for="(line, index) in upliftCaveats" :key="index">{{ line }}</li>
          </ul>
          <p v-if="upliftSkipped.length" class="generated">
            另有 {{ upliftSkipped.length }} 位老人因缺少可判定的服药结果未进入名单，需先补确认。
          </p>
        </div>
      </template>
      <div v-else class="generated">
        {{ uplift.note || '暂无可排序的老人，可能是没有启用的用药计划或缺少服药记录' }}
      </div>
    </section>

    <section class="panel">
      <div class="panel-head">
        <div class="panel-title">数字健康助手服务数据（近 30 天）</div>
        <div class="intervene-summary">
          <span>对话 <b>{{ nurseTotal }}</b> 次</span>
          <span>升级求助 <b class="bad">{{ nurseStats.escalated || 0 }}</b> 次</span>
          <span>满意度 <b class="good">{{ nurseSatisfaction }}</b>（{{ nurseStats.satisfactionCount || 0 }} 次评价）</span>
          <span>平均响应 <b>{{ nurseStats.avgLatencyMs || 0 }} ms</b></span>
          <span>延后 <b>{{ nurseStats.snoozed || 0 }}</b> ／ 跳过 <b>{{ nurseStats.skipped || 0 }}</b></span>
        </div>
      </div>
      <div v-if="nurseIntents.length" class="intent-tags">
        <span v-for="item in nurseIntents" :key="item.key" class="intent-tag">
          {{ item.key }} · {{ item.value }}
        </span>
      </div>
      <div class="generated">
        统计老人真实对话与操作；升级求助指数字健康助手识别到不适、摔倒或找家人后，已通知家属并视情况生成社区工单。
      </div>
    </section>

    <section class="panel">
      <div class="panel-title">全部指标对比（本周期 / 上一周期）</div>
      <el-table :data="rows" size="small" empty-text="暂无数据">
        <el-table-column prop="name" label="指标" min-width="160" />
        <el-table-column prop="current" label="本周期" width="150" />
        <el-table-column prop="previous" label="上一周期" width="150" />
      </el-table>
      <div class="generated">数据生成时间：{{ report?.generatedAt || '—' }}</div>
    </section>
    </template>

    <el-drawer v-model="kpiDrill.visible" :title="kpiDrill.item?.label || '指标口径'" size="400px">
      <div v-if="kpiDrill.item" class="drill-body">
        <div class="drill-hero">
          <span class="drill-value" :style="{ color: kpiDrill.item.color }">
            {{ kpiDrill.item.value }}<small>{{ kpiDrill.item.suffix }}</small>
          </span>
          <span
            class="drill-delta"
            :class="{ good: isImproved(kpiDrill.item) === true, bad: isImproved(kpiDrill.item) === false }"
          >
            {{ deltaText(kpiDrill.item) }} 较上一周期
          </span>
        </div>
        <div class="drill-range">
          本周期 {{ report?.period?.currentRange || '—' }}<br />
          对比期 {{ report?.period?.previousRange || '—' }}
        </div>
        <div class="drill-block">
          <h4>这个数怎么来的</h4>
          <p>{{ kpiDrill.item.hint }}</p>
        </div>
        <div class="drill-block">
          <h4>两个周期的原始值</h4>
          <p class="drill-raw">
            本周期 {{ kpiDrill.item.value }}{{ kpiDrill.item.suffix }} ／ 上一周期
            {{ previousValueOf(kpiDrill.item.label) }}
          </p>
        </div>
        <el-button type="primary" @click="gotoDrill">{{ kpiDrill.item.linkText }}</el-button>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
.effect {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.head-actions {
  display: flex;
  gap: 8px;
  align-items: center;
}

/* 首屏判读：整页最重要的一块。用左侧色条和底色表达语气，不靠大红大字喊 */
.verdict {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 20px;
  padding: 18px 20px 18px 22px;
  border: 1px solid var(--app-border);
  border-left: 4px solid #94a3b8;
  border-radius: var(--app-radius-lg);
  background: var(--app-surface);
  box-shadow: var(--app-shadow-sm);
}

.verdict.bad {
  border-left-color: #dc2626;
  background: linear-gradient(90deg, #fef2f2 0%, var(--app-surface) 46%);
}

.verdict.good {
  border-left-color: #0d9488;
  background: linear-gradient(90deg, #f0fdfa 0%, var(--app-surface) 46%);
}

.verdict.unknown {
  border-left-color: #f59e0b;
  background: linear-gradient(90deg, #fffbeb 0%, var(--app-surface) 46%);
}

.verdict-badge {
  display: inline-block;
  padding: 1px 9px;
  border-radius: 999px;
  font-size: 11px;
  line-height: 18px;
  color: #fff;
  background: #94a3b8;
}

.verdict.bad .verdict-badge {
  background: #dc2626;
}

.verdict.good .verdict-badge {
  background: #0d9488;
}

.verdict.unknown .verdict-badge {
  background: #f59e0b;
}

.verdict h3 {
  margin: 9px 0 0;
  font-size: 22px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: var(--app-text);
}

.verdict p {
  margin: 6px 0 0;
  max-width: 74ch;
  font-size: 13px;
  line-height: 1.75;
  color: #5b6670;
}

.verdict-actions {
  display: flex;
  flex-shrink: 0;
  gap: 8px;
  padding-top: 24px;
}

/* 折叠条：标题里直接写结论摘要，不点开也知道里面是什么 */
.more-bar {
  display: flex;
  align-items: baseline;
  gap: 12px;
  width: 100%;
  padding: 12px 16px;
  border: 1px dashed var(--app-border);
  border-radius: var(--app-radius-lg);
  background: #f8fafc;
  cursor: pointer;
  text-align: left;
  transition: border-color var(--app-transition), background var(--app-transition);
}

.more-bar:hover {
  border-color: #0d9488;
  background: #f0fdfa;
}

.more-main {
  flex-shrink: 0;
  font-size: 13px;
  font-weight: 600;
  color: #0d9488;
}

.more-sub {
  flex: 1;
  overflow: hidden;
  font-size: 12px;
  color: #8a9199;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.more-arrow {
  font-size: 14px;
  color: #8a9199;
  transition: transform var(--app-transition);
}

.more-bar.open .more-arrow {
  transform: rotate(180deg);
}

.scope-tip {
  margin-left: 6px;
  padding: 1px 6px;
  border-radius: 4px;
  font-size: 11px;
  font-weight: 400;
  color: #b45309;
  background: #fef3c7;
  cursor: help;
}

.kpi-grid {
  display: grid;
  grid-template-columns: 1.7fr 1fr 1fr 1fr;
  gap: 12px;
}

/* 主指标单独放大：四个卡等宽时，眼睛没有落点 */
.kpi-card.primary {
  border-color: #b6e3dd;
  background: linear-gradient(135deg, #f0fdfa 0%, var(--app-surface) 64%);
}

.kpi-card.primary .kpi-label {
  font-size: 13px;
  font-weight: 600;
  color: #0f766e;
}

.kpi-card.primary .kpi-value {
  font-size: 46px;
  letter-spacing: -0.02em;
}

.kpi-card.primary .kpi-more {
  opacity: 1;
}

.kpi-card {
  position: relative;
  overflow: hidden;
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-sm);
  padding: 16px 18px;
  cursor: pointer;
  transition: box-shadow var(--app-transition), transform var(--app-transition),
    border-color var(--app-transition);
}

.kpi-more {
  margin-top: 8px;
  font-size: 11px;
  color: #0d9488;
  opacity: 0;
  transform: translateY(2px);
  transition: opacity var(--app-transition), transform var(--app-transition);
}

.kpi-card:hover .kpi-more {
  opacity: 1;
  transform: translateY(0);
}

.drill-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.drill-hero {
  display: flex;
  align-items: baseline;
  gap: 12px;
}

.drill-value {
  font-size: 30px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.drill-value small {
  font-size: 13px;
  font-weight: 400;
  color: #8a9199;
  margin-left: 2px;
}

.drill-delta {
  font-size: 12px;
  color: #8a9199;
}

.drill-delta.good {
  color: #0d9488;
}

.drill-delta.bad {
  color: #dc2626;
}

.drill-range {
  font-size: 12px;
  line-height: 1.7;
  color: #8a9199;
  padding: 10px 12px;
  border-radius: 8px;
  background: rgba(15, 23, 42, 0.03);
}

.drill-block h4 {
  margin: 0 0 6px;
  font-size: 13px;
  font-weight: 500;
  color: #334155;
}

.drill-block p {
  margin: 0;
  font-size: 13px;
  line-height: 1.75;
  color: #475569;
}

.drill-raw {
  font-variant-numeric: tabular-nums;
}

.kpi-card::after {
  content: '';
  position: absolute;
  top: -40px;
  right: -40px;
  width: 110px;
  height: 110px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(13, 148, 136, 0.08), transparent 70%);
  pointer-events: none;
}

.kpi-card:hover {
  transform: translateY(-2px);
  border-color: var(--app-border-strong);
  box-shadow: var(--app-shadow-md);
}

.kpi-label {
  font-size: 12px;
  color: #8a9199;
}

.kpi-value {
  margin-top: 6px;
  font-size: 27px;
  font-weight: 700;
  line-height: 1.15;
}

.kpi-suffix {
  margin-left: 3px;
  font-size: 12px;
  font-weight: 400;
  color: #8a9199;
}

.kpi-delta {
  margin-top: 5px;
  font-size: 12px;
  color: #8a9199;
}

.kpi-delta.good {
  color: #0d9488;
}

.kpi-delta.bad {
  color: #dc2626;
}

.chart-grid,
.bottom-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 16px;
}

.panel {
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-sm);
  padding: 16px 18px;
  transition: box-shadow var(--app-transition), border-color var(--app-transition);
}

.panel:hover {
  border-color: var(--app-border-strong);
  box-shadow: var(--app-shadow-md);
}

.panel-title {
  font-size: 14px;
  font-weight: 600;
  color: #1e293b;
  margin-bottom: 8px;
}

.panel-head {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px 16px;
}

.panel-head .panel-title {
  margin-bottom: 0;
}

.intervene-summary {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 16px;
  font-size: 12px;
  color: #64748b;
}

.intervene-summary b {
  color: #1e293b;
  font-weight: 600;
}

.good {
  color: #0d9488;
}

.bad {
  color: #dc2626;
}

.intent-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 12px;
}

.intent-tag {
  padding: 5px 12px;
  font-size: 12px;
  color: #0f766e;
  background: #e6f4f2;
  border: 1px solid #b3e0db;
  border-radius: 999px;
}

.chart {
  height: 260px;
}

/* 主图独占一行，给它比原来并排时更大的高度 */
.chart-tall {
  height: 300px;
}

.highlights {
  list-style: none;
  margin: 5px 0 0;
  padding: 0;
}

.highlights li {
  display: flex;
  gap: 9px;
  padding: 8px 0;
  font-size: 13px;
  color: #334155;
  line-height: 1.55;
  border-bottom: 1px dashed #f1f5f9;
}

.bullet {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #0d9488;
  margin-top: 7px;
  flex-shrink: 0;
}

.did-note {
  margin-top: 12px;
}

.psm-block {
  margin-top: 16px;
  padding: 12px 14px;
  border-left: 3px solid #6366f1;
  background: #f8f9ff;
  border-radius: 6px;
}

.psm-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.psm-title {
  font-size: 13px;
  font-weight: 600;
  color: #4338ca;
}

.psm-warn {
  font-size: 11px;
  color: #b45309;
  background: #fff7ed;
  border-radius: 4px;
  padding: 1px 6px;
}

.psm-block .did-samples {
  background: #fff;
}

.did-conclusion {
  margin: 0 0 6px;
  font-size: 14px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.did-caveats {
  margin: 6px 0 0;
  padding-left: 18px;
  font-size: 12px;
  line-height: 1.7;
  color: var(--el-text-color-secondary);
}

.did-samples {
  margin-top: 10px;
}

.muted {
  color: var(--el-text-color-placeholder);
}

.generated {
  margin-top: 12px;
  font-size: 11px;
  color: #9aa5b1;
}

@media (max-width: 1100px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .chart-grid,
  .bottom-grid {
    grid-template-columns: 1fr;
  }
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
/* 首屏判读：保留左侧色条语义，底色换成浅色柔光 */
.verdict {
  padding: 20px 22px;
  border-left-width: 3px;
  border-radius: var(--app-radius-lg, 22px);
  box-shadow: var(--app-shadow-sm);
}
.verdict.bad {
  border-left-color: var(--app-danger, #d95563);
  background: linear-gradient(90deg, var(--app-danger-soft, #fbeef0), var(--app-surface, #fffdf8) 56%);
}
.verdict.good {
  border-left-color: var(--app-primary, #0f766e);
  background: linear-gradient(90deg, var(--app-primary-soft, #e9f4f1), var(--app-surface, #fffdf8) 56%);
}
.verdict.unknown {
  border-left-color: var(--app-accent, #d99a4e);
  background: linear-gradient(90deg, var(--app-accent-soft, #fbf2e4), var(--app-surface, #fffdf8) 56%);
}
.verdict-badge { font-weight: 600; color: var(--app-text-sub, #4d605b); background: rgba(16, 39, 36, 0.07); }
.verdict.bad .verdict-badge { color: #a63a47; background: var(--app-danger-soft, #fbeef0); }
.verdict.good .verdict-badge { color: var(--app-primary-dark, #0b5751); background: var(--app-primary-soft, #e9f4f1); }
.verdict.unknown .verdict-badge { color: #8a5a1e; background: var(--app-accent-soft, #fbf2e4); }
.verdict h3 { font-size: 20px; font-weight: 750; letter-spacing: -0.025em; }
.verdict p { font-size: 13px; line-height: 1.75; color: var(--app-text-sub, #4d605b); }

/* 折叠条：暖白底，主文字回到页面主色 */
.more-bar { padding: 13px 18px; background: var(--app-surface-2, #faf7ef); border-color: var(--app-border-strong); }
.more-bar:hover { border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28)); background: var(--app-surface, #fffdf8); }
.more-main { font-size: 13px; font-weight: 700; color: var(--page-accent, #0f766e); }
.more-sub { font-size: 12px; color: var(--app-text-muted, #8a9a94); }

/* KPI：标签在上、数字为主，仅主指标放大 */
.kpi-card { padding: 18px 20px; border-radius: 20px; }
.kpi-card.primary {
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  background: linear-gradient(135deg, var(--page-accent-soft, rgba(15, 118, 110, 0.1)), var(--app-surface, #fffdf8) 68%);
}
.kpi-label { font-size: 11.5px; letter-spacing: 0.01em; color: var(--app-text-muted, #8a9a94); }
.kpi-value {
  font-size: 32px;
  font-weight: 750;
  letter-spacing: -0.03em;
  font-variant-numeric: tabular-nums;
}
.kpi-card.primary .kpi-value { font-size: 36px; letter-spacing: -0.035em; }
.kpi-suffix { font-size: 12px; color: var(--app-text-muted, #8a9a94); }
.kpi-delta { font-size: 11.5px; color: var(--app-text-muted, #8a9a94); }
.kpi-delta.good { color: var(--app-primary, #0f766e); }
.kpi-delta.bad { color: var(--app-danger, #d95563); }
.kpi-more { font-size: 11px; color: var(--page-accent, #0f766e); }

/* 面板：大圆角 + 柔和阴影，hover 只加深描边 */
.panel { padding: 18px 20px; border-radius: var(--app-radius-lg, 22px); }
.panel:hover { border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28)); }
.panel-title { font-size: 15px; font-weight: 700; letter-spacing: -0.015em; color: var(--app-text, #102724); }
.trend-panel .chart {
  background: var(--app-surface-2, #faf7ef);
  border-radius: var(--app-radius-md, 14px);
  box-shadow: inset 0 0 0 1px var(--app-border);
}

/* 摘要与标签：统一 muted 文字与浅色胶囊 */
.intervene-summary { font-size: 11.5px; color: var(--app-text-muted, #8a9a94); }
.intervene-summary b { font-weight: 700; font-variant-numeric: tabular-nums; color: var(--app-text, #102724); }
.intent-tag {
  padding: 5px 12px;
  font-size: 11.5px;
  color: var(--app-primary-dark, #0b5751);
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
  border: 1px solid var(--page-accent-border, rgba(15, 118, 110, 0.28));
}

/* PSM 块：去掉靛蓝，回归主色 */
.psm-block { background: var(--app-surface-2, #faf7ef); border-left: 3px solid var(--page-accent, #0f766e); border-radius: var(--app-radius-md, 14px); }
.psm-title { color: var(--app-primary-dark, #0b5751); }
.generated { font-size: 11.5px; line-height: 1.7; color: var(--app-text-muted, #8a9a94); }
</style>
