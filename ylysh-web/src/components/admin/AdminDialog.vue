<script setup>
defineOptions({ inheritAttrs: false })

defineProps({
  modelValue: { type: Boolean, default: false },
  title: { type: String, default: '' },
  width: { type: String, default: 'min(520px, 94vw)' }
})

const emit = defineEmits(['update:modelValue'])
</script>

<template>
  <el-dialog
    v-bind="$attrs"
    class="admin-dialog"
    append-to-body
    :model-value="modelValue"
    :title="title"
    :width="width"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <slot />
    <template v-if="$slots.footer" #footer>
      <slot name="footer" />
    </template>
  </el-dialog>
</template>
