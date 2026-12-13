<script setup>
/**
 * 灵犀数字人工作室（/digital-human/studio）
 *
 * 定位：数字人的「制作台」而不是老人端页面——左侧选角色 / 动作 / 场景，
 * 中间是唯一的 3D 预览区，右侧调表情与材质，底部是播放、语音、截图、镜头、设置。
 * 布局按评审图（工作台版式）落地：功能按钮围绕预览区排布，不让按钮压到人物身上。
 *
 * 全部能力落在既有 Vue 3 + Three.js 架构内：
 * - 场景：scene-config.json 的 studioTech / studioRoom / studioSeat（程序化几何 + 灯光）；
 * - 外观：AppearanceController（肤色 / 发色 / 服装配色 / 发型显隐 / 身高体型）；
 * - 表情与动作：FaceController 与模型自带 10 段 clip。
 *
 * 诚实边界：guardian-b 没有脸型与五官的形态键，本页做的是「外观参数」而非真正捏脸，
 * 真正的脸型捏合需要 VRM 资产 + three-vrm，不在本轮范围。
 */
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import GuardianTwinScene from '../components/GuardianTwinScene.vue'
import { useSpeech } from '../composables/useSpeech'
import { APPEARANCE_PRESETS, HAIR_STYLES } from '../three/guardianTwin/appearanceController'

const twinRef = ref(null)
const ready = ref(false)
const loading = ref(true)
const progress = ref(0)
const unsupported = ref('')
const clips = ref([])

/* ---------------- 场景 ---------------- */
const SCENES = [
  { key: 'studioTech', label: '科技舞台', note: '网格 / 全息环 / 粒子' },
  { key: 'studioRoom', label: '暖光客厅', note: '书架 / 沙发 / 窗光' },
  { key: 'studioSeat', label: '对话坐姿', note: '书桌近景 / 坐姿构图' }
]
const scene = ref('studioTech')
const sceneNote = ref(SCENES[0].note)

/* ---------------- 动作 ---------------- */
const ACTIONS = [
  { key: 'idle', label: '待机' },
  { key: 'greet', label: '挥手' },
  { key: 'listen', label: '聆听' },
  { key: 'nod', label: '点头' },
  { key: 'speak', label: '播报' },
  { key: 'think', label: '思考' },
  { key: 'care', label: '关切' }
]
const actionKey = ref('idle')

/* ---------------- 表情 ---------------- */
const EXPRESSIONS = [
  { key: 'neutral', label: '自然' },
  { key: 'smile', label: '微笑' },
  { key: 'surprise', label: '惊讶' },
  { key: 'listening', label: '倾听', state: 'listening' },
  { key: 'concerned', label: '关切' },
  { key: 'happy', label: '开心' }
]
const expressionKey = ref('neutral')

/* ---------------- 材质 / 外观 ---------------- */
const MATERIAL_TABS = [
  { key: 'skin', label: '皮肤' },
  { key: 'hair', label: '头发' },
  { key: 'outfit', label: '服装' }
]
const materialTab = ref('skin')
const appearance = reactive({
  skin: '#ffffff',
  hair: '#ffffff',
  outfit: '#ffffff',
  hairStyle: 'full',
  height: 1,
  build: 1
})
const presets = computed(() => APPEARANCE_PRESETS[materialTab.value] || [])
const activeColor = computed(() => appearance[materialTab.value])
const showHairStyles = computed(() => materialTab.value === 'hair')

/* ---------------- 面板开关 ---------------- */
const infoOpen = ref(false)
const voiceOpen = ref(false)
const settingsOpen = ref(false)
const info = reactive({ bones: 0, morphs: 0, clips: 0, source: 'default' })

/* ---------------- 语音测试（浏览器 TTS + 口型包络） ---------------- */
const ttsText = ref('您好，我是灵犀守护的数字伙伴。今天记得按时服药，有不舒服随时叫我。')
const { speaking, speak, stopSpeak } = useSpeech()

watch(speaking, (on) => {
  twinRef.value?.setState({ character: { state: on ? 'speaking' : 'idle' } })
})

/* ---------------- 播放状态 ---------------- */
const playback = computed(() => twinRef.value?.state?.playback || {})
const statusText = computed(() => {
  if (unsupported.value) return '3D 不可用'
  if (loading.value) return `加载中 ${progress.value}%`
  return ready.value ? '场景就绪' : '等待加载'
})

