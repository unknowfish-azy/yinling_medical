<script setup>
import CaseArchivePanel from '../components/CaseArchivePanel.vue'
</script>

<template>
  <div class="page case-page">
    <div class="page-header">
      <div>
        <h2>老人病例档案</h2>
        <p class="sub">
          把门诊病历、出院小结和检查报告拍下来存好。社区医生看到原件后，随访和用药提醒能更贴合老人实际情况。
          这里只显示您家庭已绑定老人的档案。
        </p>
      </div>
    </div>

    <div class="case-tip">
      <span class="tip-dot"></span>
      上传前请确认已隐去无关人员信息；病例原件只对您家庭、所属社区医护人员与平台管理员可见，所有查看都会留痕。
    </div>

    <CaseArchivePanel mode="family" />
  </div>
</template>

<style scoped>
.case-page {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.case-tip {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 10px 14px;
  border-radius: var(--app-radius-md);
  border: 1px solid #d7ece7;
  background: #f2fbf8;
  color: var(--app-text-sub);
  font-size: 12px;
  line-height: 1.7;
}

.tip-dot {
  flex: none;
  width: 7px;
  height: 7px;
  margin-top: 7px;
  border-radius: 50%;
  background: var(--app-primary);
  box-shadow: 0 0 0 4px rgba(13, 148, 136, 0.12);
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
/* 阅读型外层：标题说明与提示条统一暖白，正文优先可读性 */
.case-page {
  gap: 16px;
}

.case-page .page-header .sub {
  font-size: 12.5px;
  line-height: 1.85;
  color: var(--app-text-sub, #4d605b);
}

.case-tip {
  padding: 12px 16px;
  border: 1px solid rgba(15, 118, 110, 0.16);
  border-radius: var(--app-radius-md, 14px);
  background: linear-gradient(180deg, rgba(61, 214, 191, 0.08), rgba(255, 253, 248, 0.98) 72%);
  color: var(--app-text-sub, #4d605b);
  font-size: 12px;
  line-height: 1.8;
  box-shadow: 0 1px 2px rgba(10, 47, 43, 0.03);
}

.tip-dot {
  margin-top: 8px;
  background: var(--app-mint, #3dd6bf);
  box-shadow: 0 0 0 4px rgba(61, 214, 191, 0.16);
}

@media (max-width: 720px) {
  .case-page {
    gap: 12px;
  }

  .case-tip {
    padding: 10px 12px;
    font-size: 11.5px;
  }
}
</style>
