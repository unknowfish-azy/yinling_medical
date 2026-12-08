<script setup>
/**
 * 数字伙伴状态角标（占位组件）。
 * 仅展示在线状态与当前场景，不发起请求、不修改业务状态。
 */
const SCENE_LABEL = { home: '家庭陪伴', showcase: '独立展示' }

defineProps({
  online: { type: Boolean, default: true },
  scene: { type: String, default: 'home' }
})
</script>

<template>
  <div class="twin-badge" :class="{ 'is-off': !online }">
    <span class="dot" aria-hidden="true" />
    <span class="txt">{{ online ? '数字伙伴在线' : '连接中断' }}</span>
    <span class="sep" aria-hidden="true">·</span>
    <span class="scene">{{ SCENE_LABEL[scene] || scene }}</span>
  </div>
</template>

<style scoped>
.twin-badge {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 8px 14px;
  font-size: 15px;
  color: #1f2d2b;
  background: rgba(255, 255, 255, 0.82);
  border: 1px solid #c9d6d2;
  border-radius: 999px;
}

.twin-badge .dot {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  background: #0f766e;
}

.twin-badge.is-off .dot {
  background: #b45309;
}

.twin-badge .sep {
  color: #9aa9a5;
}

.twin-badge .scene {
  color: #0f766e;
  font-weight: 600;
}
</style>
