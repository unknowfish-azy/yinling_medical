<script setup>
/**
 * 数字人独立预览页（先验收，不接入老人端）。
 *
 * 用途：把 `public/digital-human/guardian-b/guardian-b.min.glb` 单独渲染出来，
 * 逐状态核对造型与动作，供老年评审看「亲切、不吓人」。
 * 验收通过后再按《老年端口数字人专项设计与落地指引》§6.2 第 6 步替换老人端主形象。
 */
import { ref } from 'vue'
import DigitalHumanGLB from '../components/DigitalHumanGLB.vue'

const MODEL = '/digital-human/guardian-b/guardian-b.min.glb'

const STATES = [
  { key: 'idle', label: '待命' },
  { key: 'listening', label: '听我说' },
  { key: 'speaking', label: '回答' },
  { key: 'thinking', label: '想一想' },
  { key: 'alert', label: '提醒' }
]

const state = ref('idle')
const clips = ref([])
const currentClip = ref('')
const unsupported = ref('')

function onReady(payload) {
  clips.value = payload.clips || []
}

function onClip(name) {
  currentClip.value = name
}

function onUnsupported(message) {
  unsupported.value = message
}
</script>

<template>
  <main class="preview">
    <header class="preview-head">
      <p class="eyebrow">3D 数字人 · 适老评审</p>
      <h1>数字人预览</h1>
      <p class="sub">看看她的样子和动作，觉得不合适就告诉我们。</p>
    </header>

    <section class="stage">
      <DigitalHumanGLB
        v-if="!unsupported"
        :src="MODEL"
        :state="state"
        @ready="onReady"
        @clip="onClip"
        @unsupported="onUnsupported"
      />
      <p v-else class="warn">3D 形象打不开（{{ unsupported }}），请换设备或稍后再试。</p>
    </section>

    <section class="panel">
      <p class="label">点一个，看她做什么</p>
      <div class="btns">
        <button
          v-for="item in STATES"
          :key="item.key"
          type="button"
          :class="{ on: state === item.key }"
          @click="state = item.key"
        >
          {{ item.label }}
        </button>
      </div>
      <p class="meta">
        当前：{{ STATES.find((s) => s.key === state)?.label }}
        <template v-if="currentClip"> · 动作：{{ currentClip }}</template>
        <template v-else> · 动作：模型自带 {{ clips.length }} 段</template>
      </p>
    </section>
  </main>
</template>

<style scoped>
/* 与全站设计系统统一：去掉冷灰底，回到暖纸面与青绿主色 */
.preview {
  max-width: 600px;
  margin: 0 auto;
  min-height: 100vh;
  padding: 24px 20px 44px;
}

.preview-head {
  padding-bottom: 16px;
  border-bottom: 1px solid var(--app-border);
}

.eyebrow {
  margin: 0 0 8px;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 0.14em;
  color: var(--app-primary);
}

.preview-head h1 {
  margin: 0;
  font-size: clamp(23px, 2.2vw, 28px);
  font-weight: 750;
  letter-spacing: -0.03em;
  color: var(--app-text);
}

.sub {
  margin: 7px 0 0;
  font-size: 15px;
  line-height: 1.6;
  color: var(--app-text-muted);
}

.stage {
  margin-top: 18px;
  height: 440px;
  overflow: hidden;
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-md);
}

.warn {
  margin: 0;
  padding: 24px 16px;
  font-size: 16px;
  line-height: 1.6;
  color: #8a3b32;
  background: var(--app-danger-soft);
  border: 1px solid rgba(217, 85, 99, 0.24);
  border-radius: var(--app-radius-lg);
}

.panel {
  margin-top: 18px;
}

.label {
  margin: 0 0 12px;
  font-size: 14px;
  font-weight: 700;
  letter-spacing: 0.02em;
  color: var(--app-text);
}

.btns {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.btns button {
  min-height: 52px;
  font-size: 17px;
  font-weight: 600;
  color: var(--app-text-sub);
  background: var(--app-surface-2);
  border: 1px solid var(--app-border-strong);
  border-radius: var(--app-radius-md);
  box-shadow: var(--app-shadow-sm);
}

.btns button:hover {
  color: var(--app-primary);
  border-color: var(--page-accent-border);
}

.btns button:focus-visible {
  outline: 2px solid var(--page-accent);
  outline-offset: 2px;
}

.btns button.on {
  color: #fff;
  background: var(--app-primary);
  border-color: var(--app-primary);
  box-shadow: 0 8px 18px -10px var(--page-accent-border);
}

.meta {
  margin: 14px 0 0;
  font-size: 14px;
  color: var(--app-text-muted);
  font-variant-numeric: tabular-nums;
}

@media (max-width: 560px) {
  .preview {
    padding: 20px 14px 36px;
  }

  .stage {
    height: 380px;
  }
}
</style>
