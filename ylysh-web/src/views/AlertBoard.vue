<script setup>
import { computed, onMounted, ref } from 'vue'
import { getAlertList } from '../api/record'
import { formatTime } from '../utils/format'
import { getElderName } from '../utils/elder'

// 后端 voice_report.status：0-待确认，1-转写中，2-审核中，3-已确认，4-失败，5-需关注
const STATUS_TEXT = {
  0: '待确认',
  1: '转写中',
  2: '审核中',
  3: '已确认',
  4: '失败',
  5: '需关注'
}

const alerts = ref([])
const loading = ref(false)

function isWorry(row) {
  return row.status === 5 || row.statusDesc === '需关注'
}

const worryCount = computed(() => alerts.value.filter(isWorry).length)
const elderCount = computed(() => new Set(alerts.value.map((item) => item.elderId)).size)

function statusLabel(row) {
  return row.statusDesc || STATUS_TEXT[row.status] || '未知'
}

function tagType(row) {
  if (isWorry(row)) return 'danger'
  if (row.status === 3) return 'success'
  if (row.status === 4) return 'warning'
  return 'info'
}

async function loadAlerts() {
  loading.value = true
  try {
    alerts.value = await getAlertList()
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  } finally {
    loading.value = false
  }
}

onMounted(loadAlerts)
</script>

<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h2>异常预警监控</h2>
        <p class="sub">数据来自后端 /api/record/alerts，状态为「需关注」的记录会标红提示。</p>
      </div>
      <el-button :loading="loading" @click="loadAlerts">刷新</el-button>
    </div>

    <el-row :gutter="16" class="stats">
      <el-col :xs="24" :sm="8">
        <el-card shadow="never" class="stat-card">
          <div class="stat-label">预警总数</div>
          <div class="stat-value">{{ alerts.length }}</div>
        </el-card>
      </el-col>
      <el-col :xs="24" :sm="8">
        <el-card shadow="never" class="stat-card">
          <div class="stat-label">需关注</div>
          <div class="stat-value danger">{{ worryCount }}</div>
        </el-card>
      </el-col>
      <el-col :xs="24" :sm="8">
        <el-card shadow="never" class="stat-card">
          <div class="stat-label">涉及老人</div>
          <div class="stat-value success">{{ elderCount }}</div>
        </el-card>
      </el-col>
    </el-row>

    <el-card shadow="never" class="table-card">
      <el-table v-loading="loading" :data="alerts" stripe style="width: 100%" empty-text="暂无预警记录">
        <el-table-column label="老人姓名" min-width="120">
          <template #default="{ row }">{{ row.elderName || getElderName(row.elderId) }}</template>
        </el-table-column>
        <el-table-column label="发生时间" min-width="180">
          <template #default="{ row }">{{ formatTime(row.time) }}</template>
        </el-table-column>
        <el-table-column label="识别内容" min-width="280" show-overflow-tooltip>
          <template #default="{ row }">{{ row.asrText || '-' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag
              :type="tagType(row)"
              effect="light"
              :class="{ 'worry-tag': isWorry(row) }"
            >
              {{ statusLabel(row) }}
            </el-tag>
          </template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<style scoped>
.stats {
  margin-bottom: 16px;
}

.stat-card {
  border-radius: 12px;
}

.stat-label {
  font-size: 13px;
  color: #8a9199;
  margin-bottom: 8px;
}

.stat-value {
  font-size: 28px;
  font-weight: 700;
  color: #10302c;
  line-height: 1.2;
}

.stat-value.danger {
  color: #f56c6c;
}

.stat-value.success {
  color: #0d9488;
}

.worry-tag {
  font-weight: 600;
}
</style>
