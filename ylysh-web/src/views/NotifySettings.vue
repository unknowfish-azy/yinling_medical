<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Bell, ChatDotRound, Iphone, Refresh } from '@element-plus/icons-vue'
import {
  getNotifyLogs,
  getNotifyPreference,
  saveNotifyPreference,
  testNotify
} from '../api/notify'

const loading = ref(false)
const saving = ref(false)
const testing = ref(false)
const logsLoading = ref(false)
const logs = ref([])

const form = reactive({
  channels: [],
  feishuWebhook: '',
  phone: '',
  quietStart: '22:00',
  quietEnd: '07:00',
  minSeverity: 'warning'
})

const severityOptions = [
  { value: 'info', label: '全部消息' },
  { value: 'warning', label: '警告及以上' },
  { value: 'critical', label: '仅紧急事件' }
]

const statusMeta = {
  1: { text: '成功', type: 'success' },
  0: { text: '失败', type: 'danger' },
  2: { text: '模拟 / 跳过', type: 'info' }
}

const channelLabel = computed(() => ({
  feishu: '飞书群机器人',
  sms: '短信'
}))

function applyPreference(data) {
  if (!data) return
  form.channels = data.channels ? data.channels.split(',').filter(Boolean) : []
  form.feishuWebhook = data.feishuWebhook || ''
  form.phone = data.phone || ''
  form.quietStart = data.quietStart || '22:00'
  form.quietEnd = data.quietEnd || '07:00'
  form.minSeverity = data.minSeverity || 'warning'
}

async function loadPreference() {
  loading.value = true
  try {
    applyPreference(await getNotifyPreference())
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '通知偏好加载失败')
  } finally {
    loading.value = false
  }
}

async function loadLogs() {
  logsLoading.value = true
  try {
    logs.value = await getNotifyLogs(20)
  } catch {
    // 静默失败，避免打断设置流程
  } finally {
    logsLoading.value = false
  }
}

async function save() {
  if (form.channels.includes('feishu') && !form.feishuWebhook.trim()) {
    ElMessage.warning('已启用飞书通道，请填写群机器人 Webhook')
    return
  }
  if (form.channels.includes('feishu') && !form.feishuWebhook.startsWith('https://open.')) {
    ElMessage.warning('Webhook 需为飞书官方地址（https://open.feishu.cn/...）')
    return
  }
  if (form.channels.includes('sms') && !form.phone.trim()) {
    ElMessage.warning('已启用短信通道，请填写接收手机号')
    return
  }
  saving.value = true
  try {
    const data = await saveNotifyPreference({
      channels: form.channels.join(','),
      feishuWebhook: form.feishuWebhook.trim(),
      phone: form.phone.trim(),
      quietStart: form.quietStart,
      quietEnd: form.quietEnd,
      minSeverity: form.minSeverity
    })
    applyPreference(data)
    ElMessage.success('通知设置已保存')
    loadLogs()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '保存失败')
  } finally {
    saving.value = false
  }
}

async function sendTest() {
  if (!form.channels.length) {
    ElMessage.warning('请先勾选至少一个通知通道并保存')
    return
  }
  testing.value = true
  try {
    const results = await testNotify()
    const failed = results.filter((item) => !item.ok)
    if (failed.length) {
      ElMessage.warning(failed.map((item) => `${channelLabel.value[item.channel] || item.channel}：${item.reason}`).join('；'))
    } else {
      ElMessage.success('测试通知已发送，请查看飞书群或短信记录')
    }
    loadLogs()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '测试发送失败')
  } finally {
    testing.value = false
  }
}

onMounted(() => {
  loadPreference()
  loadLogs()
})
</script>

