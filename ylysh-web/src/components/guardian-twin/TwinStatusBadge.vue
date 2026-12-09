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
  padding: 8px 15px;
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text-sub);
  background: rgba(255, 253, 248, 0.86);
  border: 1px solid var(--app-border);
  border-radius: 999px;
  box-shadow: var(--app-shadow-sm);
  backdrop-filter: blur(8px);
}

.twin-badge .dot {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  background: var(--app-primary);
  box-shadow: 0 0 0 4px var(--app-primary-soft);
}

.twin-badge.is-off .dot {
  background: #b45309;
  box-shadow: 0 0 0 4px var(--app-accent-soft);
}

.twin-badge .sep {
  color: var(--app-text-muted);
}

.twin-badge .scene {
  color: var(--app-primary);
  font-weight: 700;
}
</style>
