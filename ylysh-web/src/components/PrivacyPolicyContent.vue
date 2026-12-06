<script setup>
import { PRIVACY_SECTIONS, PRIVACY_TITLE, PRIVACY_UPDATED_AT, PRIVACY_VERSION } from '../constants/privacyPolicy'

defineProps({
  // 弹窗内使用紧凑排版，独立页面使用宽松排版
  compact: { type: Boolean, default: false }
})
</script>

<template>
  <article class="policy" :class="{ compact }">
    <header class="policy-head">
      <h1>{{ PRIVACY_TITLE }}</h1>
      <p class="meta">版本 {{ PRIVACY_VERSION }} · 更新于 {{ PRIVACY_UPDATED_AT }}</p>
      <p class="lead">
        银铃药守用于家庭用药照护。我们只在你授权后处理必要信息，
        所有健康数据都需要你或家属确认后才会用于用药计划。
      </p>
    </header>
    <section v-for="section in PRIVACY_SECTIONS" :key="section.title" class="section">
      <h2>{{ section.title }}</h2>
      <p v-for="(paragraph, index) in section.paragraphs" :key="index">{{ paragraph }}</p>
    </section>
  </article>
</template>

<style scoped>
.policy {
  color: #1f2937;
  line-height: 1.85;
  font-size: 14px;
}
.policy.compact {
  font-size: 13px;
  line-height: 1.75;
}
.policy-head h1 {
  margin: 0 0 6px;
  font-size: 20px;
  letter-spacing: -0.2px;
}
.policy.compact .policy-head h1 {
  font-size: 18px;
}
.meta {
  margin: 0 0 12px;
  color: #9ca3af;
  font-size: 12px;
}
.lead {
  margin: 0 0 18px;
  padding: 10px 12px;
  border-radius: 10px;
  background: #f3f7fb;
  color: #374151;
}
.section {
  margin-bottom: 16px;
}
.section h2 {
  margin: 0 0 6px;
  font-size: 14.5px;
  color: #111827;
}
.section p {
  margin: 0 0 6px;
}
@media (max-width: 640px) {
  .policy {
    font-size: 13.5px;
  }
}
</style>