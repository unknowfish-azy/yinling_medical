<script setup>
/**
 * 3D 降级视图：WebGL 不可用或模型加载失败时接管。
 *
 * 内容用老人端现有的 2D 形象 GuardianAvatar，保证「形象不消失、业务不断」；
 * 同时给一个重试入口，模型加载失败通常是临时网络问题。
 */
import GuardianAvatar from '../GuardianAvatar.vue'

defineProps({
  message: { type: String, default: '' },
  status: { type: String, default: 'idle' }
})

const emit = defineEmits(['retry'])
</script>

<template>
  <div class="twin-fallback">
    <GuardianAvatar :status="status" :size="168" />
    <p class="tip">{{ message || '3D 形象暂时打不开' }}</p>
    <p class="sub">已切换为 2D 形象，用药确认、语音、呼救不受影响。</p>
    <button type="button" class="retry" @click="emit('retry')">重新加载 3D 形象</button>
  </div>
</template>

<style scoped>
.twin-fallback {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 20px;
  text-align: center;
  background: radial-gradient(circle at 50% 30%, #f4faf8 0%, #dceeeb 100%);
}

.twin-fallback .tip {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
  color: #1f2d2b;
}

.twin-fallback .sub {
  margin: 0;
  font-size: 16px;
  color: #4b5b57;
}

.twin-fallback .retry {
  min-height: 52px;
  padding: 0 22px;
  margin-top: 6px;
  font-size: 18px;
  color: #fff;
  background: #0f766e;
  border: none;
  border-radius: 12px;
}
</style>