<template>
  <div class="page notify-page" v-loading="loading">
    <div class="page-header">
      <div>
        <h2>通知设置</h2>
        <p class="sub">紧急呼救、严重漏服与主动巡检预警会按这里的配置推送到家属，不再只停留在站内消息。</p>
      </div>
      <el-button :icon="Refresh" @click="loadPreference">重新加载</el-button>
    </div>

    <div class="notify-layout">
      <el-card class="form-card" shadow="never">
        <template #header>
          <div class="card-head">
            <span>触达通道</span>
            <el-tag type="success" effect="plain" size="small">多通道</el-tag>
          </div>
        </template>

        <el-form label-position="top" class="notify-form">
          <el-form-item label="启用通道">
            <el-checkbox-group v-model="form.channels" class="channel-group">
              <el-checkbox-button value="feishu">
                <el-icon><ChatDotRound /></el-icon>
                飞书群机器人
              </el-checkbox-button>
              <el-checkbox-button value="sms">
                <el-icon><Iphone /></el-icon>
                短信
              </el-checkbox-button>
            </el-checkbox-group>
          </el-form-item>

          <el-form-item label="飞书群机器人 Webhook">
            <el-input
              v-model="form.feishuWebhook"
              placeholder="https://open.feishu.cn/open-apis/bot/v2/hook/..."
              clearable
            />
            <div class="field-tip">在飞书群设置中添加「自定义机器人」后复制 Webhook 地址。</div>
          </el-form-item>

          <el-form-item label="接收短信的手机号">
            <el-input v-model="form.phone" maxlength="20" placeholder="例如 13800000000" clearable />
            <div class="field-tip">演示环境短信通道为模拟发送，会在发送记录中留痕。</div>
          </el-form-item>

          <el-form-item label="免打扰时段">
            <div class="quiet-row">
              <el-time-select
                v-model="form.quietStart"
                start="00:00"
                step="00:30"
                end="23:30"
                placeholder="开始"
              />
              <span class="quiet-sep">至</span>
              <el-time-select
                v-model="form.quietEnd"
                start="00:00"
                step="00:30"
                end="23:30"
                placeholder="结束"
              />
            </div>
            <div class="field-tip">免打扰期间仅紧急呼救等 critical 事件会继续推送。</div>
          </el-form-item>

          <el-form-item label="推送级别">
            <el-radio-group v-model="form.minSeverity">
              <el-radio v-for="item in severityOptions" :key="item.value" :value="item.value">
                {{ item.label }}
              </el-radio>
            </el-radio-group>
          </el-form-item>

          <div class="form-actions">
            <el-button type="primary" :loading="saving" @click="save">保存设置</el-button>
            <el-button :loading="testing" @click="sendTest">发送测试通知</el-button>
          </div>
        </el-form>
      </el-card>

      <div class="side-column">
        <el-card shadow="never" class="tip-card">
          <template #header>
            <div class="card-head">
              <el-icon><Bell /></el-icon>
              <span>触达规则</span>
            </div>
          </template>
          <ul class="rule-list">
            <li><b>紧急呼救</b>：立即推送，忽略免打扰时段。</li>
            <li><b>严重漏服</b>：超时 30 分钟未确认时推送，并自动转社区工单。</li>
            <li><b>疑似漏服</b>：超时 15 分钟按警告级别推送。</li>
            <li><b>主动巡检</b>：风险分 ≥ 60 按紧急级别推送。</li>
            <li><b>去重保护</b>：同一事件同一通道只发送一次，避免重复打扰。</li>
          </ul>
        </el-card>

        <el-card shadow="never" class="tip-card">
          <template #header>
            <div class="card-head">
              <span>短信通道说明</span>
            </div>
          </template>
          <p class="tip-text">
            当前演示环境未接入真实短信网关，启用后会生成完整短信内容并记录到发送日志，
            方便比赛演示完整链路。接入运营商网关时只需替换
            <code>NotificationService.sendSms</code> 的实现。
          </p>
        </el-card>
      </div>
    </div>

    <el-card shadow="never" class="log-card">
      <template #header>
        <div class="card-head">
          <span>最近发送记录</span>
          <el-button text size="small" :loading="logsLoading" @click="loadLogs">刷新</el-button>
        </div>
      </template>
      <el-table :data="logs" size="small" empty-text="还没有发送记录，点击「发送测试通知」试试">
        <el-table-column prop="createdAt" label="时间" width="170" />
        <el-table-column label="通道" width="130">
          <template #default="{ row }">
            <el-tag size="small" effect="plain">{{ channelLabel[row.channel] || row.channel }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="title" label="标题" width="150" show-overflow-tooltip />
        <el-table-column prop="content" label="内容" min-width="220" show-overflow-tooltip />
        <el-table-column label="状态" width="120">
          <template #default="{ row }">
            <el-tag size="small" :type="statusMeta[row.status]?.type || 'info'">
              {{ statusMeta[row.status]?.text || '未知' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="reason" label="结果说明" min-width="180" show-overflow-tooltip />
      </el-table>
    </el-card>
  </div>
</template>

<style scoped>
.notify-layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 340px;
  gap: 18px;
  margin-bottom: 18px;
}

.form-card,
.tip-card,
.log-card {
  border-radius: var(--app-radius-lg);
}

.card-head {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 600;
  color: var(--app-text);
}

.channel-group {
  display: flex;
  gap: 10px;
}

.channel-group :deep(.el-checkbox-button__inner) {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 9px 16px;
  border-radius: var(--app-radius-sm) !important;
}

.quiet-row {
  display: flex;
  align-items: center;
  gap: 10px;
}

.quiet-sep {
  color: var(--app-text-muted);
  font-size: 13px;
}

.field-tip {
  margin-top: 6px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--app-text-muted);
}

.form-actions {
  display: flex;
  gap: 10px;
  padding-top: 6px;
}

.side-column {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.rule-list {
  margin: 0;
  padding-left: 18px;
  font-size: 13px;
  line-height: 1.9;
  color: var(--app-text-sub);
}

.rule-list b {
  color: var(--app-text);
}

.tip-text {
  margin: 0;
  font-size: 13px;
  line-height: 1.8;
  color: var(--app-text-sub);
}

.tip-text code {
  padding: 1px 5px;
  border-radius: 4px;
  background: #f1f5f7;
  font-size: 12px;
  color: #0f766e;
}

@media (max-width: 1100px) {
  .notify-layout {
    grid-template-columns: minmax(0, 1fr);
  }

  .side-column {
    flex-direction: row;
    flex-wrap: wrap;
  }

  .side-column > * {
    flex: 1;
    min-width: 260px;
  }
}
</style>
