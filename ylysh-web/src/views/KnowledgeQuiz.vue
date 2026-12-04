<template>
  <section class="quiz-page">
    <!-- 顶部信息区：题库规模、待重练错题、最弱维度都直接给出来 -->
    <header class="hero">
      <div class="hero-main">
        <span class="hero-badge">
          <el-icon><Reading /></el-icon>
          用药知识测评
        </span>
        <h1>把「知道要吃」变成「知道怎么吃对」</h1>
        <p>
          题目从药品主数据与相互作用规则现场生成，标准答案不下发；练习模式选完即判，
          考试模式交卷统一判分，两种模式都会按遗忘曲线更新掌握度。
        </p>
        <div class="hero-chips">
          <span class="hero-chip">
            <b>{{ metaReady ? meta.totalAvailable : '—' }}</b> 道题可出
          </span>
          <span class="hero-chip">
            <b>{{ metaReady ? meta.mistakesPending : '—' }}</b> 道错题待重练
          </span>
          <span v-if="meta.weakestLabel" class="hero-chip weak">
            最弱维度 <b>{{ meta.weakestLabel }}</b>
          </span>
        </div>
      </div>
      <div class="hero-actions">
        <el-button @click="goGraph">
          <el-icon><Share /></el-icon>
          返回图谱
        </el-button>
        <el-button @click="goReview">
          <el-icon><Notebook /></el-icon>
          错题本
        </el-button>
      </div>
    </header>

    <!-- 设置：模式 / 题量 / 范围 -->
    <div v-if="phase === 'setup'" class="setup">
      <div class="setup-panel">
        <section class="setup-block">
          <div class="block-head">
            <span class="block-no">01</span>
            <div>
              <h2>选择测评模式</h2>
              <p>想先学会选练习，想摸底选考试。</p>
            </div>
          </div>
          <div class="mode-list">
            <button
              v-for="item in MODES"
              :key="item.value"
              type="button"
              class="mode-item"
              :class="{ active: config.mode === item.value }"
              :style="{ '--accent': item.accent, '--soft': item.soft }"
              @click="config.mode = item.value"
            >
              <span class="mode-icon">
                <el-icon><component :is="item.icon" /></el-icon>
              </span>
              <span class="mode-body">
                <strong>
                  {{ item.title }}
                  <em v-if="item.tag">{{ item.tag }}</em>
                </strong>
                <small>{{ item.desc }}</small>
              </span>
              <el-icon class="mode-check"><CircleCheck /></el-icon>
            </button>
          </div>
        </section>

        <section class="setup-block">
          <div class="block-head">
            <span class="block-no">02</span>
            <div>
              <h2>选择题量</h2>
              <p>题量越大覆盖的药越多，建议 8 题起步。</p>
            </div>
          </div>
          <div class="size-row">
            <button
              v-for="size in SIZES"
              :key="size"
              type="button"
              class="size-chip"
              :class="{ active: config.size === size }"
              @click="config.size = size"
            >
              <b>{{ size }}</b>
              <span>题</span>
              <small>约 {{ Math.ceil(size * 0.75) }} 分钟</small>
            </button>
          </div>

          <div class="block-head mt">
            <span class="block-no">03</span>
            <div>
              <h2>选择范围</h2>
              <p>四个维度混合出题，或只练最薄弱的一类。</p>
            </div>
          </div>
          <div class="range-row">
            <button
              type="button"
              class="range-chip"
              :class="{ active: config.dimension === '' }"
              @click="config.dimension = ''"
            >
              全部维度
            </button>
            <button
              v-if="meta.weakestDimension"
              type="button"
              class="range-chip weak"
              :class="{ active: config.dimension === meta.weakestDimension }"
              @click="config.dimension = meta.weakestDimension"
            >
              只练薄弱 · {{ meta.weakestLabel }}
            </button>
            <button
              v-for="item in dimensionChips"
              :key="item.dimension"
              type="button"
              class="range-chip"
              :class="{ active: config.dimension === item.dimension }"
              :disabled="!meta.failed && item.available === 0"
              @click="config.dimension = item.dimension"
            >
              <i class="range-dot" :style="{ background: item.color }"></i>
              {{ item.label }}
              <small>{{ meta.failed ? '—' : item.available }}</small>
            </button>
          </div>
        </section>
      </div>

      <div class="start-panel">
        <div class="start-copy">
          <strong>{{ config.mode === 'practice' ? '边答边学，错了立刻看依据' : '先答完，再统一看结果' }}</strong>
          <span>
            共 {{ config.size }} 题 · {{ config.dimension ? dimensionLabel(config.dimension) : '四个维度混合' }}
            · {{ config.mode === 'practice' ? '即时判分' : '交卷判分' }}
          </span>
        </div>
        <div class="start-actions">
          <el-button
            size="large"
            type="primary"
            :loading="loading"
            :disabled="!canStart"
            @click="startNew"
          >
            <el-icon><Aim /></el-icon>
            开始测评
          </el-button>
          <el-button
            v-if="meta.mistakesPending > 0"
            size="large"
            plain
            :loading="loading"
            @click="startMistakes"
          >
            <el-icon><RefreshRight /></el-icon>
            错题重练 · {{ meta.mistakesPending }}
          </el-button>
        </div>
      </div>

      <div v-if="meta.failed" class="setup-alert">
        测评配置加载失败，仍可直接开始（默认 8 题混合）。刷新页面可重试。
      </div>
    </div>

    <!-- 答题 -->
    <div v-else-if="phase === 'answering' && questions.length" class="quiz-shell">
      <div class="quiz-main">
        <div class="quiz-toolbar">
          <div class="toolbar-left">
            <span class="progress-text">
              第 <b>{{ index + 1 }}</b> / {{ questions.length }} 题
            </span>
            <span class="mode-pill" :class="mode">{{ isPractice ? '练习模式' : '考试模式' }}</span>
          </div>
          <div class="toolbar-right">
            <span class="timer">
              <el-icon><Timer /></el-icon>
              {{ elapsedText }}
            </span>
            <el-button text @click="exitToSetup">
              <el-icon><Back /></el-icon>
              退出
            </el-button>
          </div>
        </div>

        <div class="progress-track">
          <span :style="{ width: progressPercent + '%' }"></span>
        </div>

        <div class="dot-row">
          <button
            v-for="(item, i) in questions"
            :key="item.key"
            type="button"
            class="dot"
            :class="dotClass(i)"
            :title="`第 ${i + 1} 题`"
            @click="goto(i)"
          >
            {{ i + 1 }}
          </button>
        </div>

        <Transition name="qcard" mode="out-in">
          <article :key="current.key" class="question-card">
            <div class="question-top">
              <span class="dimension-tag" :style="dimensionStyle(current.dimension)">
                <el-icon><component :is="dimensionIcon(current.dimension)" /></el-icon>
                {{ current.dimensionLabel }}
              </span>
              <span class="drug-name">{{ current.drug }}</span>
              <span class="question-no">Q{{ index + 1 }}</span>
            </div>

            <h2 class="question-text">{{ current.question }}</h2>

            <div class="options">
              <button
                v-for="(option, i) in current.options"
                :key="option"
                type="button"
                class="option"
                :class="optionClass(option)"
                :disabled="isPractice && !!currentFeedback"
                @click="choose(option)"
              >
                <span class="option-letter">{{ LETTERS[i] }}</span>
                <span class="option-text">{{ option }}</span>
                <span v-if="showMark(option)" class="option-mark">
                  <el-icon>
                    <Check v-if="isCorrectOption(option)" />
                    <Close v-else />
                  </el-icon>
                </span>
              </button>
            </div>

            <Transition name="fade">
              <div
                v-if="isPractice && currentFeedback"
                class="feedback"
                :class="currentFeedback.valid ? (currentFeedback.correct ? 'ok' : 'bad') : 'invalid'"
              >
                <div class="feedback-head">
                  <el-icon class="feedback-icon">
                    <CircleCheck v-if="currentFeedback.valid && currentFeedback.correct" />
                    <CircleClose v-else-if="currentFeedback.valid" />
                    <Warning v-else />
                  </el-icon>
                  <strong>
                    {{
                      currentFeedback.valid
                        ? currentFeedback.correct
                          ? '答对了'
                          : '这道答错了'
                        : '题目已失效'
                    }}
                  </strong>
                  <span v-if="currentFeedback.valid && currentFeedback.answer">
                    正确答案：{{ currentFeedback.answer }}
                  </span>
                </div>
                <p>{{ currentFeedback.explain }}</p>
              </div>
            </Transition>
          </article>
        </Transition>

        <p class="shortcut-tip">
          <span class="kbd">1</span>~<span class="kbd">4</span> 或
          <span class="kbd">A</span>~<span class="kbd">D</span> 选答案 ·
          <span class="kbd">Enter</span> 下一题 / 提交 ·
          <span class="kbd">←</span><span class="kbd">→</span> 切题
        </p>

        <div class="nav-row">
          <el-button :disabled="index === 0" @click="prev">
            <el-icon><Back /></el-icon>
            上一题
          </el-button>
          <span class="kbd-hint">A~D 选择 · ← → 切题</span>
          <div class="nav-right">
            <el-button
              v-if="isPractice && currentFeedback && index < questions.length - 1"
              type="primary"
              @click="next"
            >
              下一题
              <el-icon><ArrowRight /></el-icon>
            </el-button>
            <el-button
              v-else-if="!isPractice && index < questions.length - 1"
              type="primary"
              @click="next"
            >
              下一题
              <el-icon><ArrowRight /></el-icon>
            </el-button>
            <el-button
              v-else-if="isPractice && !currentFeedback && index < questions.length - 1"
              text
              @click="next"
            >
              跳过
            </el-button>
            <el-button
              v-if="index === questions.length - 1"
              type="primary"
              :loading="submitting"
              @click="submit"
            >
              {{ isPractice ? '完成本轮' : '交卷判分' }}
            </el-button>
          </div>
        </div>
      </div>

      <aside class="sheet">
        <div class="sheet-head">
          <h3>答题卡</h3>
          <span>{{ answeredCount }}/{{ questions.length }}</span>
        </div>
        <div class="sheet-grid">
          <button
            v-for="(item, i) in questions"
            :key="item.key"
            type="button"
            class="sheet-cell"
            :class="sheetClass(i)"
            @click="goto(i)"
          >
            {{ i + 1 }}
          </button>
        </div>
        <ul class="sheet-legend">
          <li><i class="lg current"></i>当前</li>
          <li><i class="lg done"></i>{{ isPractice ? '已判分' : '已答' }}</li>
          <template v-if="isPractice">
            <li><i class="lg ok"></i>答对</li>
            <li><i class="lg bad"></i>答错</li>
          </template>
          <li><i class="lg todo"></i>未答</li>
        </ul>
        <p class="sheet-tip">
          {{
            isPractice
              ? '练习模式选完立即判分，答案锁定；错了正好先看解析再下一题。'
              : '考试模式可以先改答案，交卷后统一判分。'
          }}
        </p>
        <el-button
          class="sheet-submit"
          type="primary"
          plain
          :disabled="!answeredCount"
          :loading="submitting"
          @click="submit"
        >
          {{ isPractice ? `完成本轮 · 已答 ${answeredCount} 题` : `提交已答 ${answeredCount} 题` }}
        </el-button>
      </aside>
    </div>

    <!-- 结果 -->
    <div v-else-if="phase === 'result'" class="result">
      <div class="result-hero">
        <div class="score-ring" :style="{ '--ring-color': resultTone }">
          <svg viewBox="0 0 120 120">
            <circle class="ring-bg" cx="60" cy="60" r="52" />
            <circle
              class="ring-fg"
              cx="60"
              cy="60"
              r="52"
              :style="{ strokeDasharray: `${ringValue} 327` }"
            />
          </svg>
          <div class="ring-text">
            <strong>{{ result.correct }}</strong>
            <span>/ {{ result.total }}</span>
          </div>
        </div>
        <div class="result-copy">
          <span class="result-eyebrow">
            {{ result.mode === 'practice' ? '练习模式 · 已即时判分' : '考试模式 · 已交卷' }}
          </span>
          <h2>{{ resultTitle }}</h2>
          <p>{{ result.summary }}</p>
          <div class="result-actions">
            <el-button type="primary" @click="restart">
              <el-icon><RefreshRight /></el-icon>
              再来一轮
            </el-button>
            <el-button v-if="wrongCount" plain type="warning" @click="startWrongRetry">
              <el-icon><Aim /></el-icon>
              重练错题 · {{ wrongCount }}
            </el-button>
            <el-button text @click="backToSetup">调整设置</el-button>
            <el-button text @click="goGraph">返回图谱</el-button>
          </div>
        </div>
      </div>

      <div class="stat-grid">
        <div class="stat-card">
          <span>正确率</span>
          <strong>{{ percent(result.accuracy) }}</strong>
          <small>答对 {{ result.correct }}/{{ result.total }} 题</small>
        </div>
        <div class="stat-card">
          <span>本轮用时</span>
          <strong>{{ formatDuration(result.durationMs) }}</strong>
          <small>{{ avgText }}</small>
        </div>
        <div class="stat-card">
          <span>更新掌握度</span>
          <strong>{{ updatedDrugCount }}</strong>
          <small>味药已按遗忘曲线更新</small>
        </div>
        <div class="stat-card">
          <span>未作答</span>
          <strong>{{ unansweredCount }}</strong>
          <small>{{ unansweredCount ? '未计入正确率' : '本轮全部完成' }}</small>
        </div>
      </div>

      <div class="result-grid">
        <section class="panel dimension-panel">
          <div class="panel-head">
            <h3>维度表现</h3>
            <span>看清该补哪一块</span>
          </div>
          <div v-if="!resultDimensionRows.length" class="panel-empty">本轮没有可统计的作答。</div>
          <template v-else>
            <div v-for="row in resultDimensionRows" :key="row.dimension" class="dim-row">
              <div class="dim-row-head">
                <span class="dim-name">
                  <i class="range-dot" :style="{ background: row.color }"></i>
                  {{ row.label }}
                </span>
                <span class="dim-score" :style="{ color: row.color }">
                  {{ row.correct }}/{{ row.total }}
                </span>
              </div>
              <div class="dim-track">
                <span :style="{ width: row.percent + '%', background: row.color }"></span>
              </div>
            </div>
          </template>
        </section>

        <section class="panel review-panel">
          <div class="panel-head review-head">
            <h3>逐题复盘</h3>
            <div class="review-tabs">
              <button
                type="button"
                :class="{ active: reviewFilter === 'all' }"
                @click="reviewFilter = 'all'"
              >
                全部 {{ reviewTotalCount }}
              </button>
              <button
                type="button"
                :class="{ active: reviewFilter === 'wrong' }"
                @click="reviewFilter = 'wrong'"
              >
                错题 {{ wrongReviewCount }}
              </button>
              <button
                type="button"
                :class="{ active: reviewFilter === 'unanswered' }"
                @click="reviewFilter = 'unanswered'"
              >
                未答 {{ unansweredCount }}
              </button>
            </div>
          </div>

          <div v-if="!reviewItems.length" class="panel-empty">
            {{ reviewFilter === 'wrong' ? '本轮没有错题，保持这个状态。' : '这里暂时没有题目。' }}
          </div>
          <div v-else class="review-list">
            <article
              v-for="item in reviewItems"
              :key="item.key"
              class="review-item"
              :class="`s-${item.status}`"
            >
              <div class="review-top">
                <span class="dimension-tag small" :style="dimensionStyle(item.dimension)">
                  <el-icon><component :is="dimensionIcon(item.dimension)" /></el-icon>
                  {{ item.dimensionLabel || item.dimension }}
                </span>
                <span class="review-drug">{{ item.drug || item.key }}</span>
                <span class="review-status">
                  <template v-if="item.status === 'correct'">答对</template>
                  <template v-else-if="item.status === 'wrong'">答错</template>
                  <template v-else-if="item.status === 'unanswered'">未作答</template>
                  <template v-else>已失效</template>
                </span>
              </div>
              <p class="review-question">{{ item.question || item.key }}</p>
              <p v-if="item.status === 'wrong'" class="review-answer">
                你选 <b class="bad">{{ item.choice }}</b>
                <span class="sep">·</span>
                正确 <b class="ok">{{ item.answer }}</b>
              </p>
              <p v-else-if="item.status === 'correct'" class="review-answer">
                你选 <b class="ok">{{ item.choice }}</b>
              </p>
              <p v-else-if="item.status === 'unanswered'" class="review-answer muted">
                未作答<template v-if="item.options?.length"> · 选项：{{ item.options.join(' / ') }}</template>
              </p>
              <p v-else class="review-answer muted">{{ item.reason || '题目已失效（药品数据变更）' }}</p>
              <p v-if="item.explain && item.status !== 'unanswered'" class="review-explain">
                {{ item.explain }}
              </p>
            </article>
          </div>
        </section>
      </div>
    </div>

    <!-- 加载 / 空态 -->
    <section v-else class="empty-state">
      <el-icon class="empty-icon"><Warning /></el-icon>
      <h2>暂时没有可出的题</h2>
      <p>{{ loading ? '正在出题…' : note || '请先确认药品主数据已补齐给药时机、类别或特殊人群提示。' }}</p>
      <div class="empty-actions">
        <el-button type="primary" :loading="loading" @click="startNew">重新获取</el-button>
        <el-button @click="phase = 'setup'">返回设置</el-button>
      </div>
    </section>
  </section>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  Aim,
  ArrowRight,
  Back,
  Check,
  CircleCheck,
  CircleClose,
  Clock,
  Close,
  DocumentChecked,
  Histogram,
  Lightning,
  Notebook,
  Opportunity,
  Reading,
  RefreshRight,
  Share,
  Timer,
  Warning
} from '@element-plus/icons-vue'
import { getKnowledgeMistakes } from '../api/home'
import { getKnowledgeQuiz, getKnowledgeQuizMeta, submitKnowledgeQuiz } from '../api/kg'
import { clearQuizSession, loadQuizSession, saveQuizSession } from '../utils/quizSession'