/* ---------------- 事件 ---------------- */
function onReady(payload) {
  ready.value = true
  loading.value = false
  unsupported.value = ''
  clips.value = payload?.clips || []
  // 就绪后把当前外观参数重新落一次，避免默认值以外的手动设置丢失
  twinRef.value?.setAppearance?.({ ...appearance })
  refreshInfo()
}

function onUnsupported(message) {
  ready.value = false
  loading.value = false
  unsupported.value = message || '3D 场景加载失败'
}

function onLoading(value) {
  loading.value = value
}

function onProgress(value) {
  progress.value = value
}

function refreshInfo() {
  const rig = twinRef.value?.getRigInfo?.()
  const face = twinRef.value?.getFaceState?.()
  info.bones = rig?.joints || 0
  info.morphs = face?.available?.length || 0
  info.clips = clips.value.length
  info.source = twinRef.value?.state?.sceneConfigSource || 'default'
}

function switchScene(item) {
  scene.value = item.key
  sceneNote.value = item.note
}

/* ---------------- 动作 / 表情 ---------------- */
function applyAction(item) {
  actionKey.value = item.key
  const view = twinRef.value
  if (!view) return
  if (item.key === 'greet' || item.key === 'nod') {
    view.playAnimationSequence([item.key === 'greet' ? 'Greet' : 'Nod'])
    return
  }
  const stateMap = {
    idle: 'idle',
    listen: 'listening',
    speak: 'speaking',
    think: 'thinking',
    care: 'concerned'
  }
  view.setState({ character: { state: stateMap[item.key] || 'idle' } })
}

function applyExpression(item) {
  expressionKey.value = item.key
  const view = twinRef.value
  if (!view) return
  view.setState({ character: { state: item.state || 'idle' } })
  view.setExpression(item.key === 'listening' ? 'neutral' : item.key)
}

/* ---------------- 外观 ---------------- */
function applyColor(color) {
  const key = materialTab.value
  appearance[key] = color
  twinRef.value?.setAppearance?.({ [key]: color })
}

function applyHairStyle(style) {
  appearance.hairStyle = style.key
  twinRef.value?.setAppearance?.({ hairStyle: style.key })
}

function onHeight(event) {
  const value = Number(event.target.value)
  appearance.height = value
  twinRef.value?.setAppearance?.({ height: value })
}

function onBuild(event) {
  const value = Number(event.target.value)
  appearance.build = value
  twinRef.value?.setAppearance?.({ build: value })
}

function resetLook() {
  Object.assign(appearance, {
    skin: '#ffffff',
    hair: '#ffffff',
    outfit: '#ffffff',
    hairStyle: 'full',
    height: 1,
    build: 1
  })
  twinRef.value?.resetAppearance?.()
  ElMessage.success('已恢复默认外观')
}

/* ---------------- 底部控制 ---------------- */
function togglePlay() {
  twinRef.value?.toggleAnimation?.()
}

function toggleVoice() {
  voiceOpen.value = !voiceOpen.value
  if (!voiceOpen.value) stopSpeak()
}

function playTts() {
  if (!ttsText.value.trim()) return
  speak(ttsText.value)
}

function stopTts() {
  stopSpeak()
  twinRef.value?.setState({ character: { state: 'idle' } })
}

function shot() {
  const url = twinRef.value?.captureFrame?.()
  if (!url) {
    ElMessage.warning('画面还没准备好，请稍后再试')
    return
  }
  const link = document.createElement('a')
  link.href = url
  link.download = `lingxi-studio-${Date.now()}.png`
  link.click()
  ElMessage.success('已保存当前画面')
}

function toggleRotate() {
  twinRef.value?.toggleRotate?.()
}

function resetCamera() {
  twinRef.value?.resetView?.()
}

function toggleSettings() {
  settingsOpen.value = !settingsOpen.value
  if (settingsOpen.value) refreshInfo()
}
</script>

