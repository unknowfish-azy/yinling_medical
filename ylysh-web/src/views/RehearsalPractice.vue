<template>
  <section class="rehearsal-page">
    <header class="rehearsal-head">
      <div>
        <h1>照护沟通演练</h1>
        <p>
          单人模式先练一句话术；数字人模式由「王秀兰」陪你多轮对话，
          可以直接说话、听她回应，每轮还会告诉你这句话哪里说得好、哪里可以换种说法。
        </p>
      </div>
      <el-button @click="router.push('/agent')">去问智能体</el-button>
    </header>

    <div v-if="loading" class="slot-empty">正在准备场景…</div>

    <!-- 场景没取到就别渲染练习区：current 是空对象，取 current.tips 会直接抛错 -->
    <div v-else-if="!scenes.length" class="slot-empty">
      场景暂时取不到，检查网络后再试一次。
      <el-button type="primary" plain @click="load">重新加载</el-button>
    </div>

    <template v-else>
      <div class="mode-row">
        <button type="button" class="mode-tab" :class="{ active: mode === 'solo' }" @click="switchMode('solo')">
          单人练习
        </button>
        <button type="button" class="mode-tab" :class="{ active: mode === 'digital' }" @click="switchMode('digital')">
          数字人陪练（推荐）
        </button>
        <span class="mode-hint">
          {{ mode === 'solo' ? '自己先措辞，适合提前打腹稿' : '和王秀兰当面说，支持语音对话' }}
        </span>
      </div>

      <!-- 单人模式也给出显眼的数字人入口，避免找不到「开始陪练」 -->
      <div v-if="mode === 'solo'" class="digital-banner">
        <div>
          <b>想直接开口练？</b>
          <span>数字人「王秀兰」已经在线，可以语音对话，{{ scenes.length }} 个场景随便挑。</span>
        </div>
        <el-button type="primary" @click="switchMode('digital')">去和数字人对话</el-button>
      </div>

      <!-- 场景按主题分组，场景多了也能快速找到 -->
      <div v-if="mode === 'solo' || !coachStarted" class="scene-groups">
        <div class="scene-groups-head">
          <span class="scene-groups-title">场景选择</span>
          <button type="button" class="scene-random" @click="randomScene">随机换一个</button>
        </div>
        <div v-for="group in sceneGroups" :key="group.name" class="scene-group">
          <span class="scene-group-label">{{ group.name }}</span>
          <div class="scene-row">
            <button v-for="scene in group.items" :key="scene.id" type="button" class="scene-tab"
                    :class="{ active: currentId === scene.id }" @click="selectScene(scene)">
              {{ scene.title }}
            </button>
          </div>
        </div>
      </div>

      <!-- ================= 单人练习 ================= -->
      <div v-if="mode === 'solo'" class="practice-grid">
        <div class="practice-main">
          <div class="scene-card">
            <div class="scene-label">场景 {{ currentIndex + 1 }}/{{ scenes.length }}</div>
            <h2>{{ current.title }}</h2>
            <p class="scene-situation">{{ current.situation }}</p>
            <div class="elder-bubble">
              <span class="elder-avatar">老人</span>
              <span>「{{ current.elderLine }}」</span>
            </div>
            <p class="scene-hint">练习要点：{{ current.tips.join('、') }}</p>
          </div>

          <div class="answer-card">
            <label class="answer-label">你想怎么跟她说？</label>
            <!-- 后端限 200 字：长段落能把每个正向词都塞一遍，评分就失去意义 -->
            <el-input v-model="answer" type="textarea" :rows="4" maxlength="200" show-word-limit
                      placeholder="用家里平时叫的称呼，说一句具体的话…" />
            <div class="answer-actions">
              <el-button v-if="speechSupported" :loading="listening" @click="startVoiceInput">
                {{ listening ? '正在听…' : '语音说' }}
              </el-button>
              <el-button type="primary" :loading="grading" :disabled="!answer.trim()" @click="grade">
                看看这条话术
              </el-button>
            </div>
          </div>

          <!-- 评分结果 -->
          <div v-if="result" class="result-card">
            <div class="result-head">
              <div class="score-circle" :class="scoreClass">
                <strong>{{ result.score }}</strong><span>分</span>
              </div>
              <div>
                <h3>{{ result.level }}</h3>
                <p>评分看的是表达方式，不是医学结论；这条只是练习参考。</p>
              </div>
            </div>
            <ul class="check-list">
              <li v-for="(check, i) in result.checks" :key="i" :class="check.passed ? 'pass' : 'fail'">
                <span class="check-icon">{{ check.passed ? '✓' : '×' }}</span>
                <span class="check-label">{{ check.label }}</span>
                <span v-if="!check.passed" class="check-advice">{{ check.advice }}</span>
              </li>
            </ul>
            <div v-if="result.bannedHits?.length" class="banned-box">
              命中禁用句式：{{ result.bannedHits.join('、') }}
              <em v-if="result.penalty">（扣 {{ result.penalty }} 分）</em>
            </div>
            <div class="sample-box">
              <span class="sample-label">参考说法</span>
              <p>{{ result.sample }}</p>
              <p v-if="result.sampleWhy" class="sample-why">{{ result.sampleWhy }}</p>
            </div>
            <p class="result-note">{{ result.note }}</p>
          </div>
        </div>

        <!-- 历史记录 -->
        <aside class="history-card">
          <h3>练习记录 <em>{{ history.length }}</em></h3>
          <p v-if="history.length >= 2" class="history-trend">
            最近 {{ Math.min(5, history.length) }} 次平均 {{ recentAverage }} 分 · 最新 {{ history[0].score }} 分
          </p>
          <p v-if="!history.length" class="history-empty">练过一次后，这里会留下你说的话和得分。</p>
          <div v-else class="history-list">
            <div
              v-for="(item, i) in history"
              :key="i"
              class="history-item"
              role="button"
              tabindex="0"
              @click="review(item)"
              @keydown.enter="review(item)"
              @keydown.space.prevent="review(item)"
            >
              <span class="history-top">
                <b>{{ item.sceneTitle }}</b>
                <em :class="item.score >= 85 ? 'good' : item.score >= 65 ? 'fair' : 'weak'">{{ item.score }}分</em>
                <button
                  type="button"
                  class="history-del"
                  title="删除这条记录"
                  aria-label="删除这条记录"
                  @click.stop="removeHistory(i)"
                  @keydown.stop
                >
                  ×
                </button>
              </span>
              <span class="history-text">{{ item.answer }}</span>
              <span class="history-time">{{ item.time }}</span>
            </div>
          </div>
          <el-button v-if="history.length" text class="history-clear" @click="clearHistory">清空记录</el-button>
        </aside>
      </div>

      <!-- ================= 数字人陪练 ================= -->
      <div v-else class="digital-wrap">
        <!-- 未开始：数字人介绍 -->
        <div v-if="!coachStarted" class="coach-intro">
          <div class="coach-hero">
            <AgentAvatar role="communicate" state="idle" :size="180" variant="full" label="王秀兰" />
            <div class="coach-intro-main">
              <h2>王秀兰 · 72 岁</h2>
              <p class="coach-role">数字人陪练 · {{ current.category }} · {{ current.title }}</p>
              <p class="coach-desc">{{ current.situation }}</p>
              <div class="elder-bubble">
                <span class="elder-avatar">老人</span>
                <span>「{{ current.elderLine }}」</span>
              </div>
              <div class="coach-actions">
                <el-button type="primary" size="large" @click="startCoach">开始和数字人对话</el-button>
                <span class="coach-hint">建议戴耳机，使用 Chrome / Edge；她会先开口，你也可以直接对着她说。</span>
              </div>
            </div>
          </div>
        </div>

        <!-- 对话中 -->
        <div v-else class="coach-room">
          <aside class="coach-side">
            <!-- 立体形象是实验档：默认仍用平面立绘，WebGL 不可用或加载失败自动退回 -->
            <Avatar3D
              v-if="avatar3d && !avatar3dUnsupported"
              :size="150"
              :state="avatarState"
              role="communicate"
              @unsupported="onAvatar3dUnsupported"
            />
            <AgentAvatar
              v-else
              role="communicate"
              :state="avatarState"
              :size="150"
              variant="full"
              label="王秀兰"
            />
            <h3>王秀兰</h3>
            <p class="coach-state">{{ avatarStateText }}</p>
            <div v-if="coachAttitude" class="coach-attitude" :class="'stage-' + coachAttitude.key">
              <div class="attitude-head">
                <span>她的态度</span>
                <strong>{{ coachAttitude.stage }}</strong>
              </div>
              <div class="attitude-bar"><i :style="{ width: coachAttitude.accept + '%' }"></i></div>
              <p class="attitude-hint">{{ coachAttitude.hint }}</p>
            </div>
            <div class="coach-side-actions">
              <el-switch v-model="readAloud" size="small" active-text="自动朗读" @change="onReadAloudChange" />
              <el-switch
                v-model="avatar3d"
                size="small"
                active-text="立体形象·实验"
                @change="onAvatar3dChange"
              />
            </div>
            <p v-if="avatar3d" class="coach-side-tip is-warn">
              立体模型还在打磨，五官与发型比平面立绘粗糙；设备不支持 WebGL 会自动换回平面。
            </p>
            <el-button size="small" class="coach-finish" @click="finishCoach">结束并复盘</el-button>
            <p class="coach-side-tip">点麦克风说话，识别完会自动发给她；说完可以随时结束复盘。</p>
          </aside>

          <div class="coach-main">
            <div ref="chatListRef" class="chat-list coach-chat">
              <div v-for="msg in coachMessages" :key="msg.id" class="chat-row" :class="msg.role">
                <div v-if="msg.role === 'coach'" class="chat-speaker">
                  <AgentAvatar role="communicate" state="idle" :size="22" label="王秀兰" :motion="false" />
                  <span>王秀兰</span>
                </div>
                <span v-else class="chat-role">我（照护者）</span>
                <div class="chat-bubble">{{ msg.content }}</div>
                <div v-if="msg.coach" class="coach-tip">
                  <span class="tip-score" :class="tipClass(msg.coach.score)">{{ msg.coach.score }} 分</span>
                  <span class="tip-label">教练提示</span>
                  <span v-if="msg.coach.failed?.length" class="tip-text">
                    可以再注意：{{ msg.coach.failed.join('、') }}
                  </span>
                  <span v-else class="tip-text is-good">这句话说得不错</span>
                  <span v-if="msg.coach.stage" class="tip-stage">她此刻：{{ msg.coach.stage }}</span>
                </div>
                <span class="chat-time">{{ msg.time }}</span>
              </div>
              <div v-if="coachLoading" class="chat-row coach">
                <span class="chat-speaker">王秀兰正在想…</span>
                <div class="chat-bubble typing"><i></i><i></i><i></i></div>
              </div>
            </div>

            <!-- 结束复盘 -->
            <div v-if="coachSummary" class="result-card">
              <div class="result-head">
                <div class="score-circle" :class="scoreClassOf(coachSummary.score)">
                  <strong>{{ coachSummary.score }}</strong><span>分</span>
                </div>
                <div>
                  <h3>{{ coachSummary.level }}</h3>
                  <p>本轮共 {{ coachSummary.rounds }} 句有效发言，结束时她的态度是「{{ coachSummary.stage }}」，
                    逐句看看哪里做得好、哪里可以换种说法。</p>
                </div>
              </div>
              <div v-for="(turn, i) in coachSummary.turns" :key="i" class="detail-item">
                <p class="detail-text">「{{ turn.content }}」<em>{{ turn.score }}分</em></p>
                <ul v-if="turn.failedItems.length" class="check-list">
                  <li v-for="(item, j) in turn.failedItems" :key="j" class="fail">
                    <span class="check-icon">×</span>
                    <span class="check-label">{{ item.label }}</span>
                    <span class="check-advice">{{ item.advice }}</span>
                  </li>
                </ul>
                <p v-else class="turn-good">这句话的称呼、情绪和提议都到位了。</p>
              </div>
              <div class="coach-summary-actions">
                <el-button type="primary" @click="restartCoach">再练一次</el-button>
                <el-button @click="switchMode('solo')">回到单人练习</el-button>
              </div>
            </div>

            <div v-if="!coachSummary" class="room-input">
              <el-input v-model="coachInput" type="textarea" :rows="2" maxlength="300" show-word-limit
                        placeholder="用家里平时叫的称呼，说一句具体的话…"
                        @keyup.ctrl.enter="sendCoachMessage" />
              <div class="answer-actions">
                <el-button v-if="speechSupported" :loading="listening" @click="toggleMic">
                  {{ listening ? '正在听…' : '按住说话' }}
                </el-button>
                <el-button type="primary" :loading="coachLoading" :disabled="!coachInput.trim()"
                           @click="sendCoachMessage">
                  发送
                </el-button>
                <span class="send-tip">语音对话 · Ctrl + Enter 发送</span>
              </div>
            </div>
          </div>
        </div>
      </div>
    </template>
  </section>
