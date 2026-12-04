<script setup>
const props = defineProps({
  /** 可点击卡片：补上 role/tabindex 与回车、空格触发，键盘也能打开详情 */
  clickable: { type: Boolean, default: false },
  risk: { type: Boolean, default: false },
  off: { type: Boolean, default: false },
  as: { type: String, default: 'article' }
})

const emit = defineEmits(['click'])

function handleClick(event) {
  if (!props.clickable) return
  emit('click', event)
}

function handleKeydown(event) {
  if (!props.clickable) return
  if (event.key !== 'Enter' && event.key !== ' ') return
  event.preventDefault()
  emit('click', event)
}
</script>

<template>
  <component
    :is="as"
    class="admin-mobile-card"
    :class="{ 'is-clickable': clickable, risk, off }"
    :role="clickable ? 'button' : undefined"
    :tabindex="clickable ? 0 : undefined"
    @click="handleClick"
    @keydown="handleKeydown"
  >
    <slot />
  </component>
</template>
