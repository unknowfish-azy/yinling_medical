<template>
  <section class="review-page">
    <header class="review-head">
      <div>
        <h1>错题本与成长档案</h1>
        <p>
          错题从答题流水里回查，题干和解析按题目键现算；同一题只列一条，
          最近一次答对即标为「已改正」，不再混在待重练里。
        </p>
      </div>
      <div class="head-actions">
        <el-button @click="router.push('/kg')">返回图谱</el-button>
        <el-button type="primary" :disabled="!validMistakes.length" @click="startRedo">
          重练这些错题
        </el-button>
      </div>
    </header>

    <div v-if="loading" class="review-empty">正在加载错题与成长档案…</div>

    <template v-else>
      <!-- 成长档案：近 14 天题量 + 正确率，与画像同一份数据 -->
      <div class="growth-card">
        <div class="growth-head">
          <h2>成长档案</h2>
          <span v-if="summary.hasData" class="growth-meta">
            近 {{ windowDays }} 天答 {{ summary.answerCount }} 题 · 正确率 {{ Math.round((summary.accuracy || 0) * 100) }}%
            <em v-if="summary.weakestDimension">· 最弱：{{ summary.weakestDimension }}</em>
          </span>
          <span v-else class="growth-meta">{{ loadFailed ? '成长档案加载失败' : '还没有测评记录' }}</span>
        </div>
        <!-- 空数据时不要画一副空坐标轴：v-show 保留容器，曲线回来时不必重建实例 -->
        <p v-if="!growthPoints.length" class="growth-empty">
          {{ loadFailed ? '刷新页面可以再试一次' : '做完一轮测评后，这里会画出每天的答题数与答对数' }}
        </p>
        <div v-show="growthPoints.length" ref="chartRef" class="growth-chart"></div>
      </div>

      <!-- 错题列表 -->
      <div class="mistake-card">
        <div class="mistake-head">
          <h2>错题本 <em>{{ total }}</em></h2>
          <span class="mistake-note">
            {{ note }}
            <template v-if="resolvedCount || invalidCount">
              · 已改正 {{ resolvedCount }} 题<template v-if="invalidCount"> · 失效 {{ invalidCount }} 题</template>
            </template>
          </span>
        </div>

        <div v-if="loadFailed" class="mistake-empty">
          错题本加载失败，可能是网络或登录状态过期。
          <el-button type="primary" plain @click="load">重新加载</el-button>
        </div>
        <div v-else-if="!items.length" class="mistake-empty">
          还没有错题。做一轮测评后，答错的题会自动收进来。
          <el-button type="primary" plain @click="router.push('/kg/quiz')">去测评</el-button>
        </div>

        <div v-else class="mistake-list">
          <article
            v-for="(item, i) in visibleItems"
            :key="item.key + '-' + i"
            class="mistake-item"
            :class="{ invalid: !item.valid, resolved: item.resolved, expandable: item.valid && !item.resolved }"
            :tabindex="item.valid && !item.resolved ? 0 : undefined"
            :aria-expanded="item.valid && !item.resolved ? isExpanded(item, i) : undefined"
            @click="toggleExpand(item, i)"
            @keydown.enter.prevent="toggleExpand(item, i)"
            @keydown.space.prevent="toggleExpand(item, i)"
          >
            <div class="mistake-top">
              <el-tag size="small" effect="plain">{{ item.dimensionLabel || item.dimension }}</el-tag>
              <span class="mistake-drug">{{ item.drug }}</span>
              <el-tag v-if="item.resolved" size="small" type="success" effect="light">已改正</el-tag>
              <span class="mistake-count">答错 {{ item.wrongTimes || 1 }} 次</span>
              <span class="mistake-time">{{ formatTime(item.answeredAt) }}</span>
              <button
                v-if="item.valid && !item.resolved"
                type="button"
                class="mistake-toggle"
                :aria-expanded="isExpanded(item, i)"
                @click.stop="toggleExpand(item, i)"
                @keydown.stop
              >
                {{ isExpanded(item, i) ? '收起解析' : '展开解析' }}
              </button>
            </div>
            <template v-if="item.valid && !item.resolved">
              <p class="mistake-question">{{ item.question }}</p>
              <div v-show="isExpanded(item, i)" class="mistake-detail">
                <p class="mistake-answer">
                  你选：<b class="wrong">{{ item.choice }}</b>
                  <span class="sep">·</span>
                  正确：<b class="right">{{ item.answer }}</b>
                </p>
                <p class="mistake-explain">{{ item.explain }}</p>
                <div v-if="redoAnswers[item.key]" class="redo-state" @click.stop>
                  <el-tag size="small" type="success" effect="light">重练已作答</el-tag>
                  <span>{{ redoAnswers[item.key] }}</span>
                </div>
                <div v-else class="redo-options" @click.stop @keydown.stop>
                  <button v-for="option in item.options" :key="option" type="button"
                          class="redo-option" @click="chooseRedo(item, option)">
                    {{ option }}
                  </button>
                </div>
                <div class="mistake-actions" @click.stop @keydown.stop>
                  <el-button size="small" plain @click="goSimilarQuiz">去练同类题</el-button>
                </div>
              </div>
            </template>
            <div v-else-if="item.valid" class="resolved-line">
              最近一次已答对：{{ item.answer }}。这道题已从待重练里移除，掌握度按遗忘曲线保留。
            </div>
            <p v-else class="invalid-reason">{{ item.reason }}</p>
          </article>
        </div>

        <!-- 滚动到底部自动追加下一批；按钮作为键盘/无 IntersectionObserver 环境的兜底 -->
        <div v-if="hasMore" ref="sentinelRef" class="mistake-sentinel">
          <el-button plain @click="loadMoreMistakes">
            继续加载（已显示 {{ visibleItems.length }} / {{ items.length }} 条）
          </el-button>
        </div>
        <div v-else class="mistake-end">已加载全部 {{ items.length }} 条复核内容</div>

        <div v-if="hasRedo" class="redo-submit">
          <el-button type="primary" :loading="submitting" @click="submitRedo">提交重练 · 服务端判分</el-button>
          <el-button @click="clearRedo">清空重练作答</el-button>
        </div>
      </div>

      <!-- 重练结果 -->
      <div v-if="redoResult" class="redo-result">
        <h2>重练结果</h2>
        <p>本次答对 {{ redoResult.correct }}/{{ redoResult.total }} 题，正确率 {{ Math.round((redoResult.accuracy || 0) * 100) }}%</p>
        <p v-if="redoWrong.length" class="redo-wrong">
          还没答对：{{ redoWrong.join('、') }}。可以再点一次选项重练。
        </p>
        <p class="redo-tip">掌握度已按遗忘曲线更新，回到图谱可以看到颜色变化。</p>
      </div>
    </template>
  </section>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import echarts from '../utils/echarts'
