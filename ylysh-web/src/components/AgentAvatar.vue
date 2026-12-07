<script>
/**
 * 同一页面会有多个形象（页头立绘 + 每条气泡特写），渐变 id 必须唯一。
 * 计数器必须放在普通 <script> 里：<script setup> 的顶层代码会被搬进 setup()，
 * 放在里面每次实例化都会重置成 0，所有形象共用一个 id。
 */
let uidSeed = 0

export function nextAvatarId() {
  uidSeed += 1
  return `av-${uidSeed}`
}
</script>

<script setup>
/**
 * 智能体形象「小犀」——二次元人形，全身立绘 + 头肩特写两个视角。
 *
 * 设计约束：
 * 1. 纯 SVG + CSS 自绘，不引外部图片：要能随角色换色、随状态做动作；
 * 2. 只有一份人物绘制代码：特写不是另画一张脸，而是同一张立绘裁到头部
 *    （viewBox 不同），两个视角永远长得一样；
 * 3. Q 版比例（头约占全身 1/3），因为 34px 特写下正常比例的眼睛只有 3px，必糊；
 * 4. 只在 transform / opacity 上做动画，全局 prefers-reduced-motion 会全量降级。
 */
import { computed } from 'vue'
import { lipLevel, lipWide, mouthShape } from '../composables/useLipSync'

const props = defineProps({
  /** 与 AgentRole 对齐：safety / adherence / communicate / brief */
  role: { type: String, default: 'safety' },
  /** idle | thinking | listening | speaking */
  state: { type: String, default: 'idle' },
  /** full 时是高度（宽度按比例算），portrait 时是正方形边长 */
  size: { type: Number, default: 44 },
  label: { type: String, default: '小犀' },
  /** full 全身立绘 / portrait 头肩特写 */
  variant: { type: String, default: 'portrait' },
  /** 情绪：neutral 中性 / happy 高兴 / alert 提醒（与智能体的 emotion 联动） */
  mood: { type: String, default: 'neutral' },
  /** 气泡里一屏会挂十几张脸，同时呼吸会变成噪音：只有主形象给动效 */
  motion: { type: Boolean, default: true }
})

/** 角色 → 配色：换模式换颜色，用户点一下就知道现在是谁在回话 */
const PALETTES = {
  safety: { from: '#5eead4', to: '#0f766e', deep: '#0b5f59' },
  adherence: { from: '#93c5fd', to: '#1d4ed8', deep: '#1a3f9e' },
  communicate: { from: '#fda4af', to: '#be123c', deep: '#96102f' },
  brief: { from: '#c4b5fd', to: '#6d28d9', deep: '#55219f' }
}

const STATE_TEXT = {
  idle: '在线待机',
  thinking: '正在核对数据',
  listening: '正在聆听',
  speaking: '正在朗读'
}

/** 情绪只认三种：其余取值（如 emotion 的 idle/thinking）一律回到中性脸 */
const MOOD_TEXT = {
  neutral: '平静',
  happy: '开心',
  alert: '提醒'
}

const palette = computed(() => PALETTES[props.role] || PALETTES.safety)
const stateKey = computed(() => (STATE_TEXT[props.state] ? props.state : 'idle'))
const moodKey = computed(() => (MOOD_TEXT[props.mood] ? props.mood : 'neutral'))
const isFull = computed(() => props.variant === 'full')
const uid = nextAvatarId()

/** 立绘 120×210，特写裁到头部那一块（下缘留 5 单位，下巴才不贴边） */
const viewBox = computed(() => (isFull.value ? '0 0 120 210' : '22 12 76 76'))
const svgHeight = computed(() => props.size)
const svgWidth = computed(() =>
  isFull.value ? Math.round((props.size * 120) / 210) : props.size
)

const styleVars = computed(() => ({ '--av-role': palette.value.to }))
const ariaLabel = computed(() => {
  const mood = moodKey.value === 'neutral' ? '' : `，${MOOD_TEXT[moodKey.value]}`
  return `${props.label}，${STATE_TEXT[stateKey.value]}${mood}`
})

/**
 * 口型由真实语音驱动（useLipSync 逐帧给张嘴量），不再是「说多久抖多久」的固定动画。
 * 留 1.35 的下限：音频还没起来的那几帧也要看得出嘴是张着的。
 */
const mouth = computed(() => {
  const shape = mouthShape(lipLevel.value, lipWide.value)
  if (stateKey.value !== 'speaking') return shape
  return { rx: shape.rx, ry: Math.max(shape.ry, 1.35) }
})
/**
 * 说话时眉梢跟着抬一点，只有零点几像素，但脸会显得在应和。
 * 只在说话态生效：张嘴量是全局的，不挡的话气泡里每张小脸都会跟着别处的声音挑眉毛。
 * 提醒情绪下两眉内端抬起，是「担心/注意」的表情，和开心的弯眼分开。
 */
