<script setup>
/**
 * 独立展示页控制面板。
 *
 * 只发意图给场景（动作/表情/环境/镜头），不碰任何业务状态；
 * 按钮按老年适配：字号 ≥18px、点击区 ≥52px。
 */
const ACTIONS = [
  { key: 'idle', label: '待命' },
  { key: 'listening', label: '聆听' },
  { key: 'thinking', label: '思考' },
  { key: 'speaking', label: '回答' },
  { key: 'alert', label: '提醒' }
]

const EXPRESSIONS = [
  { key: 'neutral', label: '平静' },
  { key: 'smile', label: '微笑' },
  { key: 'concerned', label: '关切' },
  { key: 'alert', label: '提醒' }
]

defineProps({
  state: { type: String, default: 'idle' },
  expression: { type: String, default: 'neutral' },
  scene: { type: String, default: 'home' },
  autoRotate: { type: Boolean, default: false },
  // 加载中与降级时停用控制，避免用户对着未就绪的场景操作
  disabled: { type: Boolean, default: false }
})

const emit = defineEmits(['state', 'expression', 'scene', 'toggle-rotate', 'reset-view'])
</script>

<template>
  <div class="twin-controls" :class="{ disabled }">
    <section class="group">
      <h2>动作</h2>
      <div class="row">
        <button
          v-for="item in ACTIONS"
          :key="item.key"
          type="button"
          class="btn"
          :class="{ on: state === item.key }"
          :disabled="disabled"
          @click="emit('state', item.key)"
        >
          {{ item.label }}
        </button>
      </div>
    </section>

    <section class="group">
      <h2>表情</h2>
      <div class="row">
        <button
          v-for="item in EXPRESSIONS"
          :key="item.key"
          type="button"
          class="btn"
          :class="{ on: expression === item.key }"
          :disabled="disabled"
          @click="emit('expression', item.key)"
        >
          {{ item.label }}
        </button>
      </div>
    </section>

    <section class="group">
      <h2>环境</h2>
      <div class="row">
        <button
          type="button"
          class="btn"
          :class="{ on: scene === 'home' }"
          :disabled="disabled"
          @click="emit('scene', 'home')"
        >
          家庭陪伴
        </button>
        <button
          type="button"
          class="btn"
          :class="{ on: scene === 'showcase' }"
          :disabled="disabled"
          @click="emit('scene', 'showcase')"
        >
          独立展示
        </button>
      </div>
    </section>

    <section class="group">
      <h2>镜头</h2>
      <div class="row">
        <button
          type="button"
          class="btn"
          :class="{ on: autoRotate }"
          :disabled="disabled"
          @click="emit('toggle-rotate')"
        >
          自动旋转
        </button>
        <button type="button" class="btn" :disabled="disabled" @click="emit('reset-view')">复位</button>
      </div>
      <p class="hint">提示：拖动可旋转，滚轮或双指可缩放。</p>
    </section>
  </div>
</template>

<style scoped>
/* 与全站「静谧医疗科技」设计系统对齐：暖纸面卡片 + 青绿主色 + 大圆角柔影 */
.twin-controls {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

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

/* 分组标题左侧的细光柱，与页面标题同一套「模块起点」标记 */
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
  gap: 10px;
}

.btn {
  min-height: 52px;
  min-width: 76px;
  padding: 0 18px;
  font-size: 17px;
  font-weight: 600;
  color: var(--app-text-sub);
  background: var(--app-surface-2);
  border: 1px solid var(--app-border-strong);
  border-radius: var(--app-radius-md);
  box-shadow: var(--app-shadow-sm);
}

.btn:hover:not(:disabled) {
  color: var(--app-primary);
  border-color: var(--page-accent-border);
  transform: translateY(-1px);
  box-shadow: var(--app-shadow-md);
}

.btn:focus-visible {
  outline: 2px solid var(--page-accent);
  outline-offset: 2px;
}

.btn.on {
  color: #fff;
  background: var(--app-primary);
  border-color: var(--app-primary);
  box-shadow: 0 8px 18px -10px var(--page-accent-border);
}

.hint {
  margin: 12px 0 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--app-text-muted);
}

.twin-controls.disabled {
  opacity: 0.55;
}

.twin-controls.disabled .btn {
  cursor: not-allowed;
}

@media (max-width: 900px) {
  .group {
    padding: 14px 15px 16px;
  }

  .btn {
    flex: 1 1 calc(50% - 10px);
  }
}
</style>
