<script setup>
import { computed, ref } from 'vue'
import { useElderStore } from '../stores/elder'
import VitalsPanel from '../components/VitalsPanel.vue'
import FollowUpPanel from '../components/FollowUpPanel.vue'

const { elders, activeElderId, activeElder, setActiveElder } = useElderStore()
const tab = ref('vitals')

const selected = computed({
  get: () => (activeElderId.value ? String(activeElderId.value) : ''),
  set: (value) => setActiveElder(Number(value))
})

const elderOptions = computed(() =>
  elders.value.map((elder) => ({
    id: String(elder.id),
    label: elder.name || `老人${elder.id}`
  }))
)
</script>

<template>
  <div class="page health-track">
    <div class="page-header">
      <div>
        <h2>健康跟踪</h2>
        <p class="sub">
          家属手动记录血压、血糖、心率、体重与血氧，并按复诊日期准备检查与材料。
          体征只记录、不诊断；复诊完成后自动对比用药调整，避免换药后没人记得原方案。
        </p>
      </div>
      <div class="actions">
        <el-select
          v-model="selected"
          placeholder="选择老人"
          style="width: 150px"
          :disabled="!elderOptions.length"
        >
          <el-option v-for="item in elderOptions" :key="item.id" :label="item.label" :value="item.id" />
        </el-select>
      </div>
    </div>

    <div class="track-shell">
      <el-tabs v-model="tab" class="track-tabs">
        <el-tab-pane label="体征记录" name="vitals">
          <VitalsPanel />
        </el-tab-pane>
        <el-tab-pane label="复诊日程" name="follow-up">
          <FollowUpPanel />
        </el-tab-pane>
      </el-tabs>
    </div>

    <p class="foot-note">
      {{ activeElder ? `当前照护对象：${activeElder.name}` : '尚未绑定老人' }} ·
      体征与复诊数据仅您家庭与该老人所属社区医护人员可见，查看会留痕。
    </p>
  </div>
</template>

<style scoped>
.health-track {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.track-shell {
  padding: 6px 18px 18px;
  border: 1px solid var(--app-border, #e3ebe8);
  border-radius: var(--app-radius-lg, 18px);
  background: var(--app-card, #fffdf8);
  box-shadow: 0 1px 2px rgba(10, 47, 43, 0.03);
}

.track-tabs :deep(.el-tabs__header) {
  margin-bottom: 16px;
}

.track-tabs :deep(.el-tabs__item) {
  font-size: 13.5px;
  font-weight: 600;
}

.foot-note {
  margin: 0;
  font-size: 11.5px;
  color: var(--app-text-sub, #7b8c87);
  text-align: center;
}

@media (max-width: 720px) {
  .track-shell {
    padding: 4px 12px 14px;
  }
}
</style>