const speakingLift = computed(() => (stateKey.value === 'speaking' ? -lipLevel.value * 0.7 : 0))
const browLeftShift = computed(() => {
  const lift = speakingLift.value
  if (moodKey.value === 'alert') return `translateY(${(lift - 1).toFixed(2)}px) rotate(10deg)`
  if (moodKey.value === 'happy') return `translateY(${(lift - 0.5).toFixed(2)}px) rotate(-3deg)`
  return `translateY(${lift.toFixed(2)}px)`
})
const browRightShift = computed(() => {
  const lift = speakingLift.value
  if (moodKey.value === 'alert') return `translateY(${(lift - 1).toFixed(2)}px) rotate(-10deg)`
  if (moodKey.value === 'happy') return `translateY(${(lift - 0.5).toFixed(2)}px) rotate(3deg)`
  return `translateY(${lift.toFixed(2)}px)`
})
</script>

<template>
  <span
    class="agent-avatar"
    :class="[`is-${stateKey}`, `is-mood-${moodKey}`, { 'is-full': isFull, 'is-static': !motion }]"
    :style="styleVars"
  >
    <svg
      class="av-svg"
      :key="role + variant"
      :viewBox="viewBox"
      :width="svgWidth"
      :height="svgHeight"
      role="img"
      :aria-label="ariaLabel"
    >
      <defs>
        <radialGradient :id="`${uid}-bg`" cx="50%" cy="34%" r="64%">
          <stop offset="0%" :stop-color="palette.from" />
          <stop offset="100%" :stop-color="palette.to" />
        </radialGradient>
      </defs>

      <!-- 特写：圆形底，只露出头肩 -->
      <circle v-if="!isFull" cx="60" cy="50" r="38" :fill="`url(#${uid}-bg)`" />

      <g class="av-body">
        <ellipse
          v-if="isFull"
          class="av-shadow"
          cx="60"
          cy="193.5"
          rx="24"
          ry="4.2"
          fill="#0f3f3a"
          fill-opacity="0.12"
        />

        <!-- 后发 -->
        <ellipse cx="60" cy="56" rx="32" ry="35" fill="#c9d6e3" />
        <path d="M28 58q-7 26-2 46 1 7 8 5 6-2 7-11 3-20 1-40z" fill="#c9d6e3" />
        <path d="M92 58q7 26 2 46-1 7-8 5-6-2-7-11-3-20-1-40z" fill="#c9d6e3" />

        <!-- 腿、袜、鞋：先画腿，白大褂下摆盖住腿根 -->
        <rect x="50" y="134" width="9" height="54" rx="4.5" fill="#fce3d5" />
        <rect x="61" y="134" width="9" height="54" rx="4.5" fill="#fce3d5" />
        <rect x="49.2" y="161" width="10.6" height="24" rx="4" fill="#ffffff" stroke="#dfe7ee" stroke-width="0.6" />
        <rect x="60.2" y="161" width="10.6" height="24" rx="4" fill="#ffffff" stroke="#dfe7ee" stroke-width="0.6" />
        <ellipse cx="54.5" cy="188" rx="6.4" ry="3.4" :fill="palette.deep" />
        <ellipse cx="65.5" cy="188" rx="6.4" ry="3.4" :fill="palette.deep" />

        <!-- 短袖：先画，再让大褂的肩线压过内缘，接缝就只剩一条干净的外轮廓 -->
        <rect x="33" y="86" width="14" height="30" rx="7" fill="#fdfeff" stroke="#d2dce6" stroke-width="0.9" transform="rotate(-3 40 101)" />
        <rect x="73" y="86" width="14" height="30" rx="7" fill="#fdfeff" stroke="#d2dce6" stroke-width="0.9" transform="rotate(3 80 101)" />

        <!-- 白大褂整体：肩窄、下摆微张，先铺一整片才不会出现拼缝 -->
        <path
          d="M45 87q-5 2-6 12l-2 42q0 5 5 5h36q5 0 5-5l-2-42q-1-10-6-12z"
          fill="#fdfeff"
          stroke="#d2dce6"
          stroke-width="0.9"
        />

        <!-- 内搭连衣裙：画在大褂之上，开襟处露出这一条 -->
        <path d="M54 87h12l5 59H49z" :fill="palette.to" stroke="#d2dce6" stroke-width="0.9" />
        <path d="M60 88h6l5 58h-11z" :fill="palette.from" fill-opacity="0.28" />

        <!-- 领口：一条 V 形翻边，没有它大褂会读成浴袍 -->
        <path
          d="M52 86.5 60 99 68 86.5 71 88.2 60 103 49 88.2z"
          fill="#fdfeff"
          stroke="#d2dce6"
          stroke-width="0.8"
          stroke-linejoin="round"
        />

        <!-- 口袋：白衣服在白底上要靠结构线才立得住 -->
        <rect x="73" y="112" width="7.5" height="6.6" rx="1.5" fill="#eef4f8" stroke="#d2dce6" stroke-width="0.7" />

        <!-- 小臂与手：小臂比袖口窄一档，手再宽一档，皮肤压在白大褂上才有边界 -->
        <path d="M36.5 114h7v14a3.5 3.5 0 0 1-7 0z" fill="#fce3d5" stroke="#eec6b1" stroke-width="0.8" />
        <path d="M76.5 114h7v14a3.5 3.5 0 0 1-7 0z" fill="#fce3d5" stroke="#eec6b1" stroke-width="0.8" />
        <circle cx="40" cy="132.5" r="5" fill="#fce3d5" stroke="#eec6b1" stroke-width="0.8" />
        <circle cx="80" cy="132.5" r="5" fill="#fce3d5" stroke="#eec6b1" stroke-width="0.8" />

        <!-- 脖子：画在衣服之后才从领口冒得出来；下巴压住上端 -->
        <rect x="56" y="78" width="8" height="14" rx="3" fill="#f2cfbe" />
        <ellipse cx="60" cy="56" rx="24" ry="27" fill="#fdebe0" />

        <!-- 刘海 -->
        <path
          d="M36 50q2-32 24-32t24 32q-6-14-16-12-6 10-16 6-8-3-16 6z"
          fill="#c9d6e3"
        />
        <path d="M60 18q-3 12 1 20" stroke="#b3c3d4" stroke-width="1.4" fill="none" stroke-linecap="round" />
        <path d="M42 33q10-9 23-7" stroke="#e8eff6" stroke-width="2.6" fill="none" stroke-linecap="round" />

        <!-- 眉：说话时眉梢跟着音量轻抬；提醒时内端抬起、开心时舒展 -->
        <path class="av-brow" :style="{ transform: browLeftShift }" d="M45 47q4-2 8-1" stroke="#a8b8c8" stroke-width="1.6" fill="none" stroke-linecap="round" />
        <path class="av-brow" :style="{ transform: browRightShift }" d="M67 46q4-1 8 1" stroke="#a8b8c8" stroke-width="1.6" fill="none" stroke-linecap="round" />

        <!-- 眼：眼白 + 虹膜 + 瞳孔 + 两点高光 -->
        <g class="av-eye">
          <ellipse cx="49" cy="60" rx="6.4" ry="7.6" fill="#ffffff" />
          <ellipse cx="49" cy="61" rx="4.6" ry="5.9" :fill="palette.to" />
          <ellipse cx="49" cy="62" rx="2.2" ry="3" fill="#0b3b36" />
          <circle cx="47.1" cy="57.6" r="1.8" fill="#ffffff" />
          <circle cx="51" cy="64" r="0.9" fill="#ffffff" fill-opacity="0.75" />
        </g>
        <g class="av-eye">
          <ellipse cx="71" cy="60" rx="6.4" ry="7.6" fill="#ffffff" />
          <ellipse cx="71" cy="61" rx="4.6" ry="5.9" :fill="palette.to" />
          <ellipse cx="71" cy="62" rx="2.2" ry="3" fill="#0b3b36" />
          <circle cx="69.1" cy="57.6" r="1.8" fill="#ffffff" />
          <circle cx="73" cy="64" r="0.9" fill="#ffffff" fill-opacity="0.75" />
        </g>

        <!-- 腮红 -->
        <ellipse cx="39.5" cy="69" rx="4.6" ry="2.3" fill="#f6a99e" fill-opacity="0.5" />
        <ellipse cx="80.5" cy="69" rx="4.6" ry="2.3" fill="#f6a99e" fill-opacity="0.5" />

        <!-- 嘴：朗读张合 > 开心大笑 > 提醒时的小圆口 > 待机微笑弧 -->
        <ellipse
          v-if="stateKey === 'speaking'"
          class="av-mouth-talk"
          cx="60"
          cy="74"
          :rx="mouth.rx"
          :ry="mouth.ry"
          fill="#d4785f"
        />
        <path
          v-else-if="moodKey === 'happy'"
          class="av-mouth av-mouth-happy"
          d="M54 72.4q6 5.2 12 0"
          stroke="#d4785f"
          stroke-width="1.9"
          fill="none"
          stroke-linecap="round"
        />
        <ellipse
          v-else-if="moodKey === 'alert'"
          class="av-mouth av-mouth-alert"
          cx="60"
          cy="74"
          rx="2.5"
          ry="3.2"
          fill="#d4785f"
        />
        <path
          v-else
          class="av-mouth"
          d="M56.4 73.2q3.6 3.2 7.2 0"
          stroke="#d4785f"
          stroke-width="1.8"
          fill="none"
          stroke-linecap="round"
        />

        <!-- 发带蝴蝶结（角色色） -->
        <g class="av-ribbon">
          <path d="M84 33l-7-4v9z" :fill="palette.to" />
          <path d="M84 33l7-4v9z" :fill="palette.to" />
          <circle cx="84" cy="33" r="2" :fill="palette.deep" />
        </g>

        <!-- 犀角徽记：名字的来处 -->
        <g class="av-bell">
          <path d="M56 118q0-6 4-6t4 6z" fill="#f6c453" />
          <circle cx="60" cy="119.5" r="1.5" fill="#dda62c" />
          <rect x="58.8" y="110.4" width="2.4" height="2" rx="1" fill="#dda62c" />
        </g>

        <!-- 聆听时耳侧的音波 -->
        <g v-if="stateKey === 'listening'" class="av-wave" stroke="#ffffff" stroke-width="2" fill="none" stroke-linecap="round">
          <path d="M30 52q-4 8 0 16" stroke-opacity="0.85" />
          <path d="M90 52q4 8 0 16" stroke-opacity="0.85" />
        </g>
      </g>
    </svg>

    <span v-if="stateKey === 'thinking'" class="av-dots" aria-hidden="true">
      <i /><i /><i />
    </span>
  </span>
