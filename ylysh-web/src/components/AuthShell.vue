<script setup>
defineProps({
  portal: { type: String, default: '家属端' },
  title: { type: String, default: '让风险主动浮现，让干预协同发生' },
  subtitle: {
    type: String,
    default: 'AI 多人群数字孪生主动守护平台，以老年多重用药安全为首个验证场景。'
  },
  features: {
    type: Array,
    default: () => ['数字孪生主动感知风险', '多智能体协同干预', '家庭 · 社区 · 专业角色共治']
  },
  brand: { type: String, default: '银铃药守' },
  // 管理端/社区端使用冷色玻璃，家属端与老人端保持暖纸
  tone: { type: String, default: 'warm' }
})
</script>

<template>
  <div class="auth-shell" :class="`tone-${tone}`">
    <aside class="auth-brand">
      <div class="brand-orb orb-a"></div>
      <div class="brand-orb orb-b"></div>

      <div class="brand-top">
        <div class="brand-logo">铃</div>
        <div class="brand-name">
          {{ brand }}
          <span>{{ portal }}</span>
        </div>
      </div>

      <div class="brand-copy">
        <p class="brand-eyebrow">DIGITAL TWIN GUARDIAN · PROACTIVE CARE</p>
        <h1>{{ title }}</h1>
        <p class="brand-sub">{{ subtitle }}</p>
      </div>

      <ul class="feature-list">
        <li v-for="item in features" :key="item">
          <span class="tick"></span>
          {{ item }}
        </li>
      </ul>

      <div class="brand-foot">
        <span>长者守护</span>
        <span class="sep"></span>
        <span>家庭协同</span>
        <span class="sep"></span>
        <span>社区照护</span>
        <span class="sep"></span>
        <span>专业支持</span>
      </div>
    </aside>

    <main class="auth-main">
      <div class="mobile-brand">
        <div class="brand-logo small">铃</div>
        <div>
          <div class="mobile-name">{{ brand }}</div>
          <div class="mobile-portal">{{ portal }}</div>
        </div>
      </div>

      <div class="auth-card">
        <slot></slot>
      </div>

      <div class="auth-footer">
        <slot name="footer"></slot>
      </div>
    </main>
  </div>
</template>

<style scoped>
.auth-shell {
  min-height: 100vh;
  display: grid;
  grid-template-columns: minmax(380px, 46%) minmax(0, 1fr);
  background:
    radial-gradient(900px 520px at 86% 6%, rgba(217, 154, 78, 0.07), transparent 62%),
    #f4f1e9;
}

/* 冷色版本：管理端与社区端登录页，与后台玻璃体系同色温 */
.auth-shell.tone-cool {
  --app-surface: rgba(255, 255, 255, 0.9);
  --app-surface-2: rgba(255, 255, 255, 0.65);
  --app-border: rgba(30, 84, 116, 0.14);
  --app-border-strong: rgba(30, 84, 116, 0.22);
  --el-text-color-primary: var(--b-text);
  --el-text-color-regular: var(--b-text-sub);
  --el-text-color-placeholder: #7c93a3;
  --el-border-color: rgba(30, 84, 116, 0.16);
  --el-fill-color-blank: #ffffff;
  --el-bg-color: #ffffff;
  background:
    radial-gradient(900px 520px at 86% 6%, rgba(125, 211, 252, 0.18), transparent 62%),
    #eaf2f8;
}

.auth-shell.tone-cool :deep(.el-input__wrapper) {
  background: rgba(255, 255, 255, 0.92);
  box-shadow: 0 0 0 1px rgba(30, 84, 116, 0.18) inset;
}

.auth-shell.tone-cool :deep(.el-input__wrapper.is-focus) {
  box-shadow: 0 0 0 1px #0ea5e9 inset, 0 0 0 4px rgba(14, 165, 233, 0.14);
}

.auth-shell.tone-cool :deep(.el-input__inner::placeholder) {
  color: #7c93a3;
}

