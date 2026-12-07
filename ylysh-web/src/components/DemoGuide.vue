<script setup>
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { resetAllDemo } from '../api/demo'

const route = useRoute()
const router = useRouter()
const visible = ref(false)
const resetting = ref(false)

const steps = [
  { title: '数据看板', desc: '查看今日用药、7 日依从率与异常预警', path: '/dashboard' },
  { title: '数据驾驶舱', desc: '全屏展示，数据实时推送，适合投屏演示', path: '/screen' },
  { title: '紧急呼救监控', desc: '演示 SOS 实时告警、3 分钟升级与处理闭环', path: '/emergency' },
  { title: '异常预警监控', desc: '查看疑似漏服、严重漏服与需关注记录', path: '/alerts' },
  { title: '老人端语音打卡', desc: '新窗口登录老人端，演示语音确认与一键呼救', path: '/elder-login', blank: true }
]

function go(step) {
  visible.value = false
  if (step.blank) {
    window.open(router.resolve(step.path).href, '_blank')
    return
  }
  router.push(step.path)
}

async function resetAll() {
  try {
    await ElMessageBox.confirm(
      '将清空两位老人近 60 天的用药记录与历史呼救，并重新生成包含社区工单的完整演示数据。确定继续？',
      '重置演示数据',
      { confirmButtonText: '立即重置', cancelButtonText: '取消', type: 'warning' }
    )
  } catch {
    return
  }
  resetting.value = true
  try {
    const response = await resetAllDemo()
    const body = response?.data ?? {}
    if (body.code === 0) {
      ElMessage.success(
        `已为 ${body.data?.elders?.join('、') || '绑定老人'} 重建 ${body.data?.createdRecords || 0} 条记录`
      )
      visible.value = false
    } else {
      ElMessage.warning(body.message || '重置失败，请稍后重试')
    }
  } catch {
    // 错误提示由 request 拦截器统一处理
  } finally {
    resetting.value = false
  }
}
</script>

<template>
  <div class="demo-guide">
    <button v-if="route.path !== '/home'" type="button" class="guide-fab" @click="visible = true">演示引导</button>

    <el-drawer v-model="visible" title="演示引导" size="380px">
      <p class="guide-intro">
        建议按顺序演示：数据看板 → 数据驾驶舱 → 老人端语音打卡 → 紧急呼救。
        演示账号：家属 <b>wang / 123456</b>，老人 <b>elder4 / 123456</b>。
      </p>

      <div class="guide-steps">
        <button v-for="(step, index) in steps" :key="step.path" type="button" class="guide-step" @click="go(step)">
          <span class="step-index">{{ index + 1 }}</span>
          <span class="step-body">
            <span class="step-title">{{ step.title }}</span>
            <span class="step-desc">{{ step.desc }}</span>
          </span>
          <span class="step-arrow">›</span>
        </button>
      </div>

      <el-divider />

      <div class="reset-block">
        <p class="reset-title">演示数据一键重建</p>
        <p class="reset-desc">
          重新生成近 60 天的用药记录、历史呼救与社区工单，现场演示不怕数据被点乱。
        </p>
        <el-button type="primary" :loading="resetting" class="reset-btn" @click="resetAll">
          重置全部演示数据
        </el-button>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
.guide-fab {
  position: fixed;
  right: 24px;
  bottom: 28px;
  z-index: 1500;
  padding: 11px 20px;
  font-size: 14px;
  font-weight: 650;
  color: #06322c;
  background: linear-gradient(135deg, #d8fff7, #8ff2e2);
  border: 1px solid rgba(255, 255, 255, 0.7);
  border-radius: 999px;
  box-shadow: 0 14px 28px -14px rgba(15, 118, 110, 0.5);
  cursor: pointer;
  transition: transform 0.15s ease, box-shadow 0.15s ease;
}

.guide-fab:hover {
  transform: translateY(-2px);
  box-shadow: 0 18px 32px -14px rgba(15, 118, 110, 0.55);
}

.guide-intro {
  margin: 0 0 16px;
  font-size: 13px;
  line-height: 1.7;
  color: var(--app-text-sub, #4d605b);
}

.guide-steps {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.guide-step {
  display: flex;
  align-items: center;
  gap: 12px;
  width: 100%;
  padding: 13px 15px;
  text-align: left;
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: 14px;
  cursor: pointer;
  transition: background 0.15s ease, border-color 0.15s ease, transform 0.15s ease;
}

.guide-step:hover {
  background: var(--app-surface, #fffdf8);
  border-color: var(--app-border-strong, rgba(16, 39, 36, 0.16));
  transform: translateY(-1px);
}

.step-index {
  flex: none;
  width: 25px;
  height: 25px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
  font-weight: 700;
  color: var(--app-primary, #0f766e);
  background: var(--app-primary-soft, #e9f4f1);
  border-radius: 50%;
}

.step-body {
  display: flex;
  flex-direction: column;
  gap: 2px;
  flex: 1;
}

.step-title {
  font-size: 14px;
  font-weight: 650;
  color: var(--app-text, #102724);
}

.step-desc {
  font-size: 12px;
  color: var(--app-text-muted, #8a9a94);
}

.step-arrow {
  color: var(--app-text-muted, #8a9a94);
  font-size: 18px;
}

.reset-title {
  margin: 0 0 6px;
  font-size: 14px;
  font-weight: 650;
  color: var(--app-text, #102724);
}

.reset-desc {
  margin: 0 0 12px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--app-text-muted, #8a9a94);
}

.reset-btn {
  width: 100%;
}
</style>