</template>

<style scoped>
.agent-avatar {
  position: relative;
  display: inline-flex;
  flex: none;
  line-height: 0;
}

/* 待机呼吸：从脚底撑起来，幅度控在 1.5% 以内，中老年用户看着不晃 */
.av-body {
  transform-box: view-box;
  transform-origin: 50% 46%;
  animation: av-breathe 5.6s var(--ease-in-out) infinite;
}

.av-eye {
  transform-box: fill-box;
  transform-origin: center;
  animation: av-blink 6.4s var(--ease-in-out) infinite;
  transition: transform 180ms var(--ease-out);
}

/* 开心：眼睛压成弯缝，配合更大的笑弧；提醒：眼睛睁大、眉毛内端抬起 */
.agent-avatar.is-mood-happy .av-eye {
  animation: none;
  transform: scaleY(0.24);
}

.agent-avatar.is-mood-alert .av-eye {
  animation: none;
  transform: scaleY(1.1);
}

.av-mouth,
.av-mouth-alert {
  transform-box: fill-box;
  transform-origin: center;
  transition: opacity 160ms var(--ease-out);
}

/* 口型不自己抖：张嘴量由 useLipSync 逐帧写进 rx/ry，跟着真实音量走 */
.av-mouth-talk {
  transform-box: fill-box;
  transform-origin: center 100%;
}

