<script setup>
import { computed, onMounted, ref } from 'vue'
import { getAuditLogs } from '../api/audit'

const logs = ref([])
const loading = ref(false)
const actionKeyword = ref('')
const limit = ref(50)

const ACTION_LABELS = {
  'record.photo.view': '查看服药照片',
  'record.photo.denied': '越权访问照片（已拦截）',
  'iot.device.secret': '设备密钥下发',
  'risk.work_order.create': '风险一键转工单',
  'voice.confirm.denied': '越权语音确认（已拦截）'
}

const ROLE_LABELS = {
  family: '家属',
  elder: '老人',
  community: '社区'
}

const deniedCount = computed(() => logs.value.filter((item) => item.action?.endsWith('.denied')).length)
const latestTime = computed(() => logs.value[0]?.createTime || '暂无记录')

function actionLabel(action) {
  return ACTION_LABELS[action] || action
}

function isDenied(item) {
  return item.action?.endsWith('.denied')
}

function roleLabel(role) {
  return ROLE_LABELS[role] || role || '未知'
}

function actionType(action) {
  if (action?.endsWith('.denied')) return 'danger'
  if (action?.startsWith('risk.')) return 'warning'
  if (action?.startsWith('iot.')) return 'primary'
  return 'success'
}

async function load() {
  loading.value = true
  try {
    logs.value = await getAuditLogs({ action: actionKeyword.value.trim(), limit: limit.value })
  } catch {
    // 拦截器已提示
  } finally {
    loading.value = false
  }
}

function reset() {
  actionKeyword.value = ''
  load()
}

onMounted(load)
</script>

<template>
  <div v-loading="loading" class="audit page">
    <div class="page-header">
      <div>
        <h2>安全审计日志</h2>
        <p class="sub">
          照片查看、设备密钥下发、AI 风险转工单、越权访问尝试都会落库留存，
          可按操作动作追溯「谁在什么时间访问了什么数据」，满足医疗数据合规要求。
        </p>
      </div>
      <el-button size="small" plain @click="load">刷新</el-button>
    </div>

    <div class="panel meta-bar">
      <div class="meta-item">
        <span>当前展示</span>
        <b>{{ logs.length }} 条</b>
      </div>
      <div class="meta-item">
        <span>拦截的越权尝试</span>
        <b :class="{ danger: deniedCount > 0 }">{{ deniedCount }} 次</b>
      </div>
      <div class="meta-item">
        <span>最近操作时间</span>
        <b>{{ latestTime }}</b>
      </div>
    </div>

    <div class="panel filter-bar">
      <el-input
        v-model="actionKeyword"
        placeholder="按动作过滤，如 photo / work_order / secret"
        clearable
        class="filter-input"
        @keyup.enter="load"
      />
      <el-select v-model="limit" class="filter-limit" @change="load">
        <el-option :value="50" label="最近 50 条" />
        <el-option :value="100" label="最近 100 条" />
        <el-option :value="200" label="最近 200 条" />
      </el-select>
      <el-button type="primary" @click="load">查询</el-button>
      <el-button plain @click="reset">重置</el-button>
    </div>

    <div class="panel table-panel">
      <el-table :data="logs" size="small" empty-text="暂无审计记录">
        <el-table-column prop="createTime" label="时间" width="170" />
        <el-table-column label="操作人" width="170">
          <template #default="{ row }">
            <span class="operator">{{ row.username || '—' }}</span>
            <el-tag size="small" effect="plain" class="role-tag">{{ roleLabel(row.role) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="200">
          <template #default="{ row }">
            <el-tag size="small" :type="actionType(row.action)" effect="light">
              {{ actionLabel(row.action) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="对象" width="180">
          <template #default="{ row }">
            <span class="target">{{ row.targetType || '—' }}</span>
            <span v-if="row.targetId" class="target-id">#{{ row.targetId }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="detail" label="详情" min-width="260" show-overflow-tooltip />
        <el-table-column prop="ip" label="来源 IP" width="130" />
      </el-table>
    </div>

    <div class="panel note-panel">
      <div class="panel-title">合规说明</div>
      <ul class="note-list">
        <li>所有敏感操作采用「失败也留痕」策略，越权请求会被拦截并写入 <code>.denied</code> 记录。</li>
        <li>审计日志只追加不修改，写日志失败不会阻断主流程，但会输出告警日志便于排查。</li>
        <li>IoT 设备上报同时受 HMAC-SHA256 签名、±5 分钟时间窗与 nonce 幂等三重保护。</li>
      </ul>
    </div>
  </div>
</template>

<style scoped>
.audit {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.panel {
  background: #ffffff;
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-sm);
  padding: 16px 18px;
}

.meta-bar {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

.meta-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 12px;
  color: #8a9199;
}

.meta-item b {
  font-size: 16px;
  font-weight: 600;
  color: #10302c;
}

.meta-item b.danger {
  color: #b91c1c;
}

.filter-bar {
  display: flex;
  align-items: center;
  gap: 10px;
}

.filter-input {
  max-width: 340px;
}

.filter-limit {
  width: 140px;
}

.operator {
  margin-right: 6px;
  color: #1f2d3d;
}

.role-tag {
  color: #0f766e;
}

.target {
  color: #4b5563;
}

.target-id {
  margin-left: 4px;
  color: #8a9199;
}

.table-panel {
  padding: 6px 10px;
}

.note-panel {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.panel-title {
  font-size: 14px;
  font-weight: 600;
  color: #10302c;
}

.note-list {
  margin: 0;
  padding-left: 18px;
  font-size: 12px;
  line-height: 1.8;
  color: #6b7280;
}

.note-list code {
  padding: 1px 4px;
  border-radius: 4px;
  background: #f1f5f9;
  color: #0f766e;
}

@media (max-width: 1100px) {
  .meta-bar {
    grid-template-columns: minmax(0, 1fr);
  }

  .filter-bar {
    flex-wrap: wrap;
  }
}
</style>