const router = useRouter()

const LETTERS = ['A', 'B', 'C', 'D']
const SIZES = [6, 8, 12]
const MODES = [
  {
    value: 'practice',
    title: '练习模式',
    tag: '推荐',
    desc: '选完立刻判定，附说明书依据；适合先把不会的补上',
    icon: Lightning,
    accent: '#0d9488',
    soft: '#f0fdfa'
  },
  {
    value: 'exam',
    title: '考试模式',
    desc: '先答完再统一交卷，中途不显示对错；适合摸底',
    icon: DocumentChecked,
    accent: '#2563eb',
    soft: '#eff6ff'
  }
]
const DIMENSIONS = [
  { dimension: 'TIMING', label: '给药时机', icon: Clock, color: '#0d9488', soft: '#f0fdfa' },
  { dimension: 'CATEGORY', label: '药物分类', icon: Histogram, color: '#2563eb', soft: '#eff6ff' },
  { dimension: 'SPECIAL', label: '特殊人群', icon: Warning, color: '#d97706', soft: '#fffbeb' },
  { dimension: 'INTERACTION', label: '相互作用', icon: Opportunity, color: '#db2777', soft: '#fdf2f8' }
]

function emptyResult() {
  return {
    correct: 0,
    total: 0,
    accuracy: null,
    details: [],
    summary: '',
    mode: '',
    durationMs: 0,
    unanswered: 0
  }
}

