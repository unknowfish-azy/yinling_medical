<script setup>
/**
 * 数字人独立预览页（先验收，不接入老人端）。
 *
 * 用途：把 `public/digital-human/elder-female.glb` 单独渲染出来，
 * 逐状态核对造型与动作，供老年评审看「亲切、不吓人」。
 * 验收通过后再按《老年端口数字人专项设计与落地指引》§6.2 第 6 步替换老人端主形象。
 */
import { ref } from 'vue'
import DigitalHumanGLB from '../components/DigitalHumanGLB.vue'

const MODEL = '/digital-human/elder-female.glb'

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
.preview {
  max-width: 560px;
  margin: 0 auto;
  min-height: 100vh;
  padding: 20px 16px 40px;
  background: #f6f8f7;
}

.preview-head h1 {
  margin: 0;
  font-size: 24px;
  color: #1f2d2b;
}

.sub {
  margin: 6px 0 0;
  font-size: 18px;
  line-height: 1.5;
  color: #4b5c59;
}

.stage {
  margin-top: 16px;
  height: 420px;
}

.warn {
  margin: 0;
  padding: 24px 16px;
  font-size: 18px;
  color: #8a3b32;
  background: #fdf0ee;
  border-radius: 16px;
}

.panel {
  margin-top: 16px;
}

.label {
  margin: 0 0 10px;
  font-size: 18px;
  color: #1f2d2b;
}

.btns {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.btns button {
  min-height: 52px;
  font-size: 18px;
  color: #1f2d2b;
  background: #ffffff;
  border: 2px solid #c9d6d2;
  border-radius: 14px;
}

.btns button.on {
  color: #ffffff;
  background: #0f766e;
  border-color: #0f766e;
}

.meta {
  margin: 12px 0 0;
  font-size: 16px;
  color: #5b6b68;
}
</style>