<template>
  <main class="studio">
    <header class="bar">
      <div class="bar-title">
        <p class="eyebrow">LINGXI DIGITAL HUMAN STUDIO</p>
        <h1>灵犀数字人工作室</h1>
      </div>
      <div class="bar-right">
        <span class="chip" :class="{ ok: ready, warn: !!unsupported }">{{ statusText }}</span>
        <router-link class="link" to="/guardian">返回守护空间</router-link>
      </div>
    </header>

    <section class="grid">
      <aside class="panel">
        <div class="group">
          <h2>角色</h2>
          <button class="row" :class="{ active: infoOpen }" @click="infoOpen = !infoOpen; refreshInfo()">
            人物信息
          </button>
          <button class="row" @click="materialTab = 'skin'; settingsOpen = true">外观切换</button>
          <button class="row" :class="{ active: materialTab === 'outfit' }" @click="materialTab = 'outfit'">
            服装
          </button>
          <button class="row" :class="{ active: materialTab === 'hair' }" @click="materialTab = 'hair'">
            发型
          </button>
        </div>

        <div class="group">
          <h2>动作</h2>
          <button
            v-for="item in ACTIONS"
            :key="item.key"
            class="row"
            :class="{ active: actionKey === item.key }"
            @click="applyAction(item)"
          >
            {{ item.label }}
          </button>
        </div>

        <div class="group">
          <h2>场景</h2>
          <button
            v-for="item in SCENES"
            :key="item.key"
            class="row scene"
            :class="{ active: scene === item.key }"
            @click="switchScene(item)"
          >
            <span>{{ item.label }}</span>
            <small>{{ item.note }}</small>
          </button>
        </div>
      </aside>

      <div class="stage-wrap">
        <GuardianTwinScene
          ref="twinRef"
          class="stage"
          :scene="scene"
          @ready="onReady"
          @unsupported="onUnsupported"
          @loading="onLoading"
          @progress="onProgress"
        />

        <div class="stage-caption">
          <strong>3D 角色预览区</strong>
          <span>{{ sceneNote }} · 拖拽旋转 · 滚轮缩放 · 表情与动作实时生效</span>
        </div>

        <div v-if="infoOpen" class="info-card">
          <header>
            <span>人物信息</span>
            <button aria-label="关闭" @click="infoOpen = false">×</button>
          </header>
          <dl>
            <div><dt>模型</dt><dd>guardian-b.min.glb</dd></div>
            <div><dt>骨骼</dt><dd>{{ info.bones || '—' }}</dd></div>
            <div><dt>形态键</dt><dd>{{ info.morphs || '—' }}</dd></div>
            <div><dt>动画</dt><dd>{{ info.clips || '—' }}</dd></div>
            <div><dt>场景配置</dt><dd>{{ info.source === 'file' ? 'scene-config.json' : '内置默认' }}</dd></div>
          </dl>
          <p>脸型捏合需要 VRM 资产，本页提供的是肤色 / 发色 / 服装 / 发型 / 体型参数。</p>
        </div>

        <p v-if="unsupported" class="stage-error">{{ unsupported }}</p>
      </div>

      <aside class="panel">
        <div class="group">
          <h2>表情</h2>
          <button
            v-for="item in EXPRESSIONS"
            :key="item.key"
            class="row"
            :class="{ active: expressionKey === item.key }"
            @click="applyExpression(item)"
          >
            {{ item.label }}
          </button>
        </div>

        <div class="group">
          <h2>材质</h2>
          <div class="tabs">
            <button
              v-for="tab in MATERIAL_TABS"
              :key="tab.key"
              :class="{ active: materialTab === tab.key }"
              @click="materialTab = tab.key"
            >
              {{ tab.label }}
            </button>
          </div>
          <div class="swatches">
            <button
              v-for="preset in presets"
              :key="preset.key"
              class="swatch"
              :class="{ active: activeColor === preset.color }"
              :style="{ background: preset.color }"
              :title="preset.label"
              :aria-label="preset.label"
              @click="applyColor(preset.color)"
            />
          </div>
          <div v-if="showHairStyles" class="styles">
            <button
              v-for="style in HAIR_STYLES"
              :key="style.key"
              :class="{ active: appearance.hairStyle === style.key }"
              @click="applyHairStyle(style)"
            >
              {{ style.label }}
            </button>
          </div>
          <p class="hint">配色按贴图乘子生效，保持原色即为模型默认外观。</p>
        </div>
      </aside>
    </section>

    <footer class="dock">
      <div class="dock-buttons">
        <button class="dock-btn" :title="playback.paused ? '继续播放' : '暂停'" @click="togglePlay">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6">
            <template v-if="playback.paused">
              <path d="M8 5l11 7-11 7z" fill="currentColor" stroke="none" />
            </template>
            <template v-else>
              <path d="M9 5v14M15 5v14" stroke-linecap="round" />
            </template>
          </svg>
          <span>播放控制</span>
        </button>

        <button class="dock-btn" :class="{ active: voiceOpen }" @click="toggleVoice">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6">
            <rect x="9" y="3" width="6" height="11" rx="3" />
            <path d="M5 11a7 7 0 0 0 14 0M12 18v3" stroke-linecap="round" />
          </svg>
          <span>语音测试</span>
        </button>

        <button class="dock-btn" @click="shot">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6">
            <path d="M3 8h3l2-2h8l2 2h3v11H3z" stroke-linejoin="round" />
            <circle cx="12" cy="13" r="3.4" />
          </svg>
          <span>截图</span>
        </button>

        <button class="dock-btn" @click="toggleRotate">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6">
            <path d="M20 12a8 8 0 1 1-2.6-5.9" stroke-linecap="round" />
            <path d="M20 4v5h-5" stroke-linecap="round" stroke-linejoin="round" />
          </svg>
          <span>镜头</span>
        </button>

        <button class="dock-btn" :class="{ active: settingsOpen }" @click="toggleSettings">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6">
            <circle cx="12" cy="12" r="3" />
            <path d="M12 3v2.4M12 18.6V21M4.2 7.5l2 1.2M17.8 15.3l2 1.2M4.2 16.5l2-1.2M17.8 8.7l2-1.2" stroke-linecap="round" />
          </svg>
          <span>设置</span>
        </button>
      </div>

      <div class="play-line">
        <span class="clip">{{ playback.clip || '未播放' }}</span>
        <div class="track"><i :style="{ width: `${Math.round((playback.progress || 0) * 100)}%` }" /></div>
        <span class="clip">{{ playback.paused ? '已暂停' : playback.playing ? '播放中' : '待机' }}</span>
      </div>

      <p class="dock-hint">播放控制 · 语音测试 · 截图 · 镜头 · 设置</p>

      <div v-if="voiceOpen" class="drawer">
        <textarea v-model="ttsText" rows="2" placeholder="输入要播报的文本，用于校验口型与停顿" />
        <button class="primary" @click="playTts">开始播报</button>
        <button class="ghost" @click="stopTts">停止</button>
      </div>

      <div v-if="settingsOpen" class="drawer settings">
        <label>
          <span>身高 {{ appearance.height.toFixed(2) }}×</span>
          <input type="range" min="0.9" max="1.1" step="0.01" :value="appearance.height" @input="onHeight" />
        </label>
        <label>
          <span>体型 {{ appearance.build.toFixed(2) }}×</span>
          <input type="range" min="0.9" max="1.1" step="0.01" :value="appearance.build" @input="onBuild" />
        </label>
        <button class="ghost" @click="resetCamera">复位镜头</button>
        <button class="ghost" @click="resetLook">恢复默认外观</button>
      </div>
    </footer>
  </main>
