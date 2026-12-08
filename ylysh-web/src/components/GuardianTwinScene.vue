<script setup>
/**
 * 数字伙伴 3D 场景容器。
 *
 * 只负责「渲染 + 状态表现」：业务事实一律由后端经 TwinEventBridge 驱动，
 * 组件内不产生 confirmed/emergency。加载失败交给 TwinFallback，业务不中断。
 */
import { onMounted, ref } from 'vue'
import { useGuardianTwin } from '../composables/useGuardianTwin'
import { openTwinStream } from '../bridge/TwinEventBridge'
import TwinFallback from './guardian-twin/TwinFallback.vue'

const props = defineProps({
  subjectId: { type: String, default: '' },
  scene: { type: String, default: 'home' },
  modelUrl: { type: String, default: '' }
})

const emit = defineEmits(['ready', 'unsupported'])

const host = ref(null)
const twin = useGuardianTwin()
let closeStream = null

async function mount() {
  const result = await twin.init(host.value, {
    scene: props.scene,
    modelUrl: props.modelUrl || undefined
  })
  if (!result) {
    emit('unsupported', twin.state.error)
    return
  }
  emit('ready', { clips: Object.keys(result.asset.clips) })
}

onMounted(async () => {
  await mount()
  if (props.subjectId && twin.state.ready) {
    closeStream = openTwinStream(props.subjectId, (next) => twin.setState(next))
  }
})

function retry() {
  closeStream?.()
  closeStream = null
  twin.destroy()
  mount()
}

defineExpose({
  state: twin.state,
  setState: twin.setState,
  setScene: twin.setScene,
  setExpression: twin.setExpression,
  toggleRotate: twin.toggleRotate,
  resetView: twin.resetView,
  retry
})
</script>

<template>
  <div class="guardian-twin">
    <div ref="host" class="gt-host" />
    <TwinFallback
      v-if="twin.state.degraded"
      :message="twin.state.error"
      :status="twin.state.character"
      @retry="retry"
    />
    <slot />
  </div>
</template>

<style scoped>
.guardian-twin {
  position: relative;
  display: block;
  width: 100%;
  min-height: 420px;
  overflow: hidden;
  border-radius: 20px;
  background: radial-gradient(circle at 50% 28%, #f4faf8 0%, #dceeeb 100%);
}

.gt-host {
  display: block;
  width: 100%;
  height: 100%;
  min-height: 420px;
}
</style>
