<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { useElderStore } from '../stores/elder'
import {
  getCaregiverHistory,
  getCaregiverQuestions,
  submitCaregiverAssessment
} from '../api/familyExt'

const { elders, activeElderId, activeElder, setActiveElder } = useElderStore()

const loading = ref(true)
const submitting = ref(false)
const questions = ref([])
const options = ref([
  { value: 0, label: '从不' },
  { value: 1, label: '偶尔' },
  { value: 2, label: '有时' },
  { value: 3, label: '经常' },
  { value: 4, label: '几乎总是' }
])
const disclaimer = ref('本评估用于提示照护压力与分工建议，不是临床诊断。')
const answers = ref([])
const result = ref(null)
const history = ref([])

const selected = computed({
  get: () => (activeElderId.value ? String(activeElderId.value) : ''),
  set: (value) => setActiveElder(Number(value))
})

const elderOptions = computed(() =>
  elders.value.map((elder) => ({ id: String(elder.id), label: elder.name || `老人${elder.id}` }))
)

const answered = computed(() => answers.value.filter((item) => item !== null && item !== undefined).length)
const total = computed(() => questions.value.length || 12)
const canSubmit = computed(() => answered.value === total.value)

const ringStyle = computed(() => {
  if (!result.value) return {}
  const ratio = Math.min(1, Math.max(0, result.value.score / 48))
  const color = result.value.level === 'high'
    ? '#b91c1c'
    : result.value.level === 'moderate'
      ? '#d9822b'
      : result.value.level === 'mild'
        ? '#b45309'
        : '#0f766e'
  return {
    background: `conic-gradient(${color} ${ratio * 360}deg, rgba(15, 118, 110, 0.1) 0deg)`
  }
})

const trendBars = computed(() => {
  const list = [...history.value].reverse().slice(-10)
  return list.map((item) => ({
    ...item,
    height: Math.max(6, Math.min(100, (Number(item.score) / 48) * 100))
  }))
})

function levelClass(level) {
  return `level-${level || 'low'}`
}

let questionsSeq = 0
let historySeq = 0
const questionsFailed = ref(false)

async function loadQuestions() {
  const seq = ++questionsSeq
  try {
    const data = await getCaregiverQuestions()
    if (seq !== questionsSeq) return
    questionsFailed.value = false
    questions.value = Array.isArray(data.questions) ? data.questions : []
    if (Array.isArray(data.options) && data.options.length) options.value = data.options
    if (data.disclaimer) disclaimer.value = data.disclaimer
    answers.value = new Array(questions.value.length).fill(null)
  } catch (error) {
    if (seq !== questionsSeq) return
    // 失败时不能一直显示「加载中」，要给出可重试的失败态
    questionsFailed.value = true
    questions.value = []
    ElMessage.error(error?.friendlyMessage || '量表加载失败，请稍后重试')
  }
}

async function loadHistory() {
  const elderId = activeElderId.value || null
  const seq = ++historySeq
  try {
    const list = await getCaregiverHistory({ elderId, limit: 10 })
    if (seq !== historySeq) return
    history.value = list
  } catch {
    if (seq !== historySeq) return
    history.value = []
  }
}

async function loadAll() {
  loading.value = true
  result.value = null
  await Promise.all([loadQuestions(), loadHistory()])
  loading.value = false
}

async function submit() {
  if (!canSubmit.value) {
    ElMessage.warning(`还有 ${total.value - answered.value} 道题未回答`)
    return
  }
  submitting.value = true
  try {
    result.value = await submitCaregiverAssessment({
      elderId: activeElderId.value || null,
      answers: answers.value
    })
    ElMessage.success('评估已保存')
    await loadHistory()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '提交失败，请稍后重试')
  } finally {
    submitting.value = false
  }
}

function restart() {
  answers.value = new Array(questions.value.length).fill(null)
  result.value = null
}

function viewHistory(item) {
  result.value = item
}

watch(activeElderId, () => {
  // 切换照护对象后旧结果不再适用，先清空再重新拉取
  history.value = []
  result.value = null
  loadAll()
})
onMounted(loadAll)
</script>