</template>

<style scoped>
.studio {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 16px;
  min-height: 100vh;
  padding: 22px clamp(14px, 3vw, 32px) 26px;
  color: #dbe7f3;
  background:
    radial-gradient(1100px 560px at 50% -12%, rgba(45, 225, 255, 0.16), transparent 62%),
    radial-gradient(900px 520px at 100% 108%, rgba(124, 240, 200, 0.08), transparent 62%),
    #050a12;
}

.studio::before {
  content: '';
  position: absolute;
  inset: 0;
  pointer-events: none;
  background-image:
    linear-gradient(rgba(88, 196, 255, 0.05) 1px, transparent 1px),
    linear-gradient(90deg, rgba(88, 196, 255, 0.05) 1px, transparent 1px);
  background-size: 46px 46px;
  mask-image: radial-gradient(circle at 50% 20%, rgba(0, 0, 0, 0.9), transparent 78%);
}

.bar {
  position: relative;
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.eyebrow {
  margin: 0 0 4px;
  font-size: 10px;
  letter-spacing: 0.32em;
  color: #4f9fbd;
}

.bar h1 {
  margin: 0;
  font-size: clamp(20px, 2.4vw, 26px);
  font-weight: 650;
  letter-spacing: 0.04em;
  color: #eef7ff;
}

.bar-right {
  display: flex;
  align-items: center;
  gap: 12px;
}

.chip {
  padding: 5px 12px;
  border-radius: 999px;
  font-size: 12px;
  border: 1px solid rgba(88, 196, 255, 0.28);
  background: rgba(12, 32, 48, 0.7);
  color: #8fc4dd;
}

.chip.ok {
  border-color: rgba(124, 240, 200, 0.5);
  color: #9ff0d0;
}

.chip.warn {
  border-color: rgba(255, 160, 120, 0.5);
  color: #ffb79a;
}

.link {
  font-size: 12px;
  color: #7fb6cf;
  text-decoration: none;
}

.link:hover {
  color: #9ff0ff;
}

.grid {
  position: relative;
  display: grid;
  grid-template-columns: 208px minmax(0, 1fr) 208px;
  gap: 16px;
  flex: 1;
  min-height: 0;
}

.panel {
  display: flex;
  flex-direction: column;
  gap: 18px;
  padding: 14px;
  border-radius: 16px;
  border: 1px solid rgba(88, 196, 255, 0.16);
  background: rgba(9, 18, 29, 0.74);
  backdrop-filter: blur(10px);
}

.group {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.group h2 {
  margin: 0 0 4px;
  font-size: 11px;
  letter-spacing: 0.2em;
  color: #59c6e6;
}

.row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  width: 100%;
  padding: 9px 10px;
  border: 1px solid transparent;
  border-radius: 10px;
  background: transparent;
  color: #c2d3e2;
  font-size: 13px;
  text-align: left;
  cursor: pointer;
  transition: background 0.18s ease, color 0.18s ease, border-color 0.18s ease;
}

.row:hover {
  background: rgba(45, 225, 255, 0.08);
  color: #eafcff;
}

.row.active {
  border-color: rgba(45, 225, 255, 0.4);
  background: rgba(45, 225, 255, 0.13);
  color: #eafcff;
}

.row.scene small {
  font-size: 10px;
  color: #6f8ba1;
}

.row.scene.active small {
  color: #8fd8ff;
}

.stage-wrap {
  position: relative;
  display: flex;
  flex-direction: column;
  min-height: 420px;
  border-radius: 18px;
  border: 1px solid rgba(88, 196, 255, 0.2);
  background: rgba(5, 11, 19, 0.82);
  overflow: hidden;
}

.stage {
  flex: 1;
  min-height: 340px;
}

.stage-caption {
  padding: 10px 16px 14px;
  text-align: center;
  background: linear-gradient(to top, rgba(4, 9, 16, 0.92), rgba(4, 9, 16, 0));
}

.stage-caption strong {
  display: block;
  font-size: 15px;
  color: #eaf7ff;
}

.stage-caption span {
  font-size: 11.5px;
  color: #7c92a6;
}

.stage-error {
  position: absolute;
  left: 50%;
  top: 18px;
  transform: translateX(-50%);
  margin: 0;
  padding: 6px 14px;
  border-radius: 999px;
  font-size: 12px;
  color: #ffc3ae;
  background: rgba(60, 24, 16, 0.85);
  border: 1px solid rgba(255, 150, 110, 0.4);
}

.info-card {
  position: absolute;
  left: 14px;
  top: 14px;
  width: min(268px, 72%);
  padding: 12px 14px;
  border-radius: 12px;
  border: 1px solid rgba(88, 196, 255, 0.28);
  background: rgba(6, 16, 26, 0.9);
  backdrop-filter: blur(8px);
  font-size: 12px;
  color: #b8cbdb;
}

.info-card header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
  color: #9ff0ff;
  letter-spacing: 0.08em;
}