const config = reactive({ mode: 'practice', size: 8, dimension: '' })
const meta = reactive({
  loaded: false,
  failed: false,
  totalAvailable: 0,
  mistakesPending: 0,
  weakestDimension: '',
  weakestLabel: '',
  dimensions: []
})

const phase = ref('setup')
const loading = ref(false)
const submitting = ref(false)
const note = ref('')
const mode = ref('practice')
const questions = ref([])
const answers = reactive({})
const feedback = reactive({})
const index = ref(0)
const startedAt = ref(0)
const elapsed = ref(0)
const excludeKeys = ref([])
const result = ref(emptyResult())
const reviewFilter = ref('all')

let ticker = null
let autoNextTimer = null

const isPractice = computed(() => mode.value === 'practice')
const current = computed(() => questions.value[index.value] || {})
const currentFeedback = computed(() => feedback[current.value.key] || null)
const answeredCount = computed(
  () => questions.value.filter((item) => answers[item.key]).length
)
const progressPercent = computed(() =>
  questions.value.length ? ((index.value + 1) / questions.value.length) * 100 : 0
)
const elapsedText = computed(() => formatDuration(elapsed.value * 1000))
const metaReady = computed(() => meta.loaded && !meta.failed)

const dimensionChips = computed(() =>
  DIMENSIONS.map((style) => {
    const row = meta.dimensions.find((item) => item.dimension === style.dimension) || {}
    return {
      ...style,
      available: row.available ?? 0,
      attempts: row.attempts ?? 0,
      accuracy: row.accuracy ?? null
    }
  })
)

const canStart = computed(() => {
  if (!meta.loaded || meta.failed) return true
  if (!meta.totalAvailable) return false
  if (config.dimension) {
    const row = dimensionChips.value.find((item) => item.dimension === config.dimension)
    return !row || row.available > 0
  }
  return true
})

const ringValue = computed(() => {
  const total = result.value.total || 0
  if (!total) return 0
  return Math.round((result.value.correct / total) * 327)
})

const resultTone = computed(() => {
  const accuracy = result.value.accuracy
  if (accuracy === null || accuracy === undefined) return '#94a3b8'
  if (accuracy >= 0.85) return '#0d9488'
  if (accuracy >= 0.6) return '#d97706'
  return '#dc2626'
})

const resultTitle = computed(() => {
  const accuracy = result.value.accuracy
  if (accuracy === null || accuracy === undefined) return '本轮没有可判分的题'
  if (accuracy >= 0.85) return '掌握得不错，保持这个节奏'
  if (accuracy >= 0.6) return '大部分答对了，补上这几处'
  return '先把错题弄懂，再来一轮'
})

const avgText = computed(() => {
  const total = questions.value.length
  if (!total || !result.value.durationMs) return '—'
  const seconds = Math.max(1, Math.round(result.value.durationMs / 1000 / total))
  return `平均每题 ${seconds} 秒`
})

const reviewItems = computed(() => {
  const details = result.value.details || []
  const items = details.map((detail) => {
    const status = detail.unanswered
      ? 'unanswered'
      : detail.valid === false
        ? 'invalid'
        : detail.correct
          ? 'correct'
          : 'wrong'
    return { ...detail, status }
  })
  if (reviewFilter.value === 'wrong') {
    return items.filter((item) => item.status === 'wrong' || item.status === 'invalid')
  }
  if (reviewFilter.value === 'unanswered') {
    return items.filter((item) => item.status === 'unanswered')
  }
  return items
})
const reviewTotalCount = computed(() => (result.value.details || []).length)
const wrongCount = computed(
  () =>
    (result.value.details || []).filter(
      (item) => item.valid !== false && !item.correct && !item.unanswered
    ).length
)
const wrongReviewCount = computed(
  () =>
    (result.value.details || []).filter(
      (item) => item.valid === false || (!item.correct && !item.unanswered)
    ).length
)
const unansweredCount = computed(
  () => (result.value.details || []).filter((item) => item.unanswered).length
)
const updatedDrugCount = computed(
  () =>
    new Set(
      (result.value.details || [])
        .filter((item) => item.valid !== false && !item.unanswered && item.drug)
        .map((item) => item.drug)
    ).size
)
const resultDimensionRows = computed(() => {
  const map = new Map()
  DIMENSIONS.forEach((style) => {
    map.set(style.dimension, { ...style, total: 0, correct: 0 })
  })
  for (const detail of result.value.details || []) {
    if (detail.unanswered || detail.valid === false) continue
    const row = map.get(detail.dimension)
    if (!row) continue
    row.total += 1
    if (detail.correct) row.correct += 1
  }
  return [...map.values()]
    .filter((row) => row.total > 0)
    .map((row) => ({
      ...row,
      percent: row.total ? Math.round((row.correct / row.total) * 100) : 0
    }))
})

function formatDuration(ms) {
  if (!ms || ms < 0) return '0:00'
  const total = Math.floor(ms / 1000)
  const hours = Math.floor(total / 3600)
  const minutes = Math.floor((total % 3600) / 60)
  const seconds = total % 60
  const pad = (value) => String(value).padStart(2, '0')
  return hours ? `${hours}:${pad(minutes)}:${pad(seconds)}` : `${minutes}:${pad(seconds)}`
}

function percent(value) {
  if (value === null || value === undefined || Number.isNaN(Number(value))) return '—'
  return `${Math.round(Number(value) * 100)}%`
}

function dimensionLabel(dimension) {
  return DIMENSIONS.find((item) => item.dimension === dimension)?.label || dimension
}

function dimensionStyle(dimension) {
  const style = DIMENSIONS.find((item) => item.dimension === dimension)
  return style ? { color: style.color, background: style.soft } : {}
}

function dimensionIcon(dimension) {
  return DIMENSIONS.find((item) => item.dimension === dimension)?.icon || Reading
}

