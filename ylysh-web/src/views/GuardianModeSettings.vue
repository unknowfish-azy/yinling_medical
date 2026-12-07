<script setup>
/**
 * 守护模式配置（家属端）
 *
 * 一个平台、多个守护对象：家属在这里为当前照护对象选择人群模式，
 * 老人端 /guardian 会按同一份本地配置切换文案、主题与安全提示。
 * 一期后端还没有人群策略表，因此只做本地演示配置，保存到 localStorage。
 */
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { useElderStore } from '../stores/elder'
import { careModeOptions, getCareMode, readCareMode, saveCareMode } from '../config/careModes'
import { loadCareMode, persistCareMode } from '../api/careMode'
import StateBlock from '../components/StateBlock.vue'

const { activeElder, activeElderId, ensureEldersLoaded } = useElderStore()

const selectedKey = ref(readCareMode(activeElder.value?.id ?? activeElderId.value))
const selectedMode = computed(() => getCareMode(selectedKey.value))
const loading = ref(true)
const loadError = ref('')

async function refreshCareMode(id) {
  selectedKey.value = await loadCareMode(id)
}

// 切换照护对象时同步读取该老人的模式，避免把上一位老人的选择带过去
watch(
  () => activeElder.value?.id ?? null,
  (id) => {
    refreshCareMode(id)
  }
)

onMounted(async () => {
  loading.value = true
  loadError.value = ''
  try {
    await ensureEldersLoaded()
    await refreshCareMode(activeElder.value?.id ?? activeElderId.value)
  } catch (error) {
    loadError.value = error?.message || '守护模式加载失败'
  } finally {
    loading.value = false
  }
})

function chooseMode(key) {
  const elder = activeElder.value
  if (!elder?.id) {
    ElMessage.warning('请先绑定并选择一位老人，再配置守护模式')
    return false
  }
  selectedKey.value = saveCareMode(elder.id, key)
  persistCareMode(elder.id, key)
  ElMessage.success(`已为 ${elder.name || '该老人'} 切换为${getCareMode(key).label}`)
  return true
}
</script>

<template>
  <section class="mode-settings">
    <header class="ms-head">
      <div class="ms-title">
        <h1>守护模式配置</h1>
        <p>为每位被守护人选择一套极简守护界面；一期已落地长者守护，其余模式共用同一底座。</p>
      </div>
      <div class="ms-elder">
        <span v-if="activeElder">当前守护对象：{{ activeElder.name }}</span>
        <span v-else class="ms-empty">尚未选择老人，请先在「老人绑定」中添加</span>
      </div>
    </header>

    <StateBlock v-if="loading" type="loading" title="正在读取守护模式…" />
    <StateBlock
      v-else-if="loadError"
      type="error"
      :title="loadError"
      description="请稍后重试，或检查网络后重新进入"
    />

    <div v-if="!loading && !loadError" class="ms-grid">
      <button
        v-for="option in careModeOptions"
        :key="option.key"
        type="button"
        class="ms-card"
        :class="[option.themeClass, { active: selectedKey === option.key }]"
        :aria-pressed="selectedKey === option.key"
        @click="chooseMode(option.key)"
      >
        <span class="ms-card-audience">{{ option.audience }}</span>
        <strong class="ms-card-title">{{ option.label }}</strong>
        <span class="ms-card-desc">{{ option.safetyNote }}</span>
      </button>
    </div>

    <div v-if="!loading && !loadError" class="ms-detail">
      <h2>{{ selectedMode.label }} · 照护策略</h2>
      <ul class="ms-policies">
        <li v-for="policy in selectedMode.policies" :key="policy.label">
          <span class="ms-policy-label">{{ policy.label }}</span>
          <span class="ms-policy-value">{{ policy.value }}</span>
        </li>
      </ul>
      <div class="ms-actions">
        <router-link class="ms-preview" :to="{ path: '/guardian', query: { mode: selectedKey } }">
          预览 {{ selectedMode.label }} 界面
        </router-link>
        <span class="ms-hint">本地演示配置，后端人群策略未接入；不会改动服务器数据。</span>
      </div>
    </div>
  </section>