</template>

<script setup>
import { computed, defineAsyncComponent, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import AgentAvatar from '../components/AgentAvatar.vue'
// three.js 只给立体形象用，按需加载，别拖慢陪练页首屏
const Avatar3D = defineAsyncComponent(() => import('../components/Avatar3D.vue'))
import { synthesizeSpeech } from '../api/agent'
import { chatWithRehearsalCoach, getRehearsalScenes, gradeRehearsal } from '../api/home'
import { stopSpeak, useSpeech } from '../composables/useSpeech'
import { stopLipSync } from '../composables/useLipSync'
import { createSpeechQueue } from '../composables/useSpeechQueue'

const router = useRouter()
const HISTORY_KEY = 'ylysh-rehearsal-history'
const loading = ref(true)
const grading = ref(false)
const scenes = ref([])
const currentId = ref('')
const answer = ref('')
const result = ref(null)
const history = ref([])

// 数字人陪练
const mode = ref('digital')
const coachStarted = ref(false)
const coachMessages = ref([])
const coachInput = ref('')
const coachLoading = ref(false)
const coachSummary = ref(null)
const readAloud = ref(true)
const coachTalking = ref(false)
const avatar3d = ref(false)
const avatar3dUnsupported = ref(false)
const coachStage = ref('抵触')
const coachResistance = ref(82)
const chatListRef = ref(null)
let coachSeq = 1
/** 每次播报递增：旧的一次 await 回来时用它判断自己是否已经被打断 */
let coachSpeakSeq = 0

const ATTITUDE_KEYS = { 抵触: 'resistant', 动摇: 'wavering', 试探: 'testing', 松动: 'softening' }
const ATTITUDE_HINTS = {
  抵触: '光讲道理没用，先接住她的顾虑',
  动摇: '她听进去了，但还在挑毛病',
  试探: '她在验证你是不是真有安排',
  松动: '她快答应了，把条件说具体'
}

const current = computed(() => scenes.value.find((s) => s.id === currentId.value) || {})
const sceneGroups = computed(() => {
  const map = new Map()
  for (const scene of scenes.value) {
    const key = scene.category || '其他'
    if (!map.has(key)) map.set(key, [])
    map.get(key).push(scene)
  }
  return [...map.entries()].map(([name, items]) => ({ name, items }))
})
const currentIndex = computed(() => scenes.value.findIndex((s) => s.id === currentId.value))
const scoreClass = computed(() => scoreClassOf(result.value?.score || 0))
const recentAverage = computed(() => {
  const recent = history.value.slice(0, 5)
  if (!recent.length) return 0
  return Math.round(recent.reduce((sum, item) => sum + (item.score || 0), 0) / recent.length)
})
const avatarState = computed(() => {
  if (listening.value) return 'listening'
  if (coachLoading.value) return 'thinking'
  if (coachTalking.value || speaking.value) return 'speaking'
  return 'idle'
})
const avatarStateText = computed(() => ({
  idle: '在线，等你开口',
  listening: '正在听你说',
  thinking: '正在琢磨怎么回你',
  speaking: '正在说话'
}[avatarState.value] || '在线'))
const coachAttitude = computed(() => {
  if (!coachStarted.value || coachSummary.value) return null
  const stage = coachStage.value
  return {
    stage,
    key: ATTITUDE_KEYS[stage] || 'resistant',
    // 进度条显示「接受度」：抵触越低头，条越长
    accept: Math.max(0, Math.min(100, 100 - coachResistance.value)),
    hint: ATTITUDE_HINTS[stage] || ''
  }
})

const { supported: speechSupported, listening, speaking, speak, startVoiceInput } = useSpeech({
  onResult: (text, isFinal) => {
    if (mode.value === 'digital') {
      coachInput.value = text
      // 只把说完的整句自动发出去，避免把识别中的半句话发给数字人
      if (isFinal) {
        sendCoachMessage()
      }
    } else {
      answer.value = text
    }
  }
})

function scoreClassOf(score) {
  return score >= 85 ? 'good' : score >= 65 ? 'fair' : 'weak'
}

function tipClass(score) {
  return score >= 85 ? 'is-good' : score >= 65 ? 'is-fair' : 'is-weak'
}

function nowTime() {
  return new Date().toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })
}