function resetAnswers() {
  Object.keys(answers).forEach((key) => delete answers[key])
  Object.keys(feedback).forEach((key) => delete feedback[key])
}

function startTicker() {
  stopTicker()
  ticker = window.setInterval(() => {
    if (startedAt.value) {
      elapsed.value = Math.max(0, Math.floor((Date.now() - startedAt.value) / 1000))
    }
  }, 1000)
}

function stopTicker() {
  if (ticker) {
    window.clearInterval(ticker)
    ticker = null
  }
}

function stopAutoNext() {
  if (autoNextTimer) {
    window.clearTimeout(autoNextTimer)
    autoNextTimer = null
  }
}

function persist() {
  if (phase.value !== 'answering' || !questions.value.length) return
  saveQuizSession({
    mode: mode.value,
    size: questions.value.length,
    dimension: config.dimension,
    questions: questions.value,
    answers: { ...answers },
    feedback: { ...feedback },
    index: index.value,
    startedAt: startedAt.value,
    excludeKeys: excludeKeys.value
  })
}

async function loadMeta(silent = false) {
  try {
    const data = await getKnowledgeQuizMeta()
    meta.loaded = true
    meta.failed = false
    meta.totalAvailable = data.totalAvailable || 0
    meta.mistakesPending = data.mistakesPending || 0
    meta.weakestDimension = data.weakestDimension || ''
    meta.weakestLabel = data.weakestLabel || ''
    meta.dimensions = Array.isArray(data.dimensions) ? data.dimensions : []
    // 元信息刷新后，之前选中的维度可能已经没题了，退回「全部维度」
    if (config.dimension) {
      const row = dimensionChips.value.find((item) => item.dimension === config.dimension)
      if (!row || row.available === 0) config.dimension = ''
    }
  } catch {
    meta.loaded = true
    meta.failed = true
    if (!silent) ElMessage.warning('测评配置加载失败，可直接开始默认测评')
  }
}

function beginSession({ nextMode, questionList, nextExcludeKeys = [] }) {
  stopAutoNext()
  resetAnswers()
  mode.value = nextMode
  questions.value = questionList
  excludeKeys.value = nextExcludeKeys
  index.value = 0
  note.value = ''
  result.value = emptyResult()
  reviewFilter.value = 'all'
  startedAt.value = Date.now()
  elapsed.value = 0
  phase.value = 'answering'
  startTicker()
  persist()
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

async function startNew() {
  if (loading.value) return
  loading.value = true
  note.value = ''
  try {
    const data = await getKnowledgeQuiz({
      size: config.size,
      dimension: config.dimension,
      exclude: excludeKeys.value
    })
    const list = data.questions || []
    if (!list.length) {
      phase.value = 'empty'
      note.value = data.note || '暂时没有可出的题，请先确认药品主数据。'
      return
    }
    beginSession({ nextMode: config.mode, questionList: list })
  } catch (error) {
    phase.value = 'setup'
    ElMessage.error(error?.friendlyMessage || error?.message || '测评题目加载失败，请稍后重试')
  } finally {
    loading.value = false
  }
}

async function startMistakes() {
  if (loading.value) return
  loading.value = true
  try {
    const data = await getKnowledgeMistakes()
    const list = (data.items || [])
      .filter((item) => item.valid && !item.resolved)
      .map((item) => ({
        key: item.key,
        dimension: item.dimension,
        dimensionLabel: item.dimensionLabel || dimensionLabel(item.dimension),
        drug: item.drug,
        question: item.question,
        options: item.options || []
      }))
    if (!list.length) {
      ElMessage.info('当前没有待重练的错题，先做一轮测评吧')
      return
    }
    beginSession({ nextMode: 'practice', questionList: list })
    ElMessage.success(`已载入 ${list.length} 道待重练错题`)
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || error?.message || '错题加载失败，请稍后重试')
  } finally {
    loading.value = false
  }
}

function choose(option) {
  const question = current.value
  if (!question?.key || submitting.value) return
  if (isPractice.value && feedback[question.key]) return
  answers[question.key] = option
  if (isPractice.value) {
    gradeSingle(question, option)
    return
  }
  persist()
  stopAutoNext()
  if (index.value < questions.value.length - 1) {
    autoNextTimer = window.setTimeout(() => {
      if (answers[question.key] === option && !feedback[question.key]) next()
    }, 320)
  }
}

async function gradeSingle(question, option) {
  submitting.value = true
  try {
    const data = await submitKnowledgeQuiz([{ questionKey: question.key, choice: option }])
    const detail = (data.details || [])[0] || {}
    feedback[question.key] = {
      valid: detail.valid !== false,
      correct: detail.valid !== false && !!detail.correct,
      answer: detail.answer || '',
      explain: detail.explain || detail.reason || '',
      choice: option,
      reason: detail.reason || ''
    }
  } catch (error) {
    // 判分失败不能把答案留在页面上，否则用户会以为已经答过
    delete answers[question.key]
    ElMessage.error(error?.friendlyMessage || error?.message || '判分失败，请重试')
  } finally {
    submitting.value = false
    persist()
  }
}

function prev() {
  stopAutoNext()
  if (index.value > 0) {
    index.value -= 1
    persist()
  }
}

function next() {
  stopAutoNext()
  if (index.value < questions.value.length - 1) {
    index.value += 1
    persist()
  }
}

function goto(target) {
  if (target < 0 || target >= questions.value.length) return
  stopAutoNext()
  index.value = target
  persist()
}

function optionClass(option) {
  const choice = answers[current.value.key]
  const fb = currentFeedback.value
  const classes = { selected: choice === option }
  if (isPractice.value && fb) {
    if (!fb.valid) {
      classes.muted = true
      return classes
    }
    classes.correct = option === fb.answer
    classes.wrong = choice === option && !fb.correct
    classes.muted = !classes.correct && !classes.wrong
  }
  return classes
}

function showMark(option) {
  const fb = currentFeedback.value
  if (!isPractice.value || !fb || !fb.valid) return false
  return option === fb.answer || (option === answers[current.value.key] && !fb.correct)
}

function isCorrectOption(option) {
  return currentFeedback.value?.answer === option
}

function dotClass(i) {
  const question = questions.value[i]
  const fb = feedback[question.key]
  if (i === index.value) return 'current'
  if (isPractice.value && fb) {
    if (!fb.valid) return 'invalid'
    return fb.correct ? 'ok' : 'bad'
  }
  return answers[question.key] ? 'done' : 'todo'
}

function sheetClass(i) {
  const question = questions.value[i]
  const fb = feedback[question.key]
  return {
    current: i === index.value,
    done: !!answers[question.key],
    ok: isPractice.value && fb?.valid && fb.correct,
    bad: isPractice.value && fb?.valid && !fb.correct
  }
}

function questionMeta(key) {
  const question = questions.value.find((item) => item.key === key)
  if (question) {
    return {
      dimension: question.dimension,
      dimensionLabel: question.dimensionLabel,
      drug: question.drug,
      question: question.question,
      options: question.options
    }
  }
  const dimension = String(key || '').split(':')[0]
  return {
    dimension,
    dimensionLabel: dimensionLabel(dimension),
    drug: '',
    question: '',
    options: []
  }
}

/**
 * 考试模式的结果要按题序展示：服务端只返回已判分的题，
 * 未作答的题必须由前端补进来，否则复盘里「未答」一栏永远是空的。
 */
function composeExamDetails(details) {
  const byKey = new Map((details || []).map((detail) => [detail.key, detail]))
  const list = []
  for (const question of questions.value) {
    const detail = byKey.get(question.key)
    if (detail) {
      byKey.delete(question.key)
      list.push({ ...questionMeta(question.key), ...detail })
    } else if (!answers[question.key]) {
      list.push({ ...questionMeta(question.key), key: question.key, unanswered: true })
    }
  }
  // 题目键已不在本轮题单里的（一般不会出现），放最后，别丢
  for (const leftover of byKey.values()) {
    list.push({ ...questionMeta(leftover.key), ...leftover })
  }
  return list
}