import { getKnowledgeMistakes, submitQuizAnswers } from '../api/home'
import { getKnowledgePortrait } from '../api/kg'
import { useIncrementalList } from '../composables/useIncrementalList'

const router = useRouter()
const loading = ref(true)
const items = ref([])
const total = ref(0)
const note = ref('')
const resolvedCount = ref(0)
const invalidCount = ref(0)
const windowDays = ref(14)
const summary = ref({ hasData: false })
const growthPoints = ref([])
const loadFailed = ref(false)
const chartRef = ref(null)
const sentinelRef = ref(null)
const { visibleItems, hasMore, loadMore: loadMoreMistakes, reset: resetMistakes } =
  useIncrementalList(items, 8)
let listObserver = null
const redoAnswers = reactive({})
const submitting = ref(false)
const redoResult = ref(null)
// 默认展开：保持原来「一进来就能看到解析」的行为，点一下才收起
const expandedMap = reactive({})
let chart = null

function rowId(item, index) {
  return `${item.key}-${index}`
}

function isExpanded(item, index) {
  return expandedMap[rowId(item, index)] !== false
}

function toggleExpand(item, index) {
  if (!item.valid || item.resolved) return
  const id = rowId(item, index)
  expandedMap[id] = !isExpanded(item, index)
}

function goSimilarQuiz() {
  router.push('/kg/quiz')
}

/**
 * 观察列表底部的哨兵：进入视口就追加一页。
 * 追加后哨兵可能仍在视口内，重新 observe 一次可以继续加载，直到哨兵被推到视口外。
 */
function observeSentinel() {
  listObserver?.disconnect()
  listObserver = null
  if (!hasMore.value || !sentinelRef.value || typeof IntersectionObserver === 'undefined') return
  listObserver = new IntersectionObserver((entries) => {
    if (!entries.some((entry) => entry.isIntersecting)) return
    if (loadMoreMistakes()) {
      nextTick(observeSentinel)
    }
  }, { rootMargin: '200px 0px' })
  listObserver.observe(sentinelRef.value)
}

