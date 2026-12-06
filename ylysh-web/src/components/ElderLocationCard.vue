<template>
  <section class="location-card">
    <div class="location-head">
      <span class="location-title">我的位置</span>
      <button
        type="button"
        class="location-switch"
        :class="{ off: !enabled }"
        :disabled="switching"
        @click="toggleEnabled"
      >
        {{ enabled ? '定位已开启' : '定位已关闭' }}
      </button>
    </div>

    <p class="location-address">
      {{ enabled ? addressText : '定位已关闭，家人暂时看不到您的位置' }}
    </p>
    <p v-if="enabled && timeText" class="location-time">最后上报：{{ timeText }}</p>

    <div class="location-actions">
      <button type="button" class="location-btn" :disabled="!enabled || reporting" @click="reportLocation">
        {{ reporting ? '正在获取位置…' : '上报我的位置' }}
      </button>
    </div>
    <p class="location-tip">位置仅用于家人确认您是否安全，可随时关闭</p>
  </section>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getMyLocation, reportMyLocation, updateMyLocationSetting } from '../api/location'

const enabled = ref(true)
const switching = ref(false)
const reporting = ref(false)
const address = ref('')
const reportTime = ref('')
const coords = ref('')

const addressText = computed(() => address.value || coords.value || '还没有定位记录，可点下方按钮上报一次')
const timeText = computed(() => (reportTime.value ? reportTime.value.replace('T', ' ').slice(0, 16) : ''))

async function load() {
  try {
    const data = await getMyLocation()
    if (!data) return
    enabled.value = !!data.enabled
    address.value = data.address || ''
    reportTime.value = data.lastReportTime || ''
    if (data.lng != null && data.lat != null) {
      coords.value = `坐标 ${Number(data.lng).toFixed(5)}, ${Number(data.lat).toFixed(5)}`
    }
  } catch {
    // 数据加载失败不阻塞老人打卡主流程
  }
}

async function toggleEnabled() {
  if (switching.value) return
  if (enabled.value) {
    try {
      await ElMessageBox.confirm(
        '关闭后家人将无法查看您的位置，确定关闭吗？',
        '关闭定位',
        { confirmButtonText: '确定关闭', cancelButtonText: '再想想', type: 'warning' }
      )
    } catch {
      return
    }
  }
  switching.value = true
  try {
    const response = await updateMyLocationSetting(!enabled.value)
    if (response.code !== 0) {
      ElMessage.error(response.message || '设置失败')
      return
    }
    enabled.value = !enabled.value
    ElMessage.success(enabled.value ? '定位已开启' : '定位已关闭')
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '设置失败')
  } finally {
    switching.value = false
  }
}

function reportLocation() {
  if (!enabled.value) return
  if (!navigator.geolocation) {
    ElMessage.warning('当前浏览器不支持定位，请联系家人或社区工作人员')
    return
  }
  reporting.value = true
  navigator.geolocation.getCurrentPosition(
    async (position) => {
      try {
        const response = await reportMyLocation({
          lng: position.coords.longitude,
          lat: position.coords.latitude,
          accuracy: Math.round(position.coords.accuracy || 0)
        })
        if (response.code !== 0) {
          ElMessage.error(response.message || '上报失败')
          return
        }
        ElMessage.success('位置已发给家人')
        await load()
      } catch (error) {
        ElMessage.error(error?.friendlyMessage || '位置上报失败')
      } finally {
        reporting.value = false
      }
    },
    (error) => {
      reporting.value = false
      const tips = {
        1: '没有获得定位权限，请在浏览器设置中允许后重试',
        2: '暂时无法获取位置，请到空旷处再试',
        3: '定位超时，请稍后重试'
      }
      ElMessage.warning(tips[error.code] || '定位失败，请稍后重试')
    },
    { enableHighAccuracy: true, timeout: 10000, maximumAge: 60000 }
  )
}

onMounted(load)
</script>

<style scoped>
.location-card {
  margin-top: 18px;
  padding: 20px 22px;
  background: #ffffff;
  border: 2px solid #d7ebe7;
  border-radius: 20px;
  box-shadow: 0 8px 22px rgba(16, 48, 44, 0.06);
}

.location-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.location-title {
  font-size: 20px;
  font-weight: 700;
  color: #10302c;
}

.location-switch {
  padding: 8px 14px;
  font-size: 15px;
  font-weight: 600;
  color: #0a776e;
  background: #e6f4f2;
  border: 1px solid #bfe5e0;
  border-radius: 999px;
  cursor: pointer;
}

.location-switch.off {
  color: #8a5a00;
  background: #fff7e6;
  border-color: #f5d9a8;
}

.location-address {
  margin: 14px 0 4px;
  font-size: 19px;
  font-weight: 600;
  line-height: 1.5;
  color: #10302c;
}

.location-time {
  margin: 0;
  font-size: 15px;
  color: #52616a;
}

.location-actions {
  margin-top: 16px;
}

.location-btn {
  width: 100%;
  min-height: 56px;
  font-size: 21px;
  font-weight: 700;
  color: #ffffff;
  background: linear-gradient(135deg, #14b8a6, #0d9488);
  border: none;
  border-radius: 16px;
  cursor: pointer;
  box-shadow: 0 10px 22px rgba(13, 148, 136, 0.25);
}

.location-btn:disabled {
  opacity: 0.55;
  box-shadow: none;
  cursor: not-allowed;
}

.location-tip {
  margin: 12px 0 0;
  font-size: 14px;
  line-height: 1.6;
  color: #5f6b76;
}
</style>