function readHistory() {
  try {
    const parsed = JSON.parse(localStorage.getItem(HISTORY_KEY) || '[]')
    return Array.isArray(parsed) ? parsed : []
  } catch {
    return []
  }
}

function saveHistory() {
  try {
    localStorage.setItem(HISTORY_KEY, JSON.stringify(history.value.slice(0, 30)))
  } catch {
    // 隐私模式下不保存，不影响本次练习
  }
}

function selectScene(scene) {
  currentId.value = scene.id
  answer.value = ''
  result.value = null
}

function randomScene() {
  if (scenes.value.length < 2) {
    ElMessage.info('只有一个场景，先不换了')
    return
  }
  const pool = scenes.value.filter((scene) => scene.id !== currentId.value)
  const next = pool[Math.floor(Math.random() * pool.length)]
  if (next) selectScene(next)
}

function switchMode(next) {
  if (mode.value === 'digital' && next !== 'digital') {
    stopAllVoice()
  }
  mode.value = next
}

async function load() {
  loading.value = true
  try {
    const data = await getRehearsalScenes()
    scenes.value = data.items || []
    if (scenes.value.length) currentId.value = scenes.value[0].id
  } catch (error) {
    scenes.value = []
    ElMessage.error(error?.friendlyMessage || error?.message || '场景加载失败')
  } finally {
    loading.value = false
  }
}