<template>
  <div v-loading="loading" class="page caregiver-page">
    <div class="page-header">
      <div>
        <h2>照护者支持</h2>
        <p class="sub">
          照顾老人的人也需要被照顾。用 12 道题看看自己最近的负担，结果会给出可执行的分工与喘息建议，
          只对您本人可见，不向其他家庭成员公开。
        </p>
      </div>
      <div class="actions">
        <el-select v-model="selected" placeholder="选择老人（可选）" style="width: 160px" :disabled="!elderOptions.length">
          <el-option v-for="item in elderOptions" :key="item.id" :label="item.label" :value="item.id" />
        </el-select>
      </div>
    </div>

    <div class="caregiver-grid">
      <el-card shadow="never" class="quiz-card">
        <div class="panel-head">
          <div>
            <span class="panel-title">Zarit 照护负担简版</span>
            <span class="panel-sub">已答 {{ answered }} / {{ total }}</span>
          </div>
          <span v-if="activeElder" class="elder-chip">{{ activeElder.name }}</span>
        </div>

        <div v-if="questionsFailed" class="empty">
          量表加载失败。
          <el-button link type="primary" @click="loadQuestions">重新加载</el-button>
        </div>
        <div v-else-if="!questions.length" class="empty">量表加载中…</div>
        <div v-else class="question-list">
          <div v-for="(question, index) in questions" :key="index" class="question">
            <div class="question-title">
              <span class="question-no">{{ index + 1 }}</span>
              <span>{{ question }}</span>
            </div>
            <el-radio-group v-model="answers[index]" class="option-row">
              <el-radio-button v-for="option in options" :key="option.value" :value="option.value">
                {{ option.label }}
              </el-radio-button>
            </el-radio-group>
          </div>
        </div>

        <div class="quiz-actions">
          <el-button type="primary" size="large" :loading="submitting" :disabled="!questions.length" @click="submit">
            查看我的负担评估
          </el-button>
          <el-button text @click="restart">重新填写</el-button>
        </div>
        <p class="disclaimer">{{ disclaimer }}</p>
      </el-card>

      <div class="side">
        <el-card shadow="never" class="result-card">
          <template v-if="result">
            <div class="result-head">
              <div class="score-ring" :style="ringStyle">
                <div class="score-inner">
                  <span class="score-num">{{ result.score }}</span>
                  <span class="score-total">/ 48</span>
                </div>
              </div>
              <div class="result-meta">
                <span class="result-level" :class="levelClass(result.level)">{{ result.levelText }}</span>
                <span class="result-time">{{ result.createdAt || '刚刚' }}</span>
                <span v-if="result.elderName" class="result-elder">照护对象：{{ result.elderName }}</span>
              </div>
            </div>

            <div class="suggestion-block">
              <div class="suggestion-title">可以这样做</div>
              <ul class="suggestion-list">
                <li v-for="(text, index) in result.suggestions" :key="index">{{ text }}</li>
              </ul>
            </div>

            <el-button v-if="result.id && !submitting" class="again-btn" text @click="restart">
              重新评估
            </el-button>
          </template>

          <template v-else>
            <div class="result-placeholder">
              <div class="placeholder-ring"></div>
              <p class="placeholder-title">填完 12 道题后，这里显示负担分与建议</p>
              <p class="placeholder-sub">
                分数越高表示照护压力越明显。中度及以上会建议尽快与家人分工，并联系社区医生了解喘息服务。
              </p>
            </div>
          </template>
        </el-card>

        <el-card shadow="never" class="history-card">
          <div class="panel-head">
            <div>
              <span class="panel-title">我的评估趋势</span>
              <span class="panel-sub">最近 {{ trendBars.length }} 次</span>
            </div>
          </div>

          <div v-if="!trendBars.length" class="empty small">还没有历史评估。</div>
          <template v-else>
            <div class="trend">
              <button
                v-for="item in trendBars"
                :key="item.id"
                type="button"
                class="trend-bar"
                :class="levelClass(item.level)"
                :style="{ height: item.height + '%' }"
                :title="`${item.createdAt} · ${item.score} 分 · ${item.levelText}`"
                @click="viewHistory(item)"
              ></button>
            </div>
            <ul class="history-list">
              <li v-for="item in history.slice(0, 5)" :key="item.id" class="history-row" @click="viewHistory(item)">
                <span class="history-time">{{ item.createdAt }}</span>
                <span class="history-score" :class="levelClass(item.level)">{{ item.score }} 分</span>
                <span class="history-level">{{ item.levelText }}</span>
              </li>
            </ul>
          </template>
        </el-card>
      </div>
    </div>

    <p class="foot-note">
      如果照护压力已经影响到睡眠、情绪或身体健康，请尽快联系社区医生或拨打心理援助热线，不要独自硬扛。
    </p>
  </div>
</template>

<style scoped>
.caregiver-page {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.caregiver-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.1fr) minmax(0, 0.9fr);
  gap: 14px;
  align-items: start;
}

.quiz-card,
.result-card,
.history-card {
  border-radius: var(--app-radius-md, 14px);
}

.panel-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 12px;
}