.av-brow {
  transform-box: fill-box;
  transform-origin: center;
  transition: transform 120ms var(--ease-out);
}

.av-wave {
  transform-box: fill-box;
  transform-origin: center;
  animation: av-wave 1.6s var(--ease-in-out) infinite;
}

.av-dots {
  position: absolute;
  right: -2px;
  top: 2%;
  display: inline-flex;
  gap: 2px;
  padding: 4px 6px;
  border-radius: 999px;
  background: #ffffff;
  box-shadow: 0 2px 7px rgba(16, 48, 44, 0.2);
}

.av-dots i {
  width: 3px;
  height: 3px;
  border-radius: 50%;
  background: var(--av-role);
  animation: av-dot 1.15s ease-in-out infinite;
}

.av-dots i:nth-child(2) {
  animation-delay: 0.16s;
}

.av-dots i:nth-child(3) {
  animation-delay: 0.32s;
}

/* 静态档：气泡头像不呼吸不眨眼，省掉一屏十几份动画 */
.is-static .av-body,
.is-static .av-eye {
  animation: none;
}

@keyframes av-breathe {
  0%,
  100% {
    transform: translateY(0) scale(1);
  }
  50% {
    transform: translateY(-0.6px) scale(1.012);
  }
}

@keyframes av-blink {
  0%,
  91%,
  100% {
    transform: scaleY(1);
  }
  94% {
    transform: scaleY(0.12);
  }
}

@keyframes av-wave {
  0%,
  100% {
    opacity: 0.25;
    transform: scale(0.92);
  }
  50% {
    opacity: 0.95;
    transform: scale(1);
  }
}

@keyframes av-dot {
  0%,
  100% {
    opacity: 0.3;
    transform: translateY(0);
  }
  50% {
    opacity: 1;
    transform: translateY(-2px);
  }
}
</style>