async function grade() {
  grading.value = true
  try {
    const data = await gradeRehearsal(currentId.value, answer.value.trim())
    // 兜一层：后端正常会给 valid=false 的错误，但接口改动或代理层吞掉时
    // data.score 会是 undefined，页面就会显示「undefined 分」并写进历史
    if (typeof data.score !== 'number') {
      ElMessage.warning(data.reason || '这条话术暂时没法评分，换一句再试')
      return
    }
    result.value = data
    history.value.unshift({
      sceneId: currentId.value,
      sceneTitle: current.value.title,
      answer: answer.value.trim(),
      score: data.score,
      level: data.level,
      checks: data.checks,
      bannedHits: data.bannedHits || [],
      penalty: data.penalty || 0,
      sample: data.sample,
      sampleWhy: data.sampleWhy,
      time: new Date().toLocaleString('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' })
    })
    history.value = history.value.slice(0, 30)
    saveHistory()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || error?.message || '评分失败')
  } finally {
    grading.value = false
  }
}

function review(item) {
  const scene = scenes.value.find((s) => s.id === item.sceneId)
  if (!scene) {
    // 场景下线后旧记录还在本地：换场景回填会把 A 场景的评分显示在 B 场景下
    ElMessage.warning('这个练习场景已下线，记录仍保留在列表里')
    return
  }
  selectScene(scene)
  answer.value = item.answer
  // 历史条目已带上当时的逐条检查，回填后能看清哪里得分、哪里扣分
  result.value = item.checks
    ? {
        score: item.score,
        level: item.level,
        checks: item.checks,
        bannedHits: item.bannedHits || [],
        penalty: item.penalty || 0,
        sample: item.sample,
        sampleWhy: item.sampleWhy,
        note: '这是练习记录里的评分，可以接着改这句话再练一次'
      }
    : null
}

function clearHistory() {
  history.value = []
  saveHistory()
}

function removeHistory(index) {
  if (index < 0 || index >= history.value.length) return
  history.value.splice(index, 1)
  saveHistory()
}

// ---------------- 数字人陪练 ----------------

function startCoach() {
  if (!currentId.value) {
    ElMessage.warning('请先选择一个场景')
    return
  }
  coachSeq = 1
  coachSummary.value = null
  coachStarted.value = true
  coachStage.value = '抵触'
  coachResistance.value = 82
  coachMessages.value = [{
    id: coachSeq++,
    role: 'coach',
    content: current.value.elderLine,
    time: nowTime()
  }]
  speakAsCoach(current.value.elderLine)
  scrollChatToBottom()
}

