import { computed, ref } from 'vue'

/**
 * 全局 SOS 状态
 *
 * 呼救是最高优先级：弹窗或顶部告警条出现时，悬浮数字人必须让出交互层，
 * 不能压住「我已知晓 / 立即处理 / 拨打老人电话」等关键按钮。
 * 用独立的小单例共享状态，避免在组件里靠 DOM 选择器互相探测。
 */
const sosDialogOpen = ref(false)
const sosBarVisible = ref(false)
const sosActive = computed(() => sosDialogOpen.value || sosBarVisible.value)

function setSosDialogOpen(open) {
  sosDialogOpen.value = Boolean(open)
}

function setSosBarVisible(visible) {
  sosBarVisible.value = Boolean(visible)
}

export function useSosState() {
  return {
    sosDialogOpen,
    sosBarVisible,
    sosActive,
    setSosDialogOpen,
    setSosBarVisible
  }
}