.panel-title {
  font-size: 14px;
  font-weight: 650;
  color: var(--app-text, #1f2f2b);
}

.panel-sub {
  margin-left: 8px;
  font-size: 11.5px;
  color: var(--app-text-sub, #7b8c87);
}

.elder-chip {
  padding: 3px 10px;
  border-radius: 999px;
  background: rgba(15, 118, 110, 0.09);
  color: #0f766e;
  font-size: 11.5px;
}

.question-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.question {
  padding: 12px 0;
  border-bottom: 1px dashed var(--app-border, #eef3f1);
}

.question:last-child {
  border-bottom: none;
}

.question-title {
  display: flex;
  gap: 8px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--app-text, #1f2f2b);
}

.question-no {
  flex: none;
  width: 20px;
  height: 20px;
  border-radius: 50%;
  background: rgba(15, 118, 110, 0.09);
  color: #0f766e;
  font-size: 11px;
  font-weight: 650;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.option-row {
  margin: 8px 0 0 28px;
}

@media (max-width: 620px) {
  .option-row {
    margin-left: 0;
    flex-wrap: wrap;
  }
}

.quiz-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 16px;
}

.disclaimer {
  margin: 10px 0 0;
  font-size: 11px;
  color: var(--app-text-sub, #8a9a95);
  line-height: 1.6;
}

.side {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.result-head {
  display: flex;
  align-items: center;
  gap: 16px;
}

.score-ring {
  flex: none;
  width: 104px;
  height: 104px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
}

.score-inner {
  width: 82px;
  height: 82px;
  border-radius: 50%;
  background: var(--app-card, #fffdf8);
  display: flex;
  align-items: baseline;
  justify-content: center;
  padding-top: 26px;
  box-sizing: border-box;
}

.score-num {
  font-size: 26px;
  font-weight: 750;
  color: var(--app-text, #1f2f2b);
  font-variant-numeric: tabular-nums;
}

.score-total {
  font-size: 11px;
  color: var(--app-text-sub, #8a9a95);
}

.result-meta {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.result-level {
  font-size: 17px;
  font-weight: 700;
}

.level-low { color: #0f766e; }
.level-mild { color: #b45309; }
.level-moderate { color: #d9822b; }
.level-high { color: #b91c1c; }

.result-time,
.result-elder {
  font-size: 11.5px;
  color: var(--app-text-sub, #7b8c87);
}

.suggestion-block {
  margin-top: 14px;
  padding: 12px 14px;
  border-radius: 12px;
  background: rgba(15, 118, 110, 0.05);
}

.suggestion-title {
  font-size: 12px;
  font-weight: 650;
  color: var(--app-text, #1f2f2b);
  margin-bottom: 6px;
}

.suggestion-list {
  margin: 0;
  padding-left: 18px;
  font-size: 12.5px;
  line-height: 1.8;
  color: var(--app-text-sub, #4d605b);
}

.again-btn {
  margin-top: 8px;
}

.result-placeholder {
  padding: 26px 10px 18px;
  text-align: center;
}

.placeholder-ring {
  width: 96px;
  height: 96px;
  margin: 0 auto 14px;
  border-radius: 50%;
  border: 10px solid rgba(15, 118, 110, 0.1);
}

.placeholder-title {
  margin: 0;
  font-size: 13.5px;
  font-weight: 600;
  color: var(--app-text, #1f2f2b);
}

.placeholder-sub {
  margin: 8px auto 0;
  max-width: 300px;
  font-size: 11.5px;
  line-height: 1.75;
  color: var(--app-text-sub, #7b8c87);
}

.trend {
  display: flex;
  align-items: flex-end;
  gap: 8px;
  height: 96px;
  padding: 8px 4px 0;
  border-bottom: 1px solid var(--app-border, #e3ebe8);
}

.trend-bar {
  flex: 1;
  min-height: 6px;
  border: none;
  border-radius: 6px 6px 0 0;
  background: currentColor;
  opacity: 0.8;
  cursor: pointer;
  transition: opacity 0.18s ease, transform 0.18s ease;
}

.trend-bar:hover {
  opacity: 1;
  transform: translateY(-2px);
}

.history-list {
  margin: 10px 0 0;
  padding: 0;
  list-style: none;
}

.history-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 7px 2px;
  border-bottom: 1px dashed var(--app-border, #eef3f1);
  font-size: 12px;
  cursor: pointer;
}

.history-row:hover {
  background: rgba(15, 118, 110, 0.03);
}

.history-time {
  flex: 1;
  color: var(--app-text-sub, #7b8c87);
}

.history-score {
  font-weight: 650;
}

.history-level {
  color: var(--app-text-sub, #7b8c87);
}

.empty {
  padding: 34px 8px;
  text-align: center;
  font-size: 12.5px;
  color: var(--app-text-sub, #7b8c87);
}

.empty.small {
  padding: 18px 8px;
}

.foot-note {
  margin: 0;
  font-size: 11.5px;
  color: var(--app-text-sub, #7b8c87);
  text-align: center;
}

@media (max-width: 1000px) {
  .caregiver-grid {
    grid-template-columns: 1fr;
  }
}
</style>