async function sendCoachMessage() {
  const text = coachInput.value.trim()
  if (!text || coachLoading.value || !coachStarted.value) return
  if (coachSummary.value) {
    ElMessage.info('本轮已经结束，点「再练一次」继续')
    return
  }
  const historyPayload = coachMessages.value.map((msg) => ({
    role: msg.role === 'coach' ? 'assistant' : 'user',
    content: msg.content
  }))
  coachInput.value = ''
  coachMessages.value.push({ id: coachSeq++, role: 'user', content: text, time: nowTime() })
  coachLoading.value = true
  stopAllVoice()
  scrollChatToBottom()
  try {
    const data = await chatWithRehearsalCoach({
      sceneId: currentId.value,
      message: text,
      history: historyPayload
    })
    if (data.coach) {
      const lastUser = [...coachMessages.value].reverse().find((msg) => msg.role === 'user')
      const failedItems = (data.coach.checks || [])
        .filter((check) => !check.passed)
        .map((check) => ({ label: check.label, advice: check.advice }))
      if (lastUser) {
        lastUser.coach = {
          score: data.coach.score,
          failed: failedItems.map((item) => item.label),
          failedItems,
          stage: data.stage
        }
      }
    }
    // 她的态度会随整段对话累积移动，不是每句话单独决定
    if (typeof data.resistance === 'number') {
      coachResistance.value = data.resistance
      coachStage.value = data.stage || coachStage.value
    }
    coachMessages.value.push({
      id: coachSeq++,
      role: 'coach',
      content: data.reply,
      time: nowTime(),
      fallback: data.fallback
    })
    speakAsCoach(data.reply)
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || error?.message || '数字人暂时没有回应')
  } finally {
    coachLoading.value = false
    scrollChatToBottom()
  }
}

function finishCoach() {
  const turns = coachMessages.value.filter((msg) => msg.role === 'user' && msg.coach)
  if (!turns.length) {
    ElMessage.warning('至少说一句完整的话，再结束复盘')
    return
  }
  const total = turns.reduce((sum, msg) => sum + (msg.coach.score || 0), 0)
  const average = Math.round(total / turns.length)
  coachSummary.value = {
    score: average,
    level: average >= 85 ? '很好' : average >= 65 ? '还可以' : '建议再想想',
    stage: coachStage.value,
    rounds: turns.length,
    turns: turns.map((msg) => ({
      content: msg.content,
      score: msg.coach.score,
      failedItems: msg.coach.failedItems || []
    }))
  }
  stopAllVoice()
  scrollChatToBottom()
}

function restartCoach() {
  coachSummary.value = null
  coachStarted.value = false
  coachMessages.value = []
  coachInput.value = ''
  stopAllVoice()
}

function toggleMic() {
  if (!listening.value) {
    stopAllVoice()
  }
  startVoiceInput()
}

/** 分句流水播报：她开口的第一句不用等整段合成完 */
const coachQueue = createSpeechQueue({
  synthesize: (sentence) => synthesizeSpeech(sentence)
})