function completeResult(payload) {
  stopTicker()
  stopAutoNext()
  clearQuizSession()
  excludeKeys.value = questions.value.map((item) => item.key)
  result.value = {
    ...payload,
    durationMs: startedAt.value ? Date.now() - startedAt.value : 0
  }
  phase.value = 'result'
  reviewFilter.value = 'all'
  loadMeta(true)
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

async function submit() {
  if (submitting.value) return
  if (isPractice.value) {
    finishPractice()
    return
  }
  const payload = questions.value
    .filter((item) => answers[item.key])
    .map((item) => ({ questionKey: item.key, choice: answers[item.key] }))
  if (!payload.length) {
    ElMessage.warning('请先作答再提交')
    return
  }
  const missing = questions.value.length - payload.length
  if (missing > 0) {
    try {
      await ElMessageBox.confirm(
        `还有 ${missing} 题没答，未答的题不会计入判分。要现在交卷吗？`,
        '确认交卷',
        { confirmButtonText: '交卷', cancelButtonText: '继续作答', type: 'warning' }
      )
    } catch {
      return
    }
  }
  submitting.value = true
  try {
    const data = await submitKnowledgeQuiz(payload)
    completeResult({
      correct: data.correct || 0,
      total: data.total || 0,
      accuracy: data.accuracy ?? null,
      details: composeExamDetails(data.details || []),
      summary: data.summary || '',
      mode: 'exam',
      unanswered: missing
    })
    ElMessage.success(data.summary || '已提交')
  } catch (error) {
    if (error?.businessError) {
      ElMessage.error(error?.friendlyMessage || error?.message || '交卷失败，请稍后重试')
    }
  } finally {
    submitting.value = false
  }
}

async function finishPractice() {
  const missing = questions.value.filter((item) => !feedback[item.key]).length
  if (missing > 0) {
    try {
      await ElMessageBox.confirm(
        `还有 ${missing} 题没答，练习模式已答的题都已判分并更新掌握度。要现在结束本轮吗？`,
        '确认结束',
        { confirmButtonText: '结束本轮', cancelButtonText: '继续作答', type: 'warning' }
      )
    } catch {
      return
    }
  }
  const details = []
  let correct = 0
  let total = 0
  for (const question of questions.value) {
    const fb = feedback[question.key]
    if (!fb) {
      details.push({ ...questionMeta(question.key), key: question.key, unanswered: true })
      continue
    }
    if (!fb.valid) {
      details.push({
        ...questionMeta(question.key),
        key: question.key,
        valid: false,
        correct: false,
        choice: fb.choice,
        reason: fb.reason
      })
      continue
    }
    total += 1
    if (fb.correct) correct += 1
    details.push({
      ...questionMeta(question.key),
      key: question.key,
      valid: true,
      correct: fb.correct,
      choice: fb.choice,
      answer: fb.answer,
      explain: fb.explain
    })
  }
  completeResult({
    correct,
    total,
    accuracy: total ? correct / total : null,
    details,
    summary: total
      ? `本轮答对 ${correct}/${total} 题，正确率 ${Math.round((correct / total) * 100)}%，掌握度已更新`
      : '本轮没有可判分的题目',
    mode: 'practice',
    unanswered: missing
  })
}

function startWrongRetry() {
  const wrongKeys = new Set(
    (result.value.details || [])
      .filter((item) => item.valid !== false && !item.correct && !item.unanswered)
      .map((item) => item.key)
  )
  const list = questions.value.filter((item) => wrongKeys.has(item.key))
  if (!list.length) return
  beginSession({ nextMode: 'practice', questionList: list })
  ElMessage.success(`开始重练 ${list.length} 道错题`)
}

function restart() {
  startNew()
}

async function exitToSetup() {
  if (answeredCount.value > 0) {
    try {
      await ElMessageBox.confirm(
        '退出后本轮答题进度会被丢弃，已判分的题仍会保留在掌握度与错题本里。确定退出吗？',
        '退出本轮',
        { confirmButtonText: '退出', cancelButtonText: '继续作答', type: 'warning' }
      )
    } catch {
      return
    }
  }
  clearQuizSession()
  stopTicker()
  stopAutoNext()
  questions.value = []
  resetAnswers()
  index.value = 0
  phase.value = 'setup'
  loadMeta(true)
}

function backToSetup() {
  clearQuizSession()
  stopTicker()
  stopAutoNext()
  config.mode = result.value.mode === 'exam' ? 'exam' : 'practice'
  questions.value = []
  resetAnswers()
  index.value = 0
  phase.value = 'setup'
  loadMeta(true)
}

function restoreSession(saved) {
  mode.value = saved.mode
  config.mode = saved.mode
  config.dimension = saved.dimension || ''
  if (SIZES.includes(saved.size)) config.size = saved.size
  questions.value = saved.questions
  resetAnswers()
  Object.assign(answers, saved.answers)
  Object.assign(feedback, saved.feedback)
  index.value = saved.index
  startedAt.value = saved.startedAt
  elapsed.value = Math.max(0, Math.floor((Date.now() - saved.startedAt) / 1000))
  excludeKeys.value = saved.excludeKeys || []
  note.value = ''
  phase.value = 'answering'
  startTicker()
  ElMessage.info(`已恢复上次未完成的测评（第 ${saved.index + 1}/${saved.questions.length} 题）`)
}

function onKeydown(event) {
  if (phase.value !== 'answering') return
  const tag = (event.target?.tagName || '').toLowerCase()
  if (tag === 'input' || tag === 'textarea' || event.target?.isContentEditable) return
  if (event.metaKey || event.ctrlKey || event.altKey) return
  // 交卷/结束确认框打开时不抢 Enter，交给弹窗按钮
  if (document.querySelector('.el-message-box')) return
  // 焦点在普通按钮上时 Enter 交还给按钮自身（选项按钮已作答后才改走「下一题」）
  if (event.key === 'Enter') {
    if (tag === 'a') return
    if (tag === 'button') {
      const isOptionBtn = event.target?.classList?.contains('option')
      const hasAnswer = !!answers[current.value.key]
      if (!isOptionBtn || (!hasAnswer && !currentFeedback.value)) return
    }
  }
  const key = String(event.key || '').toUpperCase()
  const letterIndex = LETTERS.indexOf(key)
  const numberIndex = ['1', '2', '3', '4'].indexOf(event.key)
  const optionIndex = letterIndex >= 0 ? letterIndex : numberIndex
  if (
    optionIndex >= 0 &&
    current.value?.options?.[optionIndex] &&
    !(isPractice.value && currentFeedback.value)
  ) {
    event.preventDefault()
    choose(current.value.options[optionIndex])
    return
  }
  if (event.key === 'ArrowLeft') {
    event.preventDefault()
    prev()
  } else if (event.key === 'ArrowRight') {
    event.preventDefault()
    next()
  } else if (event.key === 'Enter') {
    const isLast = index.value === questions.value.length - 1
    if (isLast) {
      event.preventDefault()
      submit()
    } else if (!isPractice.value || currentFeedback.value) {
      event.preventDefault()
      next()
    }
  }
}

function goGraph() {
  router.push('/kg')
}

function goReview() {
  router.push('/kg/review')
}

onMounted(() => {
  window.addEventListener('keydown', onKeydown)
  loadMeta()
  const saved = loadQuizSession()
  if (saved) restoreSession(saved)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  stopTicker()
  stopAutoNext()
})
</script>

<style scoped>
.quiz-page {
  padding: 20px 24px 40px;
  display: flex;
  flex-direction: column;
  gap: 18px;
}

/* ---------- 顶部信息区 ---------- */
.hero {
  position: relative;
  overflow: hidden;
  border-radius: 20px;
  padding: 26px 28px;
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 24px;
  background: linear-gradient(120deg, #0f766e 0%, #0d9488 48%, #14b8a6 100%);
  color: #ffffff;
  box-shadow: 0 18px 36px -24px rgba(13, 148, 136, 0.75);
}

.hero::before,
.hero::after {
  content: '';
  position: absolute;
  border-radius: 50%;
  pointer-events: none;
}

.hero::before {
  width: 260px;
  height: 260px;
  right: -60px;
  top: -110px;
  background: radial-gradient(circle, rgba(255, 255, 255, 0.24), transparent 70%);
}

.hero::after {
  width: 180px;
  height: 180px;
  right: 180px;
  bottom: -120px;
  background: radial-gradient(circle, rgba(255, 255, 255, 0.16), transparent 70%);
}

.hero-main {
  position: relative;
  z-index: 1;
  max-width: 760px;
}

.hero-badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 12px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.16);
  border: 1px solid rgba(255, 255, 255, 0.28);
  font-size: 12px;
  letter-spacing: 0.5px;
}

.hero h1 {
  margin: 12px 0 8px;
  font-size: 25px;
  line-height: 1.35;
  letter-spacing: 0.3px;
}