.info-card header button {
  border: none;
  background: none;
  color: #7fa6bd;
  font-size: 16px;
  line-height: 1;
  cursor: pointer;
}

.info-card dl {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin: 0;
}

.info-card dl > div {
  display: flex;
  justify-content: space-between;
  gap: 10px;
}

.info-card dt {
  color: #6f8ba1;
}

.info-card dd {
  margin: 0;
  color: #d7e7f4;
}

.info-card p {
  margin: 10px 0 0;
  font-size: 11px;
  line-height: 1.6;
  color: #6f8ba1;
}

.tabs {
  display: flex;
  gap: 6px;
  margin-bottom: 10px;
}

.tabs button {
  flex: 1;
  padding: 6px 0;
  border-radius: 8px;
  border: 1px solid rgba(88, 196, 255, 0.18);
  background: transparent;
  color: #9db4c6;
  font-size: 12px;
  cursor: pointer;
}

.tabs button.active {
  border-color: rgba(45, 225, 255, 0.5);
  background: rgba(45, 225, 255, 0.12);
  color: #eafcff;
}

.swatches {
  display: flex;
  flex-wrap: wrap;
  gap: 9px;
}

.swatch {
  width: 26px;
  height: 26px;
  border-radius: 50%;
  border: 2px solid rgba(255, 255, 255, 0.18);
  cursor: pointer;
  transition: transform 0.15s ease, box-shadow 0.15s ease;
}

