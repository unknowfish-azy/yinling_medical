<script setup>
import PrivacyPolicyContent from './PrivacyPolicyContent.vue'

defineProps({
  modelValue: { type: Boolean, default: false }
})

const emit = defineEmits(['update:modelValue', 'agree', 'decline'])
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    class="privacy-consent-dialog"
    width="min(680px, 92vw)"
    align-center
    append-to-body
    :show-close="false"
    :close-on-click-modal="false"
    :close-on-press-escape="false"
    :destroy-on-close="true"
    @update:model-value="(value) => emit('update:modelValue', value)"
  >
    <template #header>
      <div class="dialog-head">
        <span class="badge">首次使用需确认</span>
        <h2>隐私协议确认</h2>
        <p>请完整阅读下方协议。不同意将无法进入系统使用照护功能。</p>
      </div>
    </template>

    <div class="policy-scroll">
      <PrivacyPolicyContent compact />
    </div>

    <template #footer>
      <div class="dialog-footer">
        <el-button size="large" @click="emit('decline')">不同意</el-button>
        <el-button type="primary" size="large" @click="emit('agree')">同意并继续</el-button>
      </div>
      <p class="footer-tip">点击"同意并继续"即表示你已阅读并同意本隐私协议。</p>
    </template>
  </el-dialog>
</template>

<style scoped>
.dialog-head h2 {
  margin: 8px 0 4px;
  font-size: 19px;
  color: #111827;
}
.dialog-head p {
  margin: 0;
  color: #6b7280;
  font-size: 13px;
}
.badge {
  display: inline-block;
  padding: 2px 8px;
  border-radius: 999px;
  background: #eef6ff;
  color: #0a84ff;
  font-size: 11px;
  font-weight: 600;
}
.policy-scroll {
  max-height: min(52vh, 460px);
  overflow-y: auto;
  padding: 4px 6px 4px 2px;
  border-top: 1px solid #eef0f4;
  border-bottom: 1px solid #eef0f4;
}
.dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
}
.footer-tip {
  margin: 8px 0 0;
  text-align: right;
  color: #9ca3af;
  font-size: 12px;
}
@media (max-width: 560px) {
  .dialog-footer {
    flex-direction: column-reverse;
  }
  .dialog-footer :deep(.el-button) {
    width: 100%;
    margin-left: 0;
  }
  .footer-tip {
    text-align: center;
  }
}
</style>