watch(hasMore, async (more) => {
  await nextTick()
  if (more) {
    observeSentinel()
  } else {
    listObserver?.disconnect()
    listObserver = null
  }
})

const validMistakes = computed(() => items.value.filter((item) => item.valid && !item.resolved))
const hasRedo = computed(() => validMistakes.value.some((item) => redoAnswers[item.key]))
// 重练后仍没答对的题：details 只有题目键，用人名/药名换一下才好读
const redoWrong = computed(() => {
  const details = redoResult.value?.details || []
  return details
    .filter((item) => item.valid === false || item.correct === false)
    .map((item) => items.value.find((row) => row.key === item.key)?.drug || item.key)
})

function formatTime(value) {
  if (!value) return ''
  // 后端返回 LocalDateTime 的 ISO 形式（2026-11-18T10:00:00），
  // 直接截 5~16 位会把 T 留在中间，显示成「11-18T10:00」
  const raw = String(value).replace('T', ' ')
  return raw.length > 16 ? raw.slice(5, 16) : raw
}

function renderChart(growth) {
  if (!growth.length || !chartRef.value) return
  if (!chart) chart = echarts.init(chartRef.value)
  chart.setOption({
    grid: { left: 42, right: 18, top: 24, bottom: 26 },
    tooltip: { trigger: 'axis' },
    legend: { data: ['答题数', '答对数'], top: 0, textStyle: { fontSize: 11 } },
    xAxis: {
      type: 'category',
      data: growth.map((point) => point.date),
      axisLabel: { fontSize: 10, color: '#94a3b8' }
    },
    yAxis: { type: 'value', minInterval: 1, axisLabel: { fontSize: 10, color: '#94a3b8' } },
    series: [
      {
        name: '答题数', type: 'bar', data: growth.map((point) => point.attempts),
        itemStyle: { color: '#99f6e4', borderRadius: [3, 3, 0, 0] }
      },
      {
        name: '答对数', type: 'line', smooth: true,
        data: growth.map((point) => point.correct),
        itemStyle: { color: '#0d9488' }
      }
    ]
  })
}

async function load() {
  loading.value = true
  loadFailed.value = false
  let growth = []
  let failed = false
  try {
    const [mistakes, portrait] = await Promise.all([
      getKnowledgeMistakes(),
      getKnowledgePortrait()
    ])
    items.value = mistakes.items || []
    total.value = mistakes.total || 0
    resolvedCount.value = mistakes.resolvedTotal || 0
    invalidCount.value = mistakes.invalidTotal || 0
    note.value = mistakes.note || ''
    summary.value = portrait.summary || { hasData: false }
    windowDays.value = portrait.window?.growthDays || 14
    growth = portrait.growth || []
  } catch (error) {
    failed = true
    loadFailed.value = true
    items.value = []
    total.value = 0
    resolvedCount.value = 0
    invalidCount.value = 0
    growth = []
    note.value = error?.friendlyMessage || error?.message || '加载失败，请稍后重试'
  } finally {
    loading.value = false
    resetMistakes()
  }
  growthPoints.value = growth
  // 图表容器在 v-else 分支里：必须等 loading=false 生效、DOM 切过去之后再初始化，
  // 放在 try 里等 nextTick 时 v-else 还没渲染，chartRef 仍是 null。
  if (failed) return
  await nextTick()
  renderChart(growth)
  if (chart) chart.resize()
  observeSentinel()
}

function startRedo() {
  Object.keys(redoAnswers).forEach((key) => delete redoAnswers[key])
  redoResult.value = null
  ElMessage.success('点每道题的选项作答，最后一次性提交')
}

function chooseRedo(item, option) {
  redoAnswers[item.key] = option
}

function clearRedo() {
  Object.keys(redoAnswers).forEach((key) => delete redoAnswers[key])
}

