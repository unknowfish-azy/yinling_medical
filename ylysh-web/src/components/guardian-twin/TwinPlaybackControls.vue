<script setup>
/**
 * 播放控制面板：序列播放 / 暂停 / 进度 / 速度 / 循环模式 / 多动作衔接。
 *
 * 只发意图（emit），不持有播放状态：状态由 useGuardianTwin 的 state.playback
 * 每 120ms 同步一次，这里只负责显示与回填，避免两处状态打架。
 */
import { computed, ref, watch } from 'vue'

const props = defineProps({
  playback: { type: Object, default: () => ({}) },
  clips: { type: Array, default: () => [] },
  // 加载中与降级时停用，避免对着未就绪的场景操作
  disabled: { type: Boolean, default: false }
})

const emit = defineEmits(['play', 'toggle', 'seek', 'speed', 'loop', 'sequence'])

/** 速度档位：覆盖慢放检查动作细节与快放查看衔接 */
const SPEEDS = [0.5, 1, 1.5, 2]
const LOOP_MODES = [
  { key: 'repeat', label: '循环' },
  { key: 'once', label: '单次' },
  { key: 'pingpong', label: '往返' },
  { key: 'clamp', label: '定格' }
]
/** 演示序列：问候 → 点头 → 倾听 → 呼吸，用于验证多动作平滑衔接 */
const DEMO_SEQUENCE = ['Greet', 'Nod', 'Listen', 'Idle_Breathing']

const selected = ref('')

// 外部播放状态变化时回填下拉框，保证控制条与场景一致
watch(
  () => props.playback?.clip,
  (value) => {
    if (value) selected.value = value
  },
  { immediate: true }
)

const current = computed(() => props.playback || {})
const progress = computed(() => Math.round((Number(current.value.progress) || 0) * 1000))
const timeText = computed(() => {
  const time = Number(current.value.time) || 0
  const duration = Number(current.value.duration) || 0
  return `${time.toFixed(2)}s / ${duration.toFixed(2)}s`
})
const playing = computed(() => Boolean(current.value.playing))
const activeLoop = computed(() => current.value.loop || 'repeat')

function onSelect(event) {
  selected.value = event.target.value
  emit('play', selected.value)
}

function onSeek(event) {
  emit('seek', Number(event.target.value) / 1000)
}
</script>

<template>
  <section class="group playback" :class="{ disabled }">
    <h2>播放控制</h2>

    <div class="row">
      <label class="field">
        <span>动作</span>
        <select :value="selected" :disabled="disabled || !clips.length" @change="onSelect">
          <option value="" disabled>选择动作</option>
          <option v-for="name in clips" :key="name" :value="name">{{ name }}</option>
        </select>
      </label>
      <button type="button" class="btn primary" :disabled="disabled" @click="emit('toggle')">
        {{ playing ? '暂停' : '播放' }}
      </button>
    </div>

    <label class="progress">
      <span class="sr-only">播放进度</span>
      <input
        type="range"
        min="0"
        max="1000"
        step="1"
        :value="progress"
        :disabled="disabled"
        @input="onSeek"
      />
      <em>{{ timeText }}</em>
    </label>

    <div class="row">
      <span class="tag">速度</span>
      <button
        v-for="speed in SPEEDS"
        :key="speed"
        type="button"
        class="chip"
        :class="{ on: Number(current.speed) === speed }"
        :disabled="disabled"
        @click="emit('speed', speed)"
      >
        {{ speed }}×
      </button>
    </div>

    <div class="row">
      <span class="tag">循环</span>
      <button
        v-for="mode in LOOP_MODES"
        :key="mode.key"
        type="button"
        class="chip"
        :class="{ on: activeLoop === mode.key }"
        :disabled="disabled"
        @click="emit('loop', mode.key)"
      >
        {{ mode.label }}
      </button>
    </div>

    <div class="row">
      <button type="button" class="btn" :disabled="disabled" @click="emit('sequence', DEMO_SEQUENCE)">
        播放序列
      </button>
      <span class="hint">问候 → 点头 → 倾听 → 呼吸，段间自动淡入淡出</span>
    </div>
  </section>
</template>

<style scoped>
/* 与 TwinControls 同一套卡片语言，保证右侧控制栏视觉一致 */
.group {
  padding: 16px 18px 18px;
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-sm);
}

.group h2 {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0 0 12px;
  font-size: 13px;
  font-weight: 700;
  letter-spacing: 0.06em;
  color: var(--app-text-muted);
}

.group h2::before {
  content: '';
  flex: none;
  width: 3px;
  height: 14px;
  border-radius: 3px;
  background: linear-gradient(180deg, var(--page-accent-light), var(--page-accent));
}

.row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-top: 10px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  flex: 1 1 180px;
  font-size: 12px;
  color: var(--app-text-muted);
}

.field select {
  min-height: 44px;
  padding: 0 12px;
  font-size: 15px;
  color: var(--app-text);
  background: var(--app-surface-2);
  border: 1px solid var(--app-border-strong);
  border-radius: var(--app-radius-md);
}

.btn {
  min-height: 44px;
  min-width: 76px;
  padding: 0 18px;
  font-size: 15px;
  font-weight: 600;
  color: var(--app-text-sub);
  background: var(--app-surface-2);
  border: 1px solid var(--app-border-strong);
  border-radius: var(--app-radius-md);
  box-shadow: var(--app-shadow-sm);
}

.btn.primary {
  color: #fff;
  background: var(--app-primary);
  border-color: var(--app-primary);
}

.chip {
  min-height: 44px;
  min-width: 56px;
  padding: 0 12px;
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text-sub);
  background: var(--app-surface-2);
  border: 1px solid var(--app-border-strong);
  border-radius: var(--app-radius-md);
}

.chip.on {
  color: #fff;
  background: var(--app-primary);
  border-color: var(--app-primary);
}

.progress {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 12px;
}

.progress input {
  flex: 1;
  min-height: 44px;
  accent-color: var(--app-primary);
}

.progress em {
  font-size: 12px;
  font-style: normal;
  font-variant-numeric: tabular-nums;
  color: var(--app-text-muted);
}

.tag {
  font-size: 12px;
  font-weight: 700;
  color: var(--app-text-muted);
}

.hint {
  font-size: 12px;
  line-height: 1.5;
  color: var(--app-text-muted);
}

.sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  overflow: hidden;
  clip: rect(0 0 0 0);
  white-space: nowrap;
}

.disabled {
  opacity: 0.55;
}

.disabled .btn,
.disabled .chip {
  cursor: not-allowed;
}
</style>