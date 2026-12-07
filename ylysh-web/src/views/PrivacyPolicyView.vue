<script setup>
import { useRouter } from 'vue-router'
import PrivacyPolicyContent from '../components/PrivacyPolicyContent.vue'

const router = useRouter()

function goBack() {
  if (window.history.length > 1) {
    router.back()
    return
  }
  router.replace('/login')
}
</script>

<template>
  <div class="privacy-page">
    <header class="page-bar">
      <button type="button" class="back" @click="goBack">← 返回</button>
      <span class="brand">灵犀守护</span>
    </header>
    <main class="paper">
      <PrivacyPolicyContent />
      <div class="actions">
        <el-button @click="goBack">我已阅读，返回</el-button>
      </div>
    </main>
  </div>
</template>

<style scoped>
.privacy-page {
  min-height: 100vh;
  background: #f4f1e9;
  padding-bottom: 40px;
}
.page-bar {
  position: sticky;
  top: 0;
  z-index: 2;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 20px;
  background: rgba(255, 255, 255, 0.86);
  border-bottom: 1px solid rgba(16, 39, 36, 0.08);
  backdrop-filter: blur(14px);
}
.back {
  border: none;
  background: transparent;
  color: #0a84ff;
  font-size: 14px;
  cursor: pointer;
  padding: 6px 4px;
}
.brand {
  font-size: 13px;
  font-weight: 650;
  color: #10302c;
  letter-spacing: 0.04em;
}
.paper {
  max-width: 760px;
  margin: 20px auto 0;
  padding: 28px 32px 32px;
  background: #fffdf8;
  border-radius: 20px;
  box-shadow: 0 20px 50px -32px rgba(10, 47, 43, 0.35);
}
.actions {
  margin-top: 24px;
  display: flex;
  justify-content: center;
}
@media (max-width: 640px) {
  .page-bar {
    padding: 10px 14px;
  }
  .paper {
    margin: 12px 12px 0;
    padding: 20px 18px 24px;
    border-radius: 16px;
  }
}
</style>