.swatch:hover {
  transform: translateY(-2px);
}

.swatch.active {
  border-color: #2de1ff;
  box-shadow: 0 0 0 3px rgba(45, 225, 255, 0.2);
}

.styles {
  display: flex;
  gap: 6px;
  margin-top: 10px;
  flex-wrap: wrap;
}

.styles button {
  padding: 5px 10px;
  border-radius: 999px;
  border: 1px solid rgba(88, 196, 255, 0.2);
  background: transparent;
  color: #9db4c6;
  font-size: 11px;
  cursor: pointer;
}

.styles button.active {
  border-color: rgba(45, 225, 255, 0.5);
  color: #eafcff;
  background: rgba(45, 225, 255, 0.12);
}

.hint {
  margin: 10px 0 0;
  font-size: 11px;
  line-height: 1.6;
  color: #66809a;
}

.dock {
  position: relative;
  padding: 10px 16px 12px;
  border-radius: 16px;
  border: 1px solid rgba(88, 196, 255, 0.16);
  background: rgba(9, 18, 29, 0.78);
  backdrop-filter: blur(10px);
}

.dock-buttons {
  display: flex;
  justify-content: center;
  gap: clamp(16px, 5vw, 64px);
}

.dock-btn {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  padding: 6px 8px;
  border: none;
  border-radius: 10px;
  background: none;
  color: #8ba4b9;
  font-size: 11px;
  cursor: pointer;
  transition: color 0.18s ease, background 0.18s ease;
}

.dock-btn svg {
  width: 19px;
  height: 19px;
}

.dock-btn:hover,
.dock-btn.active {
  color: #9ff0ff;
  background: rgba(45, 225, 255, 0.08);
}

.play-line {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 6px;
  font-size: 11px;
  color: #6f8ba1;
}

.play-line .clip {
  min-width: 56px;
  text-align: center;
  white-space: nowrap;
}

.play-line .track {
  flex: 1;
  height: 3px;
  border-radius: 999px;
  background: rgba(88, 196, 255, 0.16);
  overflow: hidden;
}

.play-line .track i {
  display: block;
  height: 100%;
  background: linear-gradient(90deg, #2de1ff, #7cf0c8);
}

.dock-hint {
  margin: 6px 0 0;
  text-align: center;
  font-size: 11px;
  letter-spacing: 0.14em;
  color: #4f6a80;
}

.drawer {
  display: flex;
  gap: 10px;
  align-items: center;
  flex-wrap: wrap;
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px dashed rgba(88, 196, 255, 0.18);
}

.drawer textarea {
  flex: 1;
  min-width: 220px;
  min-height: 54px;
  padding: 8px 10px;
  border-radius: 10px;
  border: 1px solid rgba(88, 196, 255, 0.22);
  background: rgba(4, 10, 18, 0.9);
  color: #d7e7f4;
  font-family: inherit;
  font-size: 12.5px;
  resize: vertical;
}

.drawer.settings label {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: #9db4c6;
}

.drawer.settings input[type='range'] {
  width: 120px;
  accent-color: #2de1ff;
}

.primary,
.ghost {
  padding: 7px 14px;
  border-radius: 999px;
  font-size: 12px;
  cursor: pointer;
  border: 1px solid rgba(45, 225, 255, 0.45);
  background: rgba(45, 225, 255, 0.16);
  color: #eafcff;
}

.ghost {
  border-color: rgba(88, 196, 255, 0.22);
  background: transparent;
  color: #9db4c6;
}

.primary:hover,
.ghost:hover {
  border-color: rgba(45, 225, 255, 0.7);
  color: #eafcff;
}

@media (max-width: 1280px) {
  .grid {
    grid-template-columns: 186px minmax(0, 1fr) 186px;
  }
}

@media (max-width: 900px) {
  .grid {
    grid-template-columns: 1fr;
  }

  .panel {
    flex-direction: row;
    flex-wrap: wrap;
    gap: 20px;
  }

  .group {
    min-width: 150px;
  }

  .stage-wrap {
    min-height: 420px;
  }
}
</style>