.hero p {
  margin: 0;
  max-width: 700px;
  font-size: 13px;
  line-height: 1.75;
  color: rgba(255, 255, 255, 0.86);
}

.hero-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 16px;
}

.hero-chip {
  display: inline-flex;
  align-items: baseline;
  gap: 5px;
  padding: 6px 12px;
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.14);
  font-size: 12px;
  color: rgba(255, 255, 255, 0.9);
}

.hero-chip b {
  font-size: 16px;
  color: #ffffff;
}

.hero-chip.weak {
  background: rgba(255, 255, 255, 0.22);
}

.hero-actions {
  position: relative;
  z-index: 1;
  display: flex;
  gap: 8px;
  flex: none;
}

.hero-actions :deep(.el-button) {
  background: rgba(255, 255, 255, 0.14);
  border-color: rgba(255, 255, 255, 0.32);
  color: #ffffff;
}

.hero-actions :deep(.el-button:hover) {
  background: rgba(255, 255, 255, 0.24);
  border-color: rgba(255, 255, 255, 0.5);
  color: #ffffff;
}

/* ---------- 设置 ---------- */
.setup {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.setup-panel {
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 18px;
  padding: 22px 24px;
  display: flex;
  flex-direction: column;
  gap: 24px;
}

.setup-block {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.block-head {
  display: flex;
  align-items: flex-start;
  gap: 12px;
}

.block-head.mt {
  margin-top: 6px;
}

.block-no {
  flex: none;
  width: 30px;
  height: 30px;
  border-radius: 10px;
  background: #f0fdfa;
  color: #0d9488;
  font-size: 12px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.block-head h2 {
  margin: 0 0 3px;
  font-size: 15px;
  color: var(--app-text);
}

.block-head p {
  margin: 0;
  font-size: 12px;
  color: #94a3b8;
}

.mode-list {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.mode-item {
  display: flex;
  align-items: center;
  gap: 12px;
  text-align: left;
  padding: 14px 16px;
  border-radius: 14px;
  border: 1.5px solid #e2e8f0;
  background: #ffffff;
  cursor: pointer;
  transition: border-color 0.16s, background 0.16s, box-shadow 0.16s;
}

.mode-item:hover {
  border-color: var(--accent);
  background: var(--soft);
}

.mode-item.active {
  border-color: var(--accent);
  background: var(--soft);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--accent) 12%, transparent);
}

.mode-icon {
  flex: none;
  width: 38px;
  height: 38px;
  border-radius: 12px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 18px;
  color: var(--accent);
  background: var(--soft);
  border: 1px solid color-mix(in srgb, var(--accent) 18%, transparent);
}

.mode-body {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}

.mode-body strong {
  font-size: 14px;
  color: var(--app-text);
  display: flex;
  align-items: center;
  gap: 6px;
}

.mode-body strong em {
  font-style: normal;
  font-size: 10.5px;
  font-weight: 600;
  color: var(--accent);
  background: #ffffff;
  border: 1px solid color-mix(in srgb, var(--accent) 22%, transparent);
  border-radius: 999px;
  padding: 1px 7px;
}

.mode-body small {
  font-size: 12px;
  line-height: 1.55;
  color: var(--app-text-muted);
}

.mode-check {
  margin-left: auto;
  flex: none;
  font-size: 18px;
  color: var(--accent);
  opacity: 0;
  transition: opacity 0.16s;
}

.mode-item.active .mode-check {
  opacity: 1;
}

.size-row {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
}

.size-chip {
  display: inline-flex;
  align-items: baseline;
  gap: 4px;
  padding: 10px 18px;
  border-radius: 12px;
  border: 1.5px solid #e2e8f0;
  background: #ffffff;
  cursor: pointer;
  color: #475569;
  transition: all 0.16s;
}

.size-chip b {
  font-size: 20px;
  color: var(--app-text);
}

.size-chip span {
  font-size: 12px;
}

.size-chip small {
  margin-left: 8px;
  font-size: 11px;
  color: #94a3b8;
}

.size-chip:hover {
  border-color: #99f6e4;
  background: #f0fdfa;
}

.size-chip.active {
  border-color: #0d9488;
  background: #f0fdfa;
  color: #0f766e;
  box-shadow: 0 0 0 3px rgba(13, 148, 136, 0.1);
}

.size-chip.active b {
  color: #0d9488;
}

.range-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.range-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 8px 14px;
  border-radius: 999px;
  border: 1px solid #e2e8f0;
  background: #ffffff;
  font-size: 12.5px;
  color: #475569;
  cursor: pointer;
  transition: all 0.16s;
}

.range-chip small {
  font-size: 11px;
  color: #94a3b8;
  background: var(--app-surface-2);
  border-radius: 999px;
  padding: 0 6px;
}

.range-chip:hover:not(:disabled) {
  border-color: #99f6e4;
  color: #0d9488;
}

.range-chip.active {
  border-color: #0d9488;
  background: #0d9488;
  color: #ffffff;
}

.range-chip.active small {
  background: rgba(255, 255, 255, 0.22);
  color: #ffffff;
}

.range-chip.weak {
  border-color: #fcd34d;
  background: #fffbeb;
  color: #b45309;
}

.range-chip.weak.active {
  background: #d97706;
  border-color: #d97706;
  color: #ffffff;
}

.range-chip:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.range-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  display: inline-block;
}

