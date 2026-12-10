<script setup>
/**
 * 老人端数字伙伴形象（GuardianAvatar）
 *
 * 形象来源：最新 3D 建模资源 DH_ElderFemale 的中性姿态渲染，
 * 由 blender 工作区导出为 elder-female-3d.png，保持原展示区尺寸与交互不变。
 *
 * 约定：
 * 1. 状态只认 idle / listening / speaking / thinking / alert，其余回落 idle；
 * 2. 动效只用 transform / opacity，并整体尊重 prefers-reduced-motion；
 * 3. 不引外部图片服务，素材随前端打包，离线可用。
 */
import { computed } from 'vue'
import defaultAvatar from '../assets/digital-human/elder-female-3d.png'

const props = defineProps({
  // 传入本地图片地址即可替换形象；默认使用 Gemini 生成的照护助手
  avatarSrc: {
    type: String,
    default: defaultAvatar
  },
  // 'idle' | 'listening' | 'speaking' | 'thinking' | 'alert'
  status: {
    type: String,
    default: 'idle'
  },
  caption: {
    type: String,
    default: ''
  },
  size: {
    type: Number,
    default: 216
  },
  label: {
    type: String,
    default: '灵犀守护照护助手'
  }
})

const STATUS_TEXT = {
  idle: '待机',
  listening: '正在聆听',
  speaking: '正在为您播报',
  thinking: '正在核对',
  alert: '紧急呼救'
}

const statusKey = computed(() => (STATUS_TEXT[props.status] ? props.status : 'idle'))
const wrapStyle = computed(() => ({ '--ga-size': `${props.size}px` }))
const ariaLabel = computed(() => `${props.label}，${STATUS_TEXT[statusKey.value]}`)
</script>

<template>
  <div class="guardian-avatar-wrap" :class="[`is-${statusKey}`]" :style="wrapStyle">
    <!-- 状态光环：聆听 / 播报 / 核对 / 呼救时向外扩散 -->
    <div class="avatar-halo" aria-hidden="true">
      <span class="halo-ring ring-1" />
      <span class="halo-ring ring-2" />
    </div>

    <div class="avatar-frame">
      <img :src="avatarSrc" :alt="label" class="avatar-img" draggable="false" />
      <!-- 聆听 / 播报时的声波徽标 -->
      <div
        v-if="statusKey === 'listening' || statusKey === 'speaking'"
        class="voice-bars"
        aria-hidden="true"
      >
        <i /><i /><i />
      </div>
    </div>

    <p v-if="caption" class="avatar-caption">{{ caption }}</p>
  </div>
</template>

<style scoped>
.guardian-avatar-wrap {
  position: relative;
  display: inline-flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  width: var(--ga-size);
}

/* 光环与头像同尺寸、同圆角，叠在头像下层 */
.avatar-halo {
  position: absolute;
  top: 0;
  left: 0;
  z-index: 1;
  width: var(--ga-size);
  height: var(--ga-size);
  pointer-events: none;
}

.avatar-frame {
  position: relative;
  z-index: 2;
  display: flex;
  align-items: flex-end;
  justify-content: center;
  width: var(--ga-size);
  height: var(--ga-size);
  padding: 8px 8px 0;
  border: 3px solid rgba(167, 243, 208, 0.55);
  border-radius: 24%;
  overflow: hidden;
  background: radial-gradient(circle at 50% 28%, #fdffff 0%, #e6f6f0 58%, #cde9df 100%);
  box-shadow: 0 18px 40px -18px rgba(0, 0, 0, 0.75);
  transition: border-color 0.25s ease, background 0.25s ease, transform 0.25s ease;
}

.avatar-img {
  width: 100%;
  height: 100%;
  object-fit: contain;
  transform-origin: bottom center;
  animation: ga-breathe 3.6s ease-in-out infinite;
}

/* 播报：更欢快的起伏 + 青绿描边 */
.is-speaking .avatar-frame {
  border-color: #34d399;
  transform: translateY(-2px);
}

.is-speaking .avatar-img {
  animation: ga-talk 0.9s ease-in-out infinite;
}

/* 聆听 / 核对：轻微抬升，提示「在听」 */
.is-listening .avatar-frame,
.is-thinking .avatar-frame {
  border-color: rgba(52, 211, 153, 0.8);
}

/* 紧急呼救：红框脉冲 */
.is-alert .avatar-frame {
  border-color: #f87171;
  background: radial-gradient(circle at 50% 28%, #fff5f5 0%, #fee2e2 100%);
}

.halo-ring {
  position: absolute;
  inset: 0;
  border-radius: 24%;
  opacity: 0;
  pointer-events: none;
}

.is-speaking .halo-ring {
  border: 2px solid rgba(52, 211, 153, 0.65);
  animation: ga-pulse 1.8s cubic-bezier(0.22, 1, 0.36, 1) infinite;
}

.is-listening .halo-ring {
  border: 2px solid rgba(52, 211, 153, 0.5);
  animation: ga-pulse 2.4s cubic-bezier(0.22, 1, 0.36, 1) infinite;
}

.is-thinking .halo-ring {
  border: 2px solid rgba(45, 212, 191, 0.45);
  animation: ga-pulse 2.8s cubic-bezier(0.22, 1, 0.36, 1) infinite;
}

.is-alert .halo-ring {
  border: 3px solid rgba(248, 113, 113, 0.8);
  animation: ga-pulse 1.2s cubic-bezier(0.22, 1, 0.36, 1) infinite;
}

.ring-2 {
  animation-delay: 0.6s !important;
}

/* 声波条指示器 */
.voice-bars {
  position: absolute;
  right: 10px;
  bottom: 10px;
  display: flex;
  align-items: flex-end;
  gap: 3px;
  padding: 5px 7px;
  border-radius: 999px;
  background: rgba(15, 118, 110, 0.92);
  box-shadow: 0 6px 16px -8px rgba(0, 0, 0, 0.7);
}

.voice-bars i {
  display: block;
  width: 3px;
  height: 10px;
  border-radius: 2px;
  background: #ffffff;
  animation: ga-bar 0.7s ease-in-out infinite alternate;
}

.voice-bars i:nth-child(2) {
  animation-delay: 0.2s;
}

.voice-bars i:nth-child(3) {
  animation-delay: 0.4s;
}

.avatar-caption {
  margin: 0;
  font-size: 16px;
  font-weight: 500;
  letter-spacing: 0.04em;
  color: rgba(236, 253, 245, 0.92);
  text-align: center;
}

@keyframes ga-breathe {
  0%,
  100% {
    transform: translateY(0) scale(1);
  }
  50% {
    transform: translateY(-2px) scale(1.015);
  }
}

@keyframes ga-talk {
  0%,
  100% {
    transform: translateY(0) scale(1);
  }
  50% {
    transform: translateY(-3px) scale(1.025);
  }
}

@keyframes ga-pulse {
  0% {
    transform: scale(1);
    opacity: 0.75;
  }
  100% {
    transform: scale(1.22);
    opacity: 0;
  }
}

@keyframes ga-bar {
  from {
    height: 4px;
  }
  to {
    height: 13px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .avatar-img,
  .is-speaking .avatar-img,
  .is-speaking .halo-ring,
  .is-listening .halo-ring,
  .is-thinking .halo-ring,
  .is-alert .halo-ring,
  .voice-bars i {
    animation: none;
  }

  .is-speaking .avatar-frame {
    transform: none;
  }
}
</style>
