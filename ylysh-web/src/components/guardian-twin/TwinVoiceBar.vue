<script setup>
/**
 * 底部语音交互占位组件。
 * 仅展示麦克风、输入、停止等控件外观，不接入 ASR/TTS 与业务事件。
 */
</script>

<template>
  <div class="twin-voice">
    <button type="button" class="mic" aria-label="语音输入（占位）">
      <span class="mic-icon" aria-hidden="true" />
      按住说话
    </button>
    <div class="input" aria-label="文字输入（占位）">和伙伴说点什么…</div>
    <button type="button" class="stop" aria-label="停止播报（占位）">停止</button>
  </div>
</template>

<style scoped>
.twin-voice {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 14px;
  background: rgba(255, 255, 255, 0.9);
  border: 1px solid #d5e2de;
  border-radius: 18px;
}

.mic {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-height: 52px;
  padding: 0 18px;
  font-size: 17px;
  color: #ffffff;
  background: #0f766e;
  border: none;
  border-radius: 14px;
  white-space: nowrap;
}

.mic-icon {
  width: 12px;
  height: 16px;
  border-radius: 6px;
  background: rgba(255, 255, 255, 0.9);
}

.input {
  flex: 1;
  min-height: 52px;
  display: flex;
  align-items: center;
  padding: 0 16px;
  font-size: 17px;
  color: #8b9a97;
  background: #f4f8f7;
  border: 1px solid #e0e9e6;
  border-radius: 14px;
}

.stop {
  min-height: 52px;
  padding: 0 18px;
  font-size: 17px;
  color: #1f2d2b;
  background: #ffffff;
  border: 1px solid #c9d6d2;
  border-radius: 14px;
}
</style>