.start-panel {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 18px;
  padding: 18px 22px;
  border-radius: 16px;
  border: 1px solid #ccfbf1;
  background: linear-gradient(120deg, #f0fdfa, #ffffff 65%);
}

.start-copy {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.start-copy strong {
  font-size: 14px;
  color: var(--app-text);
}

.start-copy span {
  font-size: 12px;
  color: var(--app-text-muted);
}

.start-actions {
  display: flex;
  gap: 10px;
  flex: none;
}

.setup-alert {
  padding: 10px 14px;
  border-radius: 12px;
  border: 1px solid #fde68a;
  background: #fffbeb;
  color: #b45309;
  font-size: 12px;
}

/* ---------- 答题 ---------- */
.quiz-shell {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 264px;
  gap: 16px;
  align-items: start;
}

.quiz-main {
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 18px;
  padding: 18px 20px 20px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.quiz-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.toolbar-left,
.toolbar-right {
  display: flex;
  align-items: center;
  gap: 10px;
}

.progress-text {
  font-size: 12.5px;
  color: var(--app-text-muted);
}

.progress-text b {
  color: #0d9488;
  font-size: 15px;
}

.mode-pill {
  font-size: 11px;
  padding: 2px 9px;
  border-radius: 999px;
  border: 1px solid #99f6e4;
  color: #0f766e;
  background: #f0fdfa;
}

.mode-pill.exam {
  border-color: #bfdbfe;
  color: #1d4ed8;
  background: #eff6ff;
}

.timer {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12.5px;
  color: var(--app-text-muted);
  font-variant-numeric: tabular-nums;
}

.progress-track {
  height: 6px;
  border-radius: 999px;
  background: var(--app-surface-2);
  overflow: hidden;
}

.progress-track span {
  display: block;
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #0d9488, #2dd4bf);
  transition: width 0.25s ease;
}

.dot-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.dot {
  min-width: 26px;
  height: 26px;
  padding: 0 6px;
  border-radius: 8px;
  border: 1px solid #e2e8f0;
  background: #ffffff;
  color: var(--app-text-muted);
  font-size: 11.5px;
  cursor: pointer;
  transition: all 0.15s;
}

.dot:hover {
  border-color: #99f6e4;
  color: #0d9488;
}

.dot.current {
  border-color: #0d9488;
  color: #0d9488;
  font-weight: 600;
  box-shadow: 0 0 0 2px rgba(13, 148, 136, 0.12);
}

.dot.done {
  background: var(--app-surface-2);
  border-color: #e2e8f0;
  color: #475569;
}

.dot.ok {
  background: #ccfbf1;
  border-color: #99f6e4;
  color: #0f766e;
}

.dot.bad {
  background: #fee2e2;
  border-color: #fecaca;
  color: #b91c1c;
}

.dot.invalid {
  background: var(--app-surface-2);
  color: #94a3b8;
}

.question-card {
  border: 1px solid var(--app-border);
  border-radius: 16px;
  padding: 18px 20px;
  background: #fcfdfe;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.question-top {
  display: flex;
  align-items: center;
  gap: 8px;
}

.dimension-tag {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 9px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
}

.dimension-tag.small {
  font-size: 10.5px;
  padding: 2px 8px;
}

.drug-name {
  font-size: 12.5px;
  color: var(--app-text-muted);
}

.question-no {
  margin-left: auto;
  font-size: 11px;
  color: #cbd5e1;
  letter-spacing: 0.6px;
}

.question-text {
  margin: 0;
  font-size: 17px;
  line-height: 1.6;
  color: var(--app-text);
}

.options {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.option {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  text-align: left;
  border: 1.5px solid #e2e8f0;
  background: #ffffff;
  border-radius: 12px;
  padding: 12px 14px;
  cursor: pointer;
  font-size: 13.5px;
  color: var(--app-text-sub);
  transition: all 0.15s;
}

.option:hover:not(:disabled) {
  border-color: #99f6e4;
  background: #f0fdfa;
}

.option.selected {
  border-color: #0d9488;
  background: #f0fdfa;
  color: #0f766e;
}

.option.correct {
  border-color: #0d9488;
  background: #f0fdfa;
  color: #0f766e;
}

.option.wrong {
  border-color: #fca5a5;
  background: #fff5f5;
  color: #b91c1c;
}

.option.muted {
  opacity: 0.62;
}

.option:disabled {
  cursor: default;
}

.option-letter {
  flex: none;
  width: 22px;
  height: 22px;
  border-radius: 50%;
  background: var(--app-surface-2);
  color: var(--app-text-muted);
  font-size: 12px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.option.selected .option-letter,
.option.correct .option-letter {
  background: #0d9488;
  color: #ffffff;
}

.option.wrong .option-letter {
  background: #dc2626;
  color: #ffffff;
}

.option-text {
  line-height: 1.5;
  flex: 1;
}

.option-mark {
  flex: none;
  font-size: 15px;
  display: inline-flex;
  align-items: center;
}

.option.correct .option-mark {
  color: #0d9488;
}

.option.wrong .option-mark {
  color: #dc2626;
}

.feedback {
  border-radius: 12px;
  padding: 12px 14px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  border: 1px solid #d1fae5;
  background: #f0fdfa;
}

.feedback.bad {
  border-color: #fecaca;
  background: #fff7f7;
}

.feedback.invalid {
  border-color: #e2e8f0;
  background: var(--app-surface-2);
}

.feedback-head {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: #0f766e;
}

.feedback.bad .feedback-head {
  color: #b91c1c;
}

.feedback.invalid .feedback-head {
  color: var(--app-text-muted);
}

.feedback-head span {
  margin-left: auto;
  font-size: 12px;
  color: #475569;
}

.feedback p {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.7;
  color: #475569;
}

.nav-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.nav-right {
  display: flex;
  gap: 8px;
}

.kbd-hint {
  font-size: 11px;
  color: #cbd5e1;
}

.shortcut-tip {
  margin: -4px 0 0;
  font-size: 11px;
  color: var(--app-text-muted, #8a9a94);
  line-height: 1.7;
}

.shortcut-tip .kbd {
  display: inline-block;
  min-width: 16px;
  margin: 0 1px;
  padding: 0 4px;
  border: 1px solid var(--app-border-strong, rgba(16, 39, 36, 0.16));
  border-radius: 4px;
  background: var(--app-surface-2, #faf7ef);
  color: var(--app-text-sub, #4d605b);
  font-size: 10.5px;
  line-height: 16px;
  text-align: center;
}

.sheet {
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 18px;
  padding: 16px;
  position: sticky;
  top: 16px;
}

.sheet-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}

.sheet-head h3 {
  margin: 0;
  font-size: 13.5px;
  color: var(--app-text);
}

.sheet-head span {
  font-size: 12px;
  color: #0d9488;
}

.sheet-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 8px;
}

.sheet-cell {
  height: 34px;
  border-radius: 8px;
  border: 1px solid #e2e8f0;
  background: #ffffff;
  color: #94a3b8;
  font-size: 12.5px;
  cursor: pointer;
  transition: all 0.15s;
}

.sheet-cell.done {
  background: var(--app-surface-2);
  color: #475569;
}

.sheet-cell.ok {
  background: #ccfbf1;
  border-color: #99f6e4;
  color: #0f766e;
}

.sheet-cell.bad {
  background: #fee2e2;
  border-color: #fecaca;
  color: #b91c1c;
}

.sheet-cell.current {
  border-color: #0d9488;
  color: #0d9488;
  font-weight: 600;
  box-shadow: 0 0 0 2px rgba(13, 148, 136, 0.12);
}

.sheet-legend {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 12px;
  margin: 12px 0 0;
  padding: 0;
  list-style: none;
  font-size: 11px;
  color: #94a3b8;
}

.sheet-legend li {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.lg {
  width: 8px;
  height: 8px;
  border-radius: 3px;
  display: inline-block;
  background: #ffffff;
  border: 1px solid #e2e8f0;
}

.lg.current {
  border-color: #0d9488;
  background: #f0fdfa;
}

.lg.done {
  background: var(--app-surface-2);
  border-color: #e2e8f0;
}

.lg.ok {
  background: #ccfbf1;
  border-color: #99f6e4;
}

.lg.bad {
  background: #fee2e2;
  border-color: #fecaca;
}

.lg.todo {
  background: #ffffff;
  border-color: #e2e8f0;
}

.sheet-tip {
  margin: 12px 0;
  font-size: 11.5px;
  line-height: 1.6;
  color: #94a3b8;
}

.sheet-submit {
  width: 100%;
}

/* ---------- 结果 ---------- */
.result {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.result-hero {
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 18px;
  padding: 24px 26px;
  display: flex;
  align-items: center;
  gap: 28px;
}

.score-ring {
  position: relative;
  width: 124px;
  height: 124px;
  flex: none;
}

.score-ring svg {
  width: 124px;
  height: 124px;
  transform: rotate(-90deg);
}

.ring-bg {
  fill: none;
  stroke: var(--app-border);
  stroke-width: 9;
}

.ring-fg {
  fill: none;
  stroke: var(--ring-color, #0d9488);
  stroke-width: 9;
  stroke-linecap: round;
  transition: stroke-dasharray 0.7s ease;
}

.ring-text {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: baseline;
  justify-content: center;
  gap: 3px;
}

.ring-text strong {
  font-size: 34px;
  color: var(--app-text);
}

.ring-text span {
  font-size: 13px;
  color: #94a3b8;
}

.result-copy {
  display: flex;
  flex-direction: column;
  gap: 5px;
  min-width: 0;
}

.result-eyebrow {
  font-size: 11.5px;
  color: #0d9488;
  letter-spacing: 0.4px;
}

.result-copy h2 {
  margin: 0;
  font-size: 21px;
  color: var(--app-text);
}

.result-copy p {
  margin: 0;
  font-size: 13px;
  color: #475569;
}

.result-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 10px;
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}

.stat-card {
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 14px;
  padding: 14px 16px;
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.stat-card span {
  font-size: 11.5px;
  color: #94a3b8;
}

.stat-card strong {
  font-size: 22px;
  color: var(--app-text);
  font-variant-numeric: tabular-nums;
}

.stat-card small {
  font-size: 11px;
  color: #94a3b8;
}

.result-grid {
  display: grid;
  grid-template-columns: 300px minmax(0, 1fr);
  gap: 16px;
  align-items: start;
}

.panel {
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 18px;
  padding: 18px 20px;
}

.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 14px;
}

.panel-head h3 {
  margin: 0;
  font-size: 14px;
  color: var(--app-text);
}

.panel-head > span {
  font-size: 11.5px;
  color: #94a3b8;
}

.panel-empty {
  padding: 24px 12px;
  text-align: center;
  font-size: 12.5px;
  color: #94a3b8;
  background: var(--app-surface-2);
  border-radius: 12px;
}

.dim-row {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-bottom: 14px;
}

.dim-row:last-child {
  margin-bottom: 0;
}

.dim-row-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12.5px;
}

.dim-name {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: #475569;
}

.dim-score {
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.dim-track {
  height: 7px;
  border-radius: 999px;
  background: var(--app-surface-2);
  overflow: hidden;
}

.dim-track span {
  display: block;
  height: 100%;
  border-radius: 999px;
  transition: width 0.5s ease;
}

.review-head {
  align-items: flex-start;
}

.review-tabs {
  display: flex;
  gap: 4px;
  background: var(--app-surface-2);
  border-radius: 999px;
  padding: 3px;
}

.review-tabs button {
  border: none;
  background: transparent;
  border-radius: 999px;
  padding: 4px 10px;
  font-size: 11.5px;
  color: var(--app-text-muted);
  cursor: pointer;
  transition: all 0.15s;
}

.review-tabs button.active {
  background: #ffffff;
  color: #0d9488;
  font-weight: 600;
  box-shadow: 0 1px 4px rgba(15, 23, 42, 0.08);
}

.review-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  max-height: 560px;
  overflow-y: auto;
  padding-right: 4px;
}

.review-item {
  border: 1px solid var(--app-border);
  border-radius: 12px;
  padding: 12px 14px;
  background: #fcfdfe;
}

.review-item.s-wrong {
  border-color: #fecaca;
  background: #fffafa;
}

.review-item.s-correct {
  border-color: #d7f2eb;
  background: #f8fcfb;
}

.review-item.s-unanswered {
  border-color: #e2e8f0;
  background: var(--app-surface-2);
}

.review-item.s-invalid {
  opacity: 0.72;
}

.review-top {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}

.review-drug {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--app-text);
}

.review-status {
  margin-left: auto;
  font-size: 11px;
  color: #94a3b8;
}

.review-item.s-wrong .review-status {
  color: #b91c1c;
}

.review-item.s-correct .review-status {
  color: #0f766e;
}

.review-question {
  margin: 0 0 6px;
  font-size: 13.5px;
  line-height: 1.6;
  color: var(--app-text);
}

.review-answer {
  margin: 0 0 4px;
  font-size: 12.5px;
  color: #475569;
}

.review-answer .sep {
  margin: 0 7px;
  color: #cbd5e1;
}

.review-answer b.ok {
  color: #0d9488;
}

.review-answer b.bad {
  color: #dc2626;
}

.review-answer.muted {
  color: #94a3b8;
}

.review-explain {
  margin: 4px 0 0;
  font-size: 12px;
  line-height: 1.65;
  color: var(--app-text-muted);
}

/* ---------- 空态 ---------- */
.empty-state {
  background: #ffffff;
  border: 1px dashed #e2e8f0;
  border-radius: 18px;
  padding: 52px 20px;
  text-align: center;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
}

.empty-icon {
  font-size: 34px;
  color: #cbd5e1;
}

.empty-state h2 {
  margin: 0;
  font-size: 16px;
  color: var(--app-text);
}

.empty-state p {
  margin: 0;
  max-width: 520px;
  font-size: 12.5px;
  line-height: 1.7;
  color: #94a3b8;
}

.empty-actions {
  display: flex;
  gap: 10px;
  margin-top: 6px;
}

/* ---------- 过渡 ---------- */
.qcard-enter-active,
.qcard-leave-active {
  transition: opacity 0.18s ease, transform 0.18s ease;
}

.qcard-enter-from {
  opacity: 0;
  transform: translateX(14px);
}

.qcard-leave-to {
  opacity: 0;
  transform: translateX(-14px);
}

.fade-enter-active,
.fade-leave-active {
  transition: opacity 0.2s ease;
}

.fade-enter-from,
.fade-leave-to {
  opacity: 0;
}

/* ---------- 响应式 ---------- */
@media (max-width: 1180px) {
  .result-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .stat-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 980px) {
  .quiz-shell {
    grid-template-columns: minmax(0, 1fr);
  }

  .sheet {
    position: static;
  }

  .result-hero {
    flex-direction: column;
    align-items: flex-start;
  }

  .mode-list {
    grid-template-columns: minmax(0, 1fr);
  }

  .start-panel {
    flex-direction: column;
    align-items: flex-start;
  }
}

@media (max-width: 720px) {
  .quiz-page {
    padding: 14px 14px 32px;
  }

  .hero {
    flex-direction: column;
    padding: 20px;
  }

  .hero h1 {
    font-size: 21px;
  }

  .hero-actions {
    width: 100%;
  }

  .setup-panel {
    padding: 18px;
  }

  .question-text {
    font-size: 16px;
  }

  .kbd-hint {
    display: none;
  }

  .nav-row {
    flex-wrap: wrap;
  }

  .stat-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .start-actions {
    width: 100%;
  }

  .start-actions :deep(.el-button) {
    flex: 1;
  }
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
/* 顶部横幅：高饱和青绿渐变收敛为深墨青 */
.hero {
  background: linear-gradient(126deg, var(--app-ink, #082521), #0d3b36 58%, #15564c);
  box-shadow: var(--app-shadow-lg, 0 30px 72px -34px rgba(10, 47, 43, 0.48));
}
.hero h1 { font-size: 26px; font-weight: 750; letter-spacing: -0.03em; }
.hero-chip { border-radius: 999px; background: rgba(255, 255, 255, 0.1); border: 1px solid rgba(255, 255, 255, 0.16); }

/* 面板与结果卡统一暖白面 */
.setup-panel,
.quiz-main,
.sheet,
.result-hero,
.panel {
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-lg, 22px);
  box-shadow: var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04));
}
.empty-state { background: var(--app-surface, #fffdf8); border: 1px dashed var(--app-border-strong, rgba(16, 39, 36, 0.16)); border-radius: var(--app-radius-lg, 22px); }
.mode-item {
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border-strong, rgba(16, 39, 36, 0.16));
  border-radius: var(--app-radius-md, 14px);
}

/* 题量 / 范围：选中态改为浅底 + 主色描边 */
.size-chip,
.range-chip {
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border-strong, rgba(16, 39, 36, 0.16));
  color: var(--app-text-sub, #4d605b);
}
.size-chip.active,
.range-chip.active {
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  color: var(--app-primary, #0f766e);
  box-shadow: none;
}
.size-chip.active b,
.size-chip.active span { color: var(--app-primary, #0f766e); }
.range-chip.active small { background: var(--app-surface, #fffdf8); color: var(--app-primary, #0f766e); }
.range-chip.weak.active {
  background: var(--app-accent-soft, #fbf2e4);
  border-color: rgba(217, 154, 78, 0.42);
  color: #b45309;
}
.range-chip.weak.active small { background: rgba(255, 253, 248, 0.9); color: #b45309; }
.start-panel {
  background: linear-gradient(120deg, var(--page-accent-soft, rgba(15, 118, 110, 0.1)), var(--app-surface, #fffdf8) 66%);
  border: 1px solid var(--page-accent-border, rgba(15, 118, 110, 0.28));
  border-radius: var(--app-radius-lg, 22px);
}

/* 题目卡与选项 */
.question-card {
  padding: 20px 22px;
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-lg, 22px);
}
.question-text { font-weight: 700; letter-spacing: -0.02em; color: var(--app-text, #102724); }
.option {
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border-strong, rgba(16, 39, 36, 0.16));
  border-radius: var(--app-radius-md, 14px);
}
.option:hover:not(:disabled) { background: var(--app-surface-2, #faf7ef); border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28)); }
.option.selected,
.option.correct {
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  color: var(--app-primary, #0f766e);
}
.option.wrong {
  background: var(--app-danger-soft, #fbeef0);
  border-color: rgba(217, 85, 99, 0.3);
  color: var(--app-danger, #d95563);
}
.option-letter { background: rgba(16, 39, 36, 0.06); color: var(--app-text-sub, #4d605b); }
.option.selected .option-letter,
.option.correct .option-letter { background: var(--app-primary, #0f766e); }
.option.wrong .option-letter { background: var(--app-danger, #d95563); }
.feedback { background: var(--page-accent-soft, rgba(15, 118, 110, 0.1)); border: 1px solid var(--page-accent-border, rgba(15, 118, 110, 0.28)); }
.feedback.bad { background: var(--app-danger-soft, #fbeef0); border-color: rgba(217, 85, 99, 0.26); }

/* 结果区 */
.stat-card {
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-lg, 22px);
  box-shadow: var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04));
}
.stat-card strong { font-size: 28px; font-weight: 750; letter-spacing: -0.03em; }
.panel-head h3,
.sheet-head h3 { font-size: 15px; font-weight: 700; letter-spacing: -0.02em; }
.review-tabs { background: rgba(16, 39, 36, 0.05); }
.review-tabs button.active { background: var(--app-surface, #fffdf8); color: var(--app-primary, #0f766e); }
.review-item {
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-md, 14px);
}
.review-item.s-wrong { background: rgba(217, 85, 99, 0.04); border-color: rgba(217, 85, 99, 0.22); }
.review-item.s-correct { background: var(--app-primary-soft, #e9f4f1); border-color: rgba(15, 118, 110, 0.18); }
</style>
