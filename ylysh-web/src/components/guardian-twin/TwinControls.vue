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
.twin-controls {
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding: 20px;
}

.group h2 {
  margin: 0 0 10px;
  font-size: 16px;
  color: #5b6b66;
}

.row {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
}

.btn {
  min-height: 52px;
  min-width: 72px;
  padding: 0 18px;
  font-size: 18px;
  color: #1f2d2b;
  background: #fff;
  border: 2px solid #c9d6d2;
  border-radius: 12px;
}

.btn.on {
  color: #fff;
  background: #0f766e;
  border-color: #0f766e;
}

.hint {
  margin: 10px 0 0;
  font-size: 14px;
  color: #6b7a76;
}

.twin-controls.disabled {
  opacity: 0.55;
}

.twin-controls.disabled .btn {
  cursor: not-allowed;
}
</style>