async function submitRedo() {
  const payload = validMistakes.value
    .filter((item) => redoAnswers[item.key])
    .map((item) => ({ questionKey: item.key, choice: redoAnswers[item.key] }))
  if (!payload.length) {
    ElMessage.warning('请先作答再提交')
    return
  }
  submitting.value = true
  try {
    const result = await submitQuizAnswers(payload)
    redoResult.value = result
    ElMessage.success(result.summary || '重练已判分')
    payload.forEach((item) => delete redoAnswers[item.questionKey])
    // 服务端按最近一次作答重新判定：答对的题会变成「已改正」，列表必须跟着刷新
    await load()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || error?.message || '重练提交失败')
  } finally {
    submitting.value = false
  }
}

function onResize() {
  chart?.resize()
}

onMounted(() => {
  load()
  window.addEventListener('resize', onResize)
})
onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
  listObserver?.disconnect()
  listObserver = null
  chart?.dispose()
  chart = null
})
</script>

<style scoped>
.review-page { padding: 20px 24px 40px; display: flex; flex-direction: column; gap: 16px; }
.review-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; }
.review-head h1 { margin: 0 0 6px; font-size: 22px; color: #0f172a; }
.review-head p { margin: 0; max-width: 720px; font-size: 13px; line-height: 1.7; color: #64748b; }
.head-actions { display: flex; gap: 8px; flex: none; }
.review-empty { padding: 48px; text-align: center; color: #94a3b8; font-size: 13px; background: #fff; border-radius: 16px; }
.growth-card, .mistake-card, .redo-result { background: #fff; border: 1px solid #e2e8f0; border-radius: 16px; padding: 18px 20px; }
.growth-head, .mistake-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 12px; }
.growth-head h2, .mistake-head h2, .redo-result h2 { margin: 0; font-size: 15px; color: #0f172a; }
.growth-meta, .mistake-note { font-size: 12px; color: #94a3b8; }
.growth-meta em { font-style: normal; color: #0d9488; }
.growth-chart { width: 100%; height: 220px; }
.growth-empty { margin: 4px 0 0; padding: 36px 0; text-align: center; font-size: 12.5px; color: #94a3b8; background: #f8fafc; border-radius: 12px; }
.redo-wrong { font-size: 12.5px !important; color: #b45309 !important; }
.mistake-head h2 em { font-style: normal; color: #dc2626; margin-left: 4px; }
.mistake-empty { display: flex; flex-direction: column; align-items: center; gap: 14px; padding: 36px; color: #94a3b8; font-size: 13px; }
.mistake-list { display: flex; flex-direction: column; gap: 12px; }
.mistake-item { border: 1px solid #eef2f6; border-radius: 12px; padding: 14px 16px; background: #fcfdfe; }
.mistake-item.invalid { opacity: 0.7; }
.mistake-top { display: flex; align-items: center; gap: 8px; margin-bottom: 8px; }
.mistake-drug { font-size: 13px; font-weight: 600; color: #0f172a; }
.mistake-time { margin-left: auto; font-size: 11px; color: #94a3b8; }
.mistake-count { font-size: 11px; color: #b45309; background: #fffbeb; border-radius: 999px; padding: 2px 8px; }
.mistake-item.resolved { background: #f8fcfb; border-color: #d7f2eb; }
.mistake-item.resolved .mistake-count { color: #0f766e; background: #f0fdfa; }
.resolved-line { margin: 8px 0 0; font-size: 12px; line-height: 1.6; color: #0f766e; }
.mistake-question { margin: 0 0 8px; font-size: 14px; color: #0f172a; line-height: 1.6; }
.mistake-answer { margin: 0 0 6px; font-size: 12.5px; color: #475569; }
.mistake-answer b.wrong { color: #dc2626; }
.mistake-answer b.right { color: #0d9488; }
.mistake-answer .sep { margin: 0 8px; color: #cbd5e1; }
.mistake-explain { margin: 0; font-size: 12px; line-height: 1.6; color: #64748b; }
.invalid-reason { margin: 0; font-size: 12px; color: #94a3b8; }
.redo-options { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 10px; }
.redo-option { border: 1px solid #e2e8f0; background: #fff; border-radius: 8px; padding: 5px 12px; font-size: 12px; color: #334155; cursor: pointer; }
.redo-option:hover { border-color: #0d9488; color: #0d9488; }
.redo-state { display: flex; align-items: center; gap: 8px; margin-top: 10px; font-size: 12px; color: #0f766e; }
.redo-submit { display: flex; gap: 10px; margin-top: 16px; }
.mistake-sentinel { display: flex; justify-content: center; padding: 16px 0 4px; }
.mistake-end { padding: 16px 0 4px; text-align: center; font-size: 12px; color: var(--app-text-muted, #8a9a94); }
.redo-result p { font-size: 13px; color: #475569; }
.redo-tip { font-size: 12px !important; color: #94a3b8 !important; }
@media (max-width: 980px) { .review-head { flex-direction: column; } }

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
.review-head h1 {
  font-size: 25px;
  font-weight: 750;
  letter-spacing: -0.03em;
  color: var(--app-text, #102724);
}
.review-head p { color: var(--app-text-sub, #4d605b); }

.review-empty {
  padding: 40px 24px;
  color: var(--app-text-muted, #8a9a94);
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-lg, 22px);
  box-shadow: var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04));
}

.growth-card,
.mistake-card,
.redo-result {
  padding: 20px 22px;
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-lg, 22px);
  box-shadow: var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04));
}
.growth-head,
.mistake-head {
  padding-bottom: 12px;
  margin-bottom: 14px;
  border-bottom: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
}
.growth-head h2,
.mistake-head h2,
.redo-result h2 { font-size: 16px; font-weight: 700; letter-spacing: -0.02em; color: var(--app-text, #102724); }
.growth-meta,
.mistake-note { font-size: 11.5px; color: var(--app-text-muted, #8a9a94); }
.growth-meta em { color: var(--app-primary, #0f766e); }
.growth-empty {
  background: var(--app-surface-2, #faf7ef);
  border: 1px dashed var(--app-border-strong, rgba(16, 39, 36, 0.16));
  border-radius: var(--app-radius-md, 14px);
  color: var(--app-text-muted, #8a9a94);
}

.mistake-item {
  padding: 14px 16px;
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-md, 14px);
}
.mistake-item.resolved {
  background: var(--app-primary-soft, #e9f4f1);
  border-color: rgba(15, 118, 110, 0.18);
}
.mistake-drug { font-weight: 700; color: var(--app-text, #102724); }
.mistake-count {
  background: var(--app-accent-soft, #fbf2e4);
  border: 1px solid rgba(217, 154, 78, 0.24);
  color: #8a5a1e;
}
.mistake-item.resolved .mistake-count {
  background: rgba(255, 253, 248, 0.7);
  border-color: rgba(15, 118, 110, 0.2);
  color: var(--app-primary, #0f766e);
}
.mistake-question { font-size: 15px; font-weight: 600; letter-spacing: -0.015em; color: var(--app-text, #102724); }
.mistake-answer b.wrong { color: var(--app-danger, #d95563); }
.mistake-answer b.right { color: var(--app-primary, #0f766e); }
.mistake-explain { color: var(--app-text-sub, #4d605b); }
.mistake-head h2 em { color: var(--app-danger, #d95563); }
.resolved-line { color: var(--app-primary, #0f766e); }

.redo-option {
  padding: 7px 14px;
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border-strong, rgba(16, 39, 36, 0.16));
  border-radius: 999px;
  color: var(--app-text-sub, #4d605b);
}
.redo-option:hover {
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  color: var(--app-primary, #0f766e);
}
.redo-state { color: var(--app-primary, #0f766e); }

/* 错题项展开 / 收起解析 */
.mistake-top {
  flex-wrap: wrap;
  row-gap: 6px;
}
.mistake-item.expandable {
  cursor: pointer;
  transition: border-color 0.15s, box-shadow 0.15s;
}
.mistake-item.expandable:hover {
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
}
.mistake-item.expandable:focus-visible {
  outline: 2px solid var(--page-accent-border, rgba(15, 118, 110, 0.28));
  outline-offset: 1px;
}
.mistake-toggle {
  flex: none;
  border: 1px solid var(--app-border-strong, rgba(16, 39, 36, 0.16));
  background: var(--app-surface, #fffdf8);
  border-radius: 999px;
  padding: 2px 9px;
  font-size: 11px;
  color: var(--app-text-muted, #8a9a94);
  cursor: pointer;
  transition: border-color 0.15s, color 0.15s, background 0.15s;
}
.mistake-toggle:hover {
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
  color: var(--app-primary, #0f766e);
}
.mistake-toggle:focus-visible {
  outline: 2px solid var(--page-accent-border, rgba(15, 118, 110, 0.28));
  outline-offset: 1px;
}
.mistake-actions {
  display: flex;
  justify-content: flex-end;
  margin-top: 10px;
}

</style>