.auth-shell.tone-cool .auth-brand {
  background: radial-gradient(120% 140% at 85% -10%, #12657c 0%, #0a3d52 46%, #052029 100%);
}

.auth-shell.tone-cool .orb-a {
  background: radial-gradient(circle, rgba(56, 189, 248, 0.3), transparent 66%);
}

.auth-shell.tone-cool .orb-b {
  background: radial-gradient(circle, rgba(129, 140, 248, 0.22), transparent 66%);
}

.auth-shell.tone-cool .brand-logo {
  color: #06293a;
  background: linear-gradient(140deg, #bae6fd, #7dd3fc);
  box-shadow: 0 12px 26px -10px rgba(125, 211, 252, 0.6);
}

.auth-shell.tone-cool .tick {
  border-color: rgba(125, 211, 252, 0.65);
  background:
    linear-gradient(#7dd3fc, #7dd3fc) center / 6px 1.5px no-repeat,
    linear-gradient(#7dd3fc, #7dd3fc) center / 1.5px 6px no-repeat;
}

.auth-shell.tone-cool .auth-card {
  background: rgba(255, 255, 255, 0.88);
  border-color: rgba(30, 84, 116, 0.14);
  box-shadow:
    0 30px 70px -34px rgba(12, 52, 82, 0.35),
    0 2px 8px rgba(15, 23, 42, 0.02);
  backdrop-filter: blur(16px) saturate(1.2);
  -webkit-backdrop-filter: blur(16px) saturate(1.2);
}

/* 左侧品牌区 */
.auth-brand {
  position: relative;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  padding: 44px 52px 36px;
  color: #eafffb;
  background: radial-gradient(120% 140% at 85% -10%, #1a7d72 0%, #0c4a45 46%, #052b28 100%);
}

.auth-brand::after {
  content: '';
  position: absolute;
  inset: 0;
  pointer-events: none;
  background-image:
    linear-gradient(rgba(255, 255, 255, 0.045) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.045) 1px, transparent 1px);
  background-size: 38px 38px;
  -webkit-mask-image: radial-gradient(90% 80% at 70% 15%, #000 18%, transparent 78%);
  mask-image: radial-gradient(90% 80% at 70% 15%, #000 18%, transparent 78%);
}

.brand-orb {
  position: absolute;
  border-radius: 50%;
  pointer-events: none;
}

.orb-a {
  width: 420px;
  height: 420px;
  right: -160px;
  top: -190px;
  background: radial-gradient(circle, rgba(45, 212, 191, 0.32), transparent 66%);
}

.orb-b {
  width: 320px;
  height: 320px;
  left: -140px;
  bottom: -170px;
  background: radial-gradient(circle, rgba(245, 158, 11, 0.16), transparent 66%);
}

.brand-top {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: 12px;
}

.brand-logo {
  width: 46px;
  height: 46px;
  border-radius: 14px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 22px;
  font-weight: 700;
  color: #053b36;
  background: linear-gradient(140deg, #7ff0de, #5eead4);
  box-shadow: 0 12px 26px -10px rgba(94, 234, 212, 0.65);
}

.brand-logo.small {
  width: 38px;
  height: 38px;
  border-radius: 12px;
  font-size: 18px;
}

.brand-name {
  display: flex;
  align-items: baseline;
  gap: 8px;
  font-size: 17px;
  font-weight: 650;
  letter-spacing: 0.02em;
}

.brand-name span {
  padding: 2px 8px;
  font-size: 11px;
  font-weight: 500;
  color: rgba(234, 255, 251, 0.72);
  background: rgba(255, 255, 255, 0.08);
  border: 1px solid rgba(255, 255, 255, 0.12);
  border-radius: 999px;
}

.brand-copy {
  position: relative;
  z-index: 1;
  margin-top: auto;
  padding-top: 60px;
}

.brand-eyebrow {
  margin: 0 0 14px;
  font-size: 10.5px;
  font-weight: 600;
  letter-spacing: 0.2em;
  color: rgba(234, 255, 251, 0.5);
}

.brand-copy h1 {
  margin: 0;
  max-width: 12em;
  font-size: clamp(28px, 2.6vw, 40px);
  font-weight: 680;
  line-height: 1.28;
  letter-spacing: -0.8px;
}

.brand-sub {
  max-width: 26em;
  margin: 16px 0 0;
  font-size: 13.5px;
  line-height: 1.8;
  color: rgba(234, 255, 251, 0.6);
}

.feature-list {
  position: relative;
  z-index: 1;
  display: flex;
  flex-wrap: wrap;
  gap: 10px 18px;
  margin: 30px 0 0;
  padding: 0;
  list-style: none;
}

.feature-list li {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
  color: rgba(234, 255, 251, 0.75);
}

.tick {
  width: 14px;
  height: 14px;
  border-radius: 50%;
  border: 1px solid rgba(94, 234, 212, 0.6);
  background:
    linear-gradient(#5eead4, #5eead4) center / 6px 1.5px no-repeat,
    linear-gradient(#5eead4, #5eead4) center / 1.5px 6px no-repeat;
  opacity: 0.9;
}

.brand-foot {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: auto;
  padding-top: 40px;
  font-size: 11px;
  letter-spacing: 0.08em;
  color: rgba(234, 255, 251, 0.38);
}

.brand-foot .sep {
  width: 3px;
  height: 3px;
  border-radius: 50%;
  background: rgba(234, 255, 251, 0.3);
}

/* 右侧表单区 */
.auth-main {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 40px 24px;
}

.mobile-brand {
  display: none;
}

.auth-card {
  width: 100%;
  max-width: 440px;
  padding: 36px 36px 28px;
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: 26px;
  box-shadow:
    0 30px 70px -34px rgba(10, 47, 43, 0.4),
    0 2px 8px rgba(15, 23, 42, 0.02);
  animation: cardIn 0.45s cubic-bezier(0.22, 0.61, 0.36, 1) both;
}

@keyframes cardIn {
  from {
    opacity: 0;
    transform: translateY(12px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}

/* 左侧文案分三层入场：标题先到、清单随后、页脚最后落位。
   用 backwards 保留首帧，动画结束后不残留 transform */
.brand-copy,
.feature-list,
.brand-foot {
  animation: authRise 0.62s cubic-bezier(0.22, 1, 0.36, 1) backwards;
}

.brand-copy {
  animation-delay: 90ms;
}

.feature-list {
  animation-delay: 200ms;
}

.brand-foot {
  animation-delay: 310ms;
}

@keyframes authRise {
  from {
    opacity: 0;
    transform: translate3d(0, 14px, 0);
  }
}

/* 两团光斑错开周期缓慢漂移，静止的登录页也不会显得「死」 */
.orb-a {
  animation: orbDrift 15s ease-in-out infinite alternate;
}

.orb-b {
  animation: orbDrift 19s ease-in-out infinite alternate-reverse;
}

@keyframes orbDrift {
  from {
    transform: translate3d(0, 0, 0) scale(1);
  }
  to {
    transform: translate3d(-26px, 20px, 0) scale(1.08);
  }
}

.auth-footer {
  width: 100%;
  max-width: 440px;
  margin-top: 14px;
  display: flex;
  justify-content: center;
  flex-wrap: wrap;
  gap: 8px 18px;
}

@media (max-width: 960px) {
  .auth-shell {
    grid-template-columns: minmax(0, 1fr);
  }

  .auth-brand {
    display: none;
  }

  .auth-main {
    justify-content: flex-start;
    padding: 28px 16px 36px;
  }

  .mobile-brand {
    display: flex;
    align-items: center;
    gap: 10px;
    width: 100%;
    max-width: 440px;
    margin-bottom: 16px;
  }

  .mobile-name {
    font-size: 16px;
    font-weight: 650;
    color: #10302c;
  }

  .mobile-portal {
    font-size: 12px;
    color: var(--app-text-muted);
  }

  .auth-card {
    padding: 26px 22px 22px;
    border-radius: 20px;
  }
}
</style>

<style scoped>
/* ============================================================================
   家属端登录：iOS 26 液态玻璃皮肤
   ----------------------------------------------------------------------------
   只有 tone="ios" 的家属端登录命中；老人端、社区端、管理端保持原样。
   ========================================================================== */
.auth-shell.tone-ios {
  --app-surface: rgba(255, 255, 255, 0.84);
  --app-surface-2: rgba(255, 255, 255, 0.6);
  --app-border: rgba(60, 60, 67, 0.14);
  --app-border-strong: rgba(60, 60, 67, 0.22);
  --app-text: #1c1c1e;
  --app-text-muted: rgba(60, 60, 67, 0.56);
  --el-text-color-primary: #1c1c1e;
  --el-text-color-regular: #3a3a3c;
  --el-border-color: rgba(60, 60, 67, 0.16);
  --el-fill-color-blank: #ffffff;
  --el-bg-color: #ffffff;
  background:
    radial-gradient(880px 560px at 8% -12%, rgba(0, 122, 255, 0.12), transparent 62%),
    radial-gradient(760px 520px at 96% -4%, rgba(175, 82, 222, 0.1), transparent 64%),
    #f2f2f7;
}

.auth-shell.tone-ios .auth-brand {
  background:
    radial-gradient(120% 140% at 84% -12%, rgba(255, 255, 255, 0.32), transparent 58%),
    radial-gradient(90% 120% at 0% 110%, rgba(255, 159, 10, 0.3), transparent 60%),
    linear-gradient(135deg, #0a84ff 0%, #5e5ce6 52%, #af52de 88%);
}

.auth-shell.tone-ios .auth-brand::after {
  display: none;
}

.auth-shell.tone-ios .orb-a {
  background: radial-gradient(circle, rgba(255, 255, 255, 0.34), transparent 66%);
}

.auth-shell.tone-ios .orb-b {
  background: radial-gradient(circle, rgba(255, 214, 10, 0.28), transparent 68%);
}

.auth-shell.tone-ios .brand-logo {
  color: #ffffff;
  background: rgba(255, 255, 255, 0.2);
  border: 1px solid rgba(255, 255, 255, 0.34);
  box-shadow:
    inset 0 1px 0 rgba(255, 255, 255, 0.42),
    0 12px 26px -14px rgba(6, 20, 45, 0.5);
  backdrop-filter: blur(20px) saturate(180%);
}

.auth-shell.tone-ios .brand-name span {
  background: rgba(255, 255, 255, 0.16);
  border-color: rgba(255, 255, 255, 0.24);
}

/* 手机上品牌区隐藏，logo 落在浅色背景上，换回实色渐变保证对比度 */
.auth-shell.tone-ios .brand-logo.small {
  color: #ffffff;
  background: linear-gradient(145deg, #7ae7ff, #0a84ff 55%, #5e5ce6);
  border: none;
  box-shadow: 0 10px 22px -12px rgba(10, 132, 255, 0.7);
}

.auth-shell.tone-ios .tick {
  border-color: rgba(255, 255, 255, 0.6);
  background:
    linear-gradient(#ffffff, #ffffff) center / 6px 1.5px no-repeat,
    linear-gradient(#ffffff, #ffffff) center / 1.5px 6px no-repeat;
}

.auth-shell.tone-ios .auth-card {
  padding: 34px;
  background: rgba(255, 255, 255, 0.84);
  border: 1px solid rgba(255, 255, 255, 0.8);
  border-radius: 30px;
  box-shadow:
    0 1px 1px rgba(15, 23, 42, 0.03),
    0 40px 100px -44px rgba(15, 23, 42, 0.5),
    inset 0 1px 0 rgba(255, 255, 255, 0.95);
  backdrop-filter: blur(36px) saturate(180%);
  -webkit-backdrop-filter: blur(36px) saturate(180%);
}

.auth-shell.tone-ios :deep(.el-tabs__nav-wrap) {
  display: inline-block;
  padding: 3px;
  border-radius: 12px;
  background: rgba(118, 118, 128, 0.08);
}

.auth-shell.tone-ios :deep(.el-tabs__nav-wrap::after) {
  display: none;
}

.auth-shell.tone-ios :deep(.el-tabs__nav) {
  border: none;
}

.auth-shell.tone-ios :deep(.el-tabs__item) {
  height: 32px;
  line-height: 32px;
  padding: 0 16px;
  border-radius: 9px;
  font-size: 13px;
  font-weight: 600;
  color: rgba(60, 60, 67, 0.6);
}

.auth-shell.tone-ios :deep(.el-tabs__item.is-active) {
  color: #1c1c1e;
  background: #ffffff;
  box-shadow: 0 1px 3px rgba(15, 23, 42, 0.14);
}

.auth-shell.tone-ios :deep(.el-tabs__active-bar) {
  display: none;
}

.auth-shell.tone-ios :deep(.el-input__wrapper) {
  border-radius: 12px;
  background: rgba(118, 118, 128, 0.08);
  box-shadow: none;
}

.auth-shell.tone-ios :deep(.el-input__wrapper.is-focus) {
  background: #ffffff;
  box-shadow: 0 0 0 2px rgba(0, 122, 255, 0.9), 0 0 0 6px rgba(0, 122, 255, 0.12);
}

.auth-shell.tone-ios :deep(.el-button--primary) {
  border-color: transparent;
  border-radius: 14px;
  background-image: linear-gradient(180deg, #3a9bff, #007aff);
  box-shadow: 0 10px 22px -14px rgba(0, 122, 255, 0.8);
}

.auth-shell.tone-ios :deep(.el-button--primary:hover) {
  background-image: linear-gradient(180deg, #4aa6ff, #0a84ff);
}

.auth-shell.tone-ios .mobile-name {
  color: #1c1c1e;
}

/* iOS Safari 输入框小于 16px 会自动放大页面，社区端/管理端登录统一到 16px */
@media (max-width: 640px) {
  :deep(.el-input__inner) {
    font-size: 16px;
  }
}
</style>
