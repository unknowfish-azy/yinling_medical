<script setup>
/**
 * 通用面板占位组件：用于左侧健康面板、右侧控制面板等。
 * 只负责容器与标题，内容由 slot 传入，不引入业务逻辑。
 */
defineProps({
  title: { type: String, required: true },
  hint: { type: String, default: '' }
})
</script>

<template>
  <section class="twin-panel">
    <header class="head">
      <h2>{{ title }}</h2>
      <p v-if="hint" class="hint">{{ hint }}</p>
    </header>
    <div class="body">
      <slot />
    </div>
  </section>
</template>

<style scoped>
.twin-panel {
  display: flex;
  flex-direction: column;
  min-height: 0;
  padding: 16px;
  background: rgba(255, 255, 255, 0.78);
  border: 1px solid #d5e2de;
  border-radius: 18px;
}

.head h2 {
  margin: 0;
  font-size: 17px;
  color: #1f2d2b;
}

.hint {
  margin: 4px 0 0;
  font-size: 13px;
  line-height: 1.5;
  color: #6b7b78;
}

.body {
  margin-top: 12px;
  min-height: 0;
}
</style>
