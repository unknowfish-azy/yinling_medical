<script setup>
import { computed } from 'vue'

/**
 * 统一状态块：承载列表 / 卡片的加载中、空态、错误态。
 * 不内置任何业务文案，避免各处自行拼接后口径不一。
 */
const props = defineProps({
  type: {
    type: String,
    default: 'empty',
    validator: (value) => ['loading', 'empty', 'error'].includes(value)
  },
  title: {
    type: String,
    default: ''
  },
  description: {
    type: String,
    default: ''
  },
  compact: {
    type: Boolean,
    default: false
  }
})

const DEFAULT_TEXT = {
  loading: { title: '正在加载…', description: '' },
  empty: { title: '暂无内容', description: '' },
  error: { title: '加载失败', description: '请稍后重试' }
}

const displayTitle = computed(() => props.title || DEFAULT_TEXT[props.type].title)
const displayDescription = computed(() => props.description || DEFAULT_TEXT[props.type].description)
const role = computed(() => (props.type === 'error' ? 'alert' : 'status'))
const ariaLive = computed(() => (props.type === 'error' ? 'assertive' : 'polite'))
</script>

<template>
  <div
    class="state-block"
    :class="[`is-${type}`, { 'is-compact': compact }]"
    :role="role"
    :aria-live="ariaLive"
  >
    <span class="state-mark" aria-hidden="true">
      <span v-if="type === 'loading'" class="state-spinner"></span>
      <span v-else-if="type === 'error'" class="state-sign state-sign-error">!</span>
      <span v-else class="state-sign">—</span>
    </span>
    <p class="state-title">{{ displayTitle }}</p>
    <p v-if="displayDescription" class="state-desc">{{ displayDescription }}</p>
    <div v-if="$slots.default" class="state-actions">
      <slot />
    </div>
  </div>
</template>

<style scoped>
.state-block {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 120px;
  padding: 20px 16px;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.92);
  color: #3d4757;
  text-align: center;
}

.state-block.is-compact {
  min-height: 84px;
  padding: 12px;
  gap: 4px;
}

.state-block.is-error {
  color: #b42318;
  background: #fff4f2;
}

.state-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  border-radius: 50%;
  background: rgba(61, 71, 87, 0.08);
}

.state-block.is-error .state-mark {
  background: rgba(180, 35, 24, 0.12);
}

.state-block.is-compact .state-mark {
  width: 26px;
  height: 26px;
}

.state-sign {
  font-size: 18px;
  font-weight: 700;
  line-height: 1;
}

.state-sign-error {
  font-family: Georgia, serif;
}

.state-spinner {
  width: 18px;
  height: 18px;
  border: 2px solid rgba(61, 71, 87, 0.25);
  border-top-color: #3d4757;
  border-radius: 50%;
  animation: state-spin 0.9s linear infinite;
}

@keyframes state-spin {
  to {
    transform: rotate(360deg);
  }
}

.state-title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
}

.state-desc {
  margin: 0;
  max-width: 46em;
  color: #6b7280;
  font-size: 13px;
  line-height: 1.6;
}

.state-block.is-error .state-desc {
  color: #98574f;
}

.state-actions {
  margin-top: 4px;
}
</style>