async function speakAsCoach(text) {
  if (!readAloud.value || !text) return
  const plain = String(text).replace(/[*#>`]/g, '').slice(0, 300)
  stopCoachAudio()
  // 打断后可能还有旧的一次 speakAsCoach 挂在 await 上：它回来时不能把
  // 新一轮的「正在说话」抹掉（否则嘴在动、旁边写着「在线，等你开口」）
  const seq = ++coachSpeakSeq
  coachTalking.value = true
  let played = false
  try {
    played = await coachQueue.enqueue(plain)
  } catch (error) {
    played = false
  }
  if (seq !== coachSpeakSeq) return
  coachTalking.value = false
  if (!played) {
    // 云端语音不可用：整段降级浏览器朗读，不打断对话
    // 王秀兰 72 岁：语速慢、声音沉，别和家庭端助手共用一个嗓子
    speak(plain, { rate: 0.86, pitch: 0.9 })
  }
}

function stopCoachAudio() {
  // 让在途的那次播报作废，避免它回来把状态改回去
  coachSpeakSeq += 1
  coachQueue.stop()
  coachTalking.value = false
  stopLipSync()
}

function stopAllVoice() {
  stopCoachAudio()
  stopSpeak()
}

function onAvatar3dChange(value) {
  if (value && avatar3dUnsupported.value) {
    avatar3d.value = false
    ElMessage.info('这台设备不支持立体渲染，继续用平面形象')
  }
}

function onAvatar3dUnsupported() {
  avatar3dUnsupported.value = true
  avatar3d.value = false
  ElMessage.info('这台设备不支持 WebGL，已换回平面形象')
}

function onReadAloudChange(value) {
  if (!value) {
    stopAllVoice()
  }
}

function scrollChatToBottom() {
  nextTick(() => {
    const el = chatListRef.value
    if (el) {
      el.scrollTop = el.scrollHeight
    }
  })
}

onMounted(() => {
  history.value = readHistory()
  load()
})

onBeforeUnmount(() => {
  stopAllVoice()
})
</script>

<style scoped>
.rehearsal-page { padding: 20px 24px 40px; display: flex; flex-direction: column; gap: 16px; }
.rehearsal-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; }
.rehearsal-head h1 { margin: 0 0 6px; font-size: 22px; color: var(--app-text); }
.rehearsal-head p { margin: 0; max-width: 760px; font-size: 13px; line-height: 1.7; color: var(--app-text-muted); }
.slot-empty { display: flex; flex-direction: column; align-items: center; gap: 14px; padding: 48px; text-align: center; color: #94a3b8; font-size: 13px; background: #fff; border-radius: 16px; }
.mode-row { display: flex; align-items: center; gap: 8px; }
.mode-tab { border: 1px solid var(--app-border); background: #fff; border-radius: 999px; padding: 7px 18px; font-size: 12.5px; color: var(--app-text-sub); cursor: pointer; }
.mode-tab.active { border-color: #0d9488; background: #f0fdfa; color: #0f766e; font-weight: 600; }
.mode-hint { font-size: 11.5px; color: #94a3b8; }
.digital-banner { display: flex; align-items: center; justify-content: space-between; gap: 14px; padding: 12px 16px; border-radius: 14px; background: #fff1f2; border: 1px solid #fecdd3; font-size: 12.5px; color: #9f1239; }
.digital-banner b { margin-right: 6px; }
.digital-banner span { color: #be123c; }
.scene-groups { display: flex; flex-direction: column; gap: 8px; }
.scene-group { display: flex; align-items: flex-start; gap: 8px; }
.scene-group-label { flex: none; width: 58px; padding-top: 8px; font-size: 11px; color: #94a3b8; }
.scene-row { display: flex; gap: 8px; flex-wrap: wrap; }
.scene-tab { border: 1px solid var(--app-border); background: #fff; border-radius: 999px; padding: 7px 16px; font-size: 12.5px; color: var(--app-text-sub); cursor: pointer; }
.scene-tab.active { border-color: #0d9488; background: #f0fdfa; color: #0f766e; font-weight: 600; }
.practice-grid { display: grid; grid-template-columns: minmax(0, 1fr) 280px; gap: 16px; align-items: start; }
.practice-main { display: flex; flex-direction: column; gap: 14px; }
.scene-card, .answer-card, .result-card, .history-card { background: #fff; border: 1px solid var(--app-border); border-radius: 16px; padding: 18px 20px; }
.scene-label { font-size: 11px; color: #0d9488; margin-bottom: 6px; }
.scene-card h2 { margin: 0 0 10px; font-size: 17px; color: var(--app-text); }
.scene-situation { margin: 0 0 12px; font-size: 13.5px; line-height: 1.7; color: var(--app-text-sub); }
.elder-bubble { display: flex; align-items: center; gap: 10px; background: var(--app-surface-2); border-radius: 12px; padding: 10px 14px; font-size: 13px; color: var(--app-text-sub); }
.elder-avatar { flex: none; font-size: 11px; padding: 3px 8px; background: var(--app-border); border-radius: 999px; color: var(--app-text-sub); }
.scene-hint { margin: 12px 0 0; font-size: 12px; color: #94a3b8; }
.answer-label { display: block; margin-bottom: 8px; font-size: 13px; font-weight: 600; color: var(--app-text); }
.answer-actions { display: flex; gap: 10px; margin-top: 12px; align-items: center; }
.result-head { display: flex; align-items: center; gap: 14px; }
.score-circle { flex: none; width: 62px; height: 62px; border-radius: 50%; display: flex; align-items: baseline; justify-content: center; gap: 2px; padding-top: 16px; background: var(--app-surface-2); color: var(--app-text-sub); }
.score-circle.good { background: #ccfbf1; color: #0f766e; }
.score-circle.fair { background: #fef3c7; color: #b45309; }
.score-circle.weak { background: #fee2e2; color: #b91c1c; }
.score-circle strong { font-size: 24px; }
.score-circle span { font-size: 11px; }
.result-head h3 { margin: 0 0 4px; font-size: 15px; color: var(--app-text); }
.result-head p { margin: 0; font-size: 12px; color: #94a3b8; }
.check-list { list-style: none; margin: 14px 0; padding: 0; display: flex; flex-direction: column; gap: 7px; }
.check-list li { display: flex; align-items: flex-start; gap: 8px; font-size: 12.5px; color: var(--app-text-sub); }
.check-icon { flex: none; width: 18px; height: 18px; border-radius: 50%; display: inline-flex; align-items: center; justify-content: center; font-size: 11px; color: #fff; }
.check-list li.pass .check-icon { background: #14b8a6; }
.check-list li.fail .check-icon { background: #f87171; }
.check-advice { color: #94a3b8; font-size: 11.5px; }
.sample-box { background: var(--app-surface-2); border-radius: 12px; padding: 12px 14px; }
.sample-label { font-size: 11px; color: #0d9488; }
.sample-box p { margin: 6px 0 0; font-size: 13px; line-height: 1.7; color: var(--app-text-sub); }
.sample-why { font-size: 11.5px !important; color: var(--app-text-muted) !important; }
.banned-box { margin-top: 12px; border-radius: 10px; padding: 9px 12px; background: #fef2f2; font-size: 12px; color: #b91c1c; }
.banned-box em { font-style: normal; color: #dc2626; }
.result-note { margin: 12px 0 0; font-size: 11px; color: #94a3b8; }
.history-card { position: sticky; top: 16px; }
.history-card h3 { margin: 0 0 12px; font-size: 13.5px; color: var(--app-text); }
.history-card h3 em { font-style: normal; color: #94a3b8; font-size: 11px; }
.history-trend { margin: -6px 0 10px; font-size: 11px; color: #0d9488; }
.history-empty { font-size: 12px; color: #94a3b8; line-height: 1.6; }
.history-list { display: flex; flex-direction: column; gap: 8px; }
.history-item { display: flex; flex-direction: column; gap: 4px; text-align: left; border: 1px solid #eef2f6; border-radius: 10px; padding: 9px 11px; background: #fcfdfe; cursor: pointer; }
.history-top { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.history-top b { font-size: 12px; color: var(--app-text); }
.history-top em { font-style: normal; font-size: 11px; }
.history-top em.good { color: #0f766e; }
.history-top em.fair { color: #b45309; }
.history-top em.weak { color: #b91c1c; }
.history-text { font-size: 11.5px; color: var(--app-text-sub); line-height: 1.5; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.history-time { font-size: 10px; color: #94a3b8; }
.history-clear { margin-top: 10px; }

/* ============ 数字人陪练 ============ */
.digital-wrap { display: flex; flex-direction: column; gap: 14px; }
.coach-intro { background: #fff; border: 1px solid var(--app-border); border-radius: 18px; padding: 24px; }
.coach-hero { display: flex; align-items: center; gap: 28px; }
.coach-intro-main { display: flex; flex-direction: column; gap: 10px; min-width: 0; }
.coach-intro-main h2 { margin: 0; font-size: 20px; color: var(--app-text); }
.coach-role { margin: 0; font-size: 12px; color: #be123c; }
.coach-desc { margin: 0; font-size: 13.5px; line-height: 1.7; color: var(--app-text-sub); max-width: 620px; }
.coach-actions { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; margin-top: 4px; }
.coach-hint { font-size: 11.5px; color: #94a3b8; }
.coach-room { display: grid; grid-template-columns: 220px minmax(0, 1fr); gap: 16px; align-items: start; }
.coach-side { position: sticky; top: 16px; background: #fff; border: 1px solid var(--app-border); border-radius: 16px; padding: 18px 16px; display: flex; flex-direction: column; align-items: center; gap: 8px; text-align: center; }
.coach-side h3 { margin: 2px 0 0; font-size: 15px; color: var(--app-text); }
.coach-state { margin: 0; font-size: 11.5px; color: #be123c; }
.coach-attitude { width: 100%; margin-top: 4px; padding: 8px 10px; border-radius: 10px; background: var(--app-surface-2); border: 1px solid var(--app-border); text-align: left; }
.attitude-head { display: flex; align-items: center; justify-content: space-between; font-size: 11px; color: var(--app-text-muted); }
.attitude-head strong { font-size: 12px; }
.attitude-bar { margin-top: 6px; height: 5px; border-radius: 999px; background: var(--app-border); overflow: hidden; }
.attitude-bar i { display: block; height: 100%; border-radius: 999px; background: #94a3b8; transition: width .45s ease, background .3s ease; }
.attitude-hint { margin: 6px 0 0; font-size: 10.5px; line-height: 1.5; color: #94a3b8; }
.coach-attitude.stage-resistant .attitude-head strong { color: #b91c1c; }
.coach-attitude.stage-resistant .attitude-bar i { background: #f87171; }
.coach-attitude.stage-wavering .attitude-head strong { color: #b45309; }
.coach-attitude.stage-wavering .attitude-bar i { background: #fbbf24; }
.coach-attitude.stage-testing .attitude-head strong { color: #0369a1; }
.coach-attitude.stage-testing .attitude-bar i { background: #38bdf8; }
.coach-attitude.stage-softening .attitude-head strong { color: #0f766e; }
.coach-attitude.stage-softening .attitude-bar i { background: #2dd4bf; }
.coach-side-actions { margin-top: 6px; display: flex; flex-direction: column; gap: 6px; align-items: flex-start; }
.coach-finish { width: 100%; margin-top: 4px; }
.coach-side-tip { margin: 4px 0 0; font-size: 11px; line-height: 1.6; color: #94a3b8; }
.coach-side-tip.is-warn { color: #b45309; }
.coach-main { background: #fff; border: 1px solid var(--app-border); border-radius: 16px; padding: 18px 20px; display: flex; flex-direction: column; gap: 14px; }
.coach-chat { max-height: 460px; }
.chat-list { display: flex; flex-direction: column; gap: 12px; max-height: 380px; overflow-y: auto; padding: 4px 2px; }
.chat-row { display: flex; flex-direction: column; gap: 3px; max-width: 78%; }
.chat-row.coach { align-self: flex-start; }
.chat-row.user { align-self: flex-end; align-items: flex-end; }
.chat-speaker { display: flex; align-items: center; gap: 6px; font-size: 10.5px; color: #94a3b8; }
.chat-role { font-size: 10.5px; color: #94a3b8; }
.chat-bubble { border-radius: 12px; padding: 9px 12px; font-size: 13px; line-height: 1.65; }
.chat-row.coach .chat-bubble { background: var(--app-surface-2); color: var(--app-text-sub); border-top-left-radius: 4px; }
.chat-row.user .chat-bubble { background: #0d9488; color: #fff; border-top-right-radius: 4px; }
.chat-time { font-size: 10px; color: #cbd5e1; }
.coach-tip { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; font-size: 11px; color: var(--app-text-muted); }
.tip-score { font-weight: 700; }
.tip-score.is-good { color: #0f766e; }
.tip-score.is-fair { color: #b45309; }
.tip-score.is-weak { color: #b91c1c; }
.tip-label { color: #be123c; }
.tip-text { color: #94a3b8; }
.tip-text.is-good { color: #0f766e; }
.tip-stage { margin-left: auto; color: #0ea5e9; }
.typing { display: flex; align-items: center; gap: 4px; }
.typing i { width: 5px; height: 5px; border-radius: 50%; background: #94a3b8; animation: coachTyping 1.2s infinite ease-in-out; }
.typing i:nth-child(2) { animation-delay: 0.15s; }
.typing i:nth-child(3) { animation-delay: 0.3s; }
@keyframes coachTyping {
  0%, 60%, 100% { opacity: 0.25; transform: translateY(0); }
  30% { opacity: 1; transform: translateY(-2px); }
}
.room-input { border-top: 1px dashed var(--app-border); padding-top: 12px; }
.send-tip { font-size: 11px; color: #cbd5e1; }
.detail-item { border-top: 1px dashed var(--app-border); padding-top: 10px; margin-top: 10px; }
.detail-text { margin: 0; font-size: 13px; color: var(--app-text-sub); line-height: 1.7; }
.detail-text em { font-style: normal; margin-left: 8px; font-size: 12px; color: #0f766e; }
.turn-good { margin: 8px 0 0; font-size: 11.5px; color: #0f766e; }
.coach-summary-actions { display: flex; gap: 10px; margin-top: 14px; }
@media (max-width: 980px) {
  .practice-grid { grid-template-columns: minmax(0, 1fr); }
  .history-card { position: static; }
  .rehearsal-head { flex-direction: column; }
  .coach-hero { flex-direction: column; align-items: flex-start; gap: 16px; }
  .coach-room { grid-template-columns: minmax(0, 1fr); }
  .coach-side { position: static; flex-direction: row; flex-wrap: wrap; justify-content: center; }
  .chat-row { max-width: 90%; }
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
.rehearsal-head h1 {
  font-size: 25px;
  font-weight: 750;
  letter-spacing: -0.03em;
  color: var(--app-text, #102724);
}
.rehearsal-head p { color: var(--app-text-sub, #4d605b); }

.slot-empty {
  padding: 44px 24px;
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-lg, 22px);
  box-shadow: var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04));
  color: var(--app-text-muted, #8a9a94);
}

.mode-tab,
.scene-tab {
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border-strong, rgba(16, 39, 36, 0.16));
  color: var(--app-text-sub, #4d605b);
}
.mode-tab.active,
.scene-tab.active {
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  color: var(--app-primary, #0f766e);
}
.mode-hint,
.scene-group-label { color: var(--app-text-muted, #8a9a94); }

/* 数字人入口：玫瑰红收敛为琥珀浅底 */
.digital-banner {
  background: var(--app-accent-soft, #fbf2e4);
  border: 1px solid rgba(217, 154, 78, 0.26);
  color: var(--app-text, #102724);
}
.digital-banner span { color: #8a5a1e; }

.scene-card,
.answer-card,
.result-card,
.history-card,
.coach-intro,
.coach-side,
.coach-main {
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-lg, 22px);
  box-shadow: var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04));
}
.scene-card h2 { font-size: 18px; font-weight: 700; letter-spacing: -0.02em; color: var(--app-text, #102724); }
.scene-label,
.sample-label { color: var(--app-primary, #0f766e); }
.scene-situation,
.coach-desc { color: var(--app-text-sub, #4d605b); }

.elder-bubble {
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-md, 14px);
  color: var(--app-text-sub, #4d605b);
}
.elder-avatar { background: var(--app-primary-soft, #e9f4f1); color: var(--app-primary, #0f766e); }
.answer-label { font-size: 13.5px; font-weight: 700; color: var(--app-text, #102724); }

.result-head h3 { font-size: 15px; font-weight: 700; letter-spacing: -0.015em; }
.score-circle { background: rgba(16, 39, 36, 0.06); color: var(--app-text-sub, #4d605b); }
.score-circle.good { background: var(--app-primary-soft, #e9f4f1); color: var(--app-primary, #0f766e); }
.score-circle.fair { background: var(--app-accent-soft, #fbf2e4); color: #8a5a1e; }
.score-circle.weak { background: var(--app-danger-soft, #fbeef0); color: var(--app-danger, #d95563); }
.sample-box {
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-md, 14px);
}
.banned-box {
  background: var(--app-danger-soft, #fbeef0);
  border: 1px solid rgba(217, 85, 99, 0.22);
  color: var(--app-danger, #d95563);
}
.banned-box em { color: var(--app-danger, #d95563); }

.history-card h3 { font-size: 14px; font-weight: 700; letter-spacing: -0.015em; }
.history-item {
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-md, 14px);
}
.history-item:hover { border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28)); transform: translateX(2px); }
.history-top b { font-weight: 700; color: var(--app-text, #102724); }

.coach-attitude {
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: var(--app-radius-md, 14px);
}
.chat-row.coach .chat-bubble { background: rgba(16, 39, 36, 0.055); color: var(--app-text-sub, #4d605b); }
.chat-row.user .chat-bubble { background: var(--app-primary, #0f766e); color: #ffffff; }
.room-input,
.detail-item { border-top: 1px solid var(--app-border, rgba(16, 39, 36, 0.09)); }

/* 场景头部：随机换一个 */
.scene-groups-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 0 2px 2px;
}
.scene-groups-title {
  font-size: 11.5px;
  color: var(--app-text-muted, #8a9a94);
}
.scene-random {
  border: 1px solid var(--app-border-strong, rgba(16, 39, 36, 0.16));
  background: var(--app-surface, #fffdf8);
  border-radius: 999px;
  padding: 4px 12px;
  font-size: 11.5px;
  color: var(--app-text-sub, #4d605b);
  cursor: pointer;
  transition: border-color 0.15s, color 0.15s, background 0.15s;
}
.scene-random:hover {
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
  color: var(--app-primary, #0f766e);
}
.scene-random:focus-visible {
  outline: 2px solid var(--page-accent-border, rgba(15, 118, 110, 0.28));
  outline-offset: 1px;
}

/* 历史记录单条删除 */
.history-top em { margin-left: auto; }
.history-del {
  flex: none;
  width: 18px;
  height: 18px;
  border: none;
  border-radius: 50%;
  background: transparent;
  color: var(--app-text-muted, #8a9a94);
  font-size: 14px;
  line-height: 1;
  cursor: pointer;
}
.history-del:hover {
  background: var(--app-danger-soft, #fbeef0);
  color: var(--app-danger, #d95563);
}
.history-del:focus-visible {
  outline: 2px solid rgba(217, 85, 99, 0.3);
  outline-offset: 1px;
}
.history-item:focus-visible {
  outline: 2px solid var(--page-accent-border, rgba(15, 118, 110, 0.28));
  outline-offset: 1px;
}
</style>