</template>

<style scoped>
.mode-settings {
  display: flex;
  flex-direction: column;
  gap: 20px;
  padding: 4px 2px 12px;
}

.ms-head {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  justify-content: space-between;
  gap: 12px 24px;
}

.ms-title h1 {
  margin: 0;
  font-size: 26px;
  font-weight: 750;
  color: var(--theme-ink, #173a35);
}

.ms-title p {
  margin: 8px 0 0;
  max-width: 760px;
  font-size: 14px;
  line-height: 1.6;
  color: var(--theme-muted, #5f7a74);
}

.ms-elder {
  font-size: 14px;
  color: var(--theme-muted, #5f7a74);
}

.ms-empty {
  color: #b45309;
}

.ms-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 16px;
}

.ms-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 20px;
  border-radius: 18px;
  border: 1px solid var(--theme-border, rgba(23, 58, 53, 0.14));
  background: #ffffff;
  text-align: left;
  font-family: inherit;
  cursor: pointer;
  transition: transform 0.12s ease, box-shadow 0.12s ease, border-color 0.12s ease;
}

.ms-card:hover {
  transform: translateY(-2px);
  box-shadow: 0 16px 34px -24px rgba(15, 90, 80, 0.5);
}

.ms-card.active {
  border-color: var(--theme-accent, #0f8a7c);
  box-shadow: 0 0 0 2px var(--theme-accent-soft, rgba(15, 138, 124, 0.18));
}

.ms-card-audience {
  font-size: 12px;
  letter-spacing: 0.08em;
  color: var(--theme-muted, #5f7a74);
}

.ms-card-title {
  font-size: 19px;
  color: var(--theme-ink, #173a35);
}

.ms-card-desc {
  font-size: 13px;
  line-height: 1.6;
  color: var(--theme-muted, #5f7a74);
}

/* 四套模式在卡片上保留各自的主色，和老人端主题一致 */
.ms-card.mode-elder.active {
  border-color: #0f8a7c;
  box-shadow: 0 0 0 2px rgba(15, 138, 124, 0.18);
}

.ms-card.mode-child.active {
  border-color: #d9772f;
  box-shadow: 0 0 0 2px rgba(217, 119, 47, 0.18);
}

.ms-card.mode-youth.active {
  border-color: #5b6bd6;
  box-shadow: 0 0 0 2px rgba(91, 107, 214, 0.18);
}

.ms-card.mode-support.active {
  border-color: #9a5cd6;
  box-shadow: 0 0 0 2px rgba(154, 92, 214, 0.18);
}

.ms-detail {
  padding: 22px;
  border-radius: 20px;
  border: 1px solid var(--theme-border, rgba(23, 58, 53, 0.14));
  background: #ffffff;
}

.ms-detail h2 {
  margin: 0 0 14px;
  font-size: 18px;
  color: var(--theme-ink, #173a35);
}

.ms-policies {
  margin: 0;
  padding: 0;
  list-style: none;
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 10px 20px;
}

.ms-policies li {
  display: flex;
  gap: 10px;
  font-size: 14px;
  line-height: 1.6;
}

.ms-policy-label {
  flex: 0 0 auto;
  min-width: 68px;
  color: var(--theme-muted, #5f7a74);
}

.ms-policy-value {
  color: var(--theme-ink, #173a35);
}

.ms-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px 18px;
  margin-top: 20px;
}

.ms-preview {
  display: inline-flex;
  align-items: center;
  padding: 10px 18px;
  border-radius: 12px;
  background: var(--theme-accent, #0f8a7c);
  color: #ffffff;
  font-size: 14px;
  text-decoration: none;
}

.ms-hint {
  font-size: 13px;
  color: var(--theme-muted, #5f7a74);
}
</style>