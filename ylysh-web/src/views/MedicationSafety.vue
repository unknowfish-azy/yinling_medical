<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { getSafetyView } from '../api/plan'
import { getElders } from '../utils/auth'
import { getElderName } from '../utils/elder'

const elders = ref(getElders())
const elderId = ref(elders.value.length ? String(elders.value[0].id) : '')
const view = ref(null)
const loading = ref(false)

const stats = computed(() => view.value?.stats ?? {})
const activePlans = computed(() => view.value?.activePlans ?? [])
const conflicts = computed(() => view.value?.conflicts ?? [])
const highConflicts = computed(() => conflicts.value.filter((item) => item.level === 'high'))

/** 老人显示名：优先用登录时带下来的姓名，缺失则回退本地映射 */
function elderLabel(item) {
  return item.name || item.elderName || getElderName(item.id)
}

async function load() {
  if (!elderId.value) {
    view.value = null
    return
  }
  loading.value = true
  try {
    view.value = await getSafetyView(elderId.value)
  } catch (error) {
    ElMessage.error('用药安全数据加载失败，请稍后重试')
    view.value = null
  } finally {
    loading.value = false
  }
}

function timeText(value) {
  if (!value) return '未设提醒'
  return String(value).slice(0, 5)
}

function levelText(level) {
  return level === 'high' ? '严重冲突' : '需谨慎'
}

onMounted(load)
</script>

<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h2>在服用药安全</h2>
        <p class="sub">
          把当前所有在服药物放在一起看：两两比对相互作用规则，给出提醒时间怎么错开。
          结论来自 {{ stats.ruleCount || 0 }} 组内置规则，未命中只表示规则库没收录，不代表可以同服。
        </p>
      </div>
      <div class="actions">
        <el-select v-model="elderId" placeholder="选择老人" style="width: 160px" @change="load">
          <el-option
            v-for="item in elders"
            :key="item.id"
            :label="elderLabel(item)"
            :value="String(item.id)"
          />
        </el-select>
        <el-button :loading="loading" @click="load">刷新</el-button>
        <el-button type="primary" @click="$router.push('/plan')">用药计划</el-button>
      </div>
    </div>

    <div v-loading="loading" class="wrap">
      <div class="stat-row">
        <div class="stat">
          <span class="stat-label">在服药品</span>
          <span class="stat-value">{{ stats.drugCount || 0 }}<em>种</em></span>
        </div>
        <div class="stat">
          <span class="stat-label">L1 关键药</span>
          <span class="stat-value warn">{{ stats.criticalCount || 0 }}<em>种</em></span>
        </div>
        <div class="stat">
          <span class="stat-label">需谨慎组合</span>
          <span class="stat-value">{{ conflicts.length - highConflicts.length }}<em>组</em></span>
        </div>
        <div class="stat">
          <span class="stat-label">严重冲突</span>
          <span class="stat-value danger">{{ stats.highCount || 0 }}<em>组</em></span>
        </div>
      </div>

      <div class="grid">
        <el-card shadow="never" class="panel">
          <div class="panel-head">
            <span class="panel-title">当前在服</span>
            <span class="panel-sub">{{ activePlans.length }} 条启用中的计划</span>
          </div>
          <div v-if="!activePlans.length" class="empty">
            这位老人还没有启用中的用药计划，先去
            <el-link type="primary" underline="never" @click="$router.push('/plan')">用药计划管理</el-link>
            添加。
          </div>
          <ul v-else class="plan-list">
            <li v-for="plan in activePlans" :key="plan.planId" class="plan-row">
              <span class="plan-time">{{ timeText(plan.remindTime) }}</span>
              <span class="plan-main">
                <span class="plan-name">{{ plan.medicineName }}</span>
                <span class="plan-meta">
                  <em v-if="plan.dosage">{{ plan.dosage }}</em>
                  <em v-if="plan.mealAdvice">{{ plan.mealAdvice }}</em>
                  <em v-if="plan.ingredient && plan.ingredient !== plan.medicineName">成分 {{ plan.ingredient }}</em>
                </span>
              </span>
              <span class="tag" :class="'c-' + (plan.criticality || 'L2')">{{ plan.criticalityText }}</span>
            </li>
          </ul>
        </el-card>

        <el-card shadow="never" class="panel">
          <div class="panel-head">
            <span class="panel-title">相互作用</span>
            <span class="panel-sub">
              {{ conflicts.length ? `${conflicts.length} 组需关注` : '规则库未发现冲突' }}
            </span>
          </div>

          <div v-if="!conflicts.length" class="empty safe">
            <template v-if="activePlans.length">
              规则库（{{ stats.ruleCount || 0 }} 组组合）没有收录这些药之间的冲突。
              <strong>这不等于可以随意同服</strong>，新增药物前仍建议咨询医生或药师。
            </template>
            <template v-else>选择老人后查看在服药物之间的相互作用。</template>
          </div>

          <div v-else class="conflict-list">
            <div v-for="item in conflicts" :key="item.pair + item.category" class="conflict" :class="item.level">
              <div class="conflict-head">
                <span class="badge" :class="item.level">{{ levelText(item.level) }}</span>
                <span class="conflict-pair">{{ item.pair }}</span>
                <span class="conflict-cat">{{ item.category }}</span>
              </div>
              <p class="conflict-effect">{{ item.effect }}</p>
              <p class="conflict-advice">{{ item.advice }}</p>
              <div v-if="item.shiftSuggestion" class="conflict-shift">
                <span class="shift-label">提醒时间</span>
                <span>{{ item.shiftSuggestion }}</span>
              </div>
              <div v-else class="conflict-times">
                当前提醒：{{ timeText(item.sourceRemindTime) }} / {{ timeText(item.existingRemindTime) }}
              </div>
            </div>
          </div>
        </el-card>
      </div>

      <p class="footnote">
        相互作用规则与剂量校验共用同一份规则库（{{ stats.ruleCount || 0 }} 组），
        按药品成分归一后比对，不同商品名也能对上；本页只提示，不替代医生处方。
        <span v-if="view?.checkedAt">核对时间 {{ String(view.checkedAt).replace('T', ' ') }}</span>
      </p>
    </div>
  </div>
</template>

<style scoped>
.page {
  padding: 4px 2px 24px;
}
.actions {
  display: flex;
  gap: 8px;
  align-items: center;
}
.stat-row {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
  margin-bottom: 16px;
}
.stat {
  background: var(--app-surface);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-md);
  padding: 14px 16px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  box-shadow: var(--app-shadow-sm);
}
.stat-label {
  font-size: 13px;
  color: var(--app-text-muted);
}
.stat-value {
  font-size: 26px;
  font-weight: 700;
  color: var(--app-text);
  line-height: 1.1;
}
.stat-value em {
  font-size: 13px;
  font-style: normal;
  font-weight: 500;
  color: var(--app-text-muted);
  margin-left: 4px;
}
.stat-value.warn {
  color: var(--app-accent);
}
.stat-value.danger {
  color: var(--app-danger);
}
.grid {
  display: grid;
  grid-template-columns: minmax(0, 0.85fr) minmax(0, 1.15fr);
  gap: 16px;
  align-items: start;
}
.panel-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  margin-bottom: 12px;
}
.panel-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--app-text);
}
.panel-sub {
  font-size: 12px;
  color: var(--app-text-muted);
}
.empty {
  padding: 22px 10px;
  text-align: center;
  font-size: 13px;
  line-height: 1.8;
  color: var(--app-text-muted);
}
.empty.safe strong {
  color: var(--app-text-sub);
}
.plan-list {
  list-style: none;
  margin: 0;
  padding: 0;
}
.plan-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 11px 4px;
  border-bottom: 1px dashed var(--app-border);
}
.plan-row:last-child {
  border-bottom: none;
}
.plan-time {
  width: 52px;
  font-variant-numeric: tabular-nums;
  font-weight: 600;
  color: var(--app-primary-dark);
  font-size: 14px;
}
.plan-main {
  flex: 1;
  min-width: 0;
}
.plan-name {
  display: block;
  font-size: 14px;
  color: var(--app-text);
  font-weight: 500;
}
.plan-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 3px;
  font-size: 12px;
  color: var(--app-text-muted);
}
.plan-meta em {
  font-style: normal;
}
.tag {
  font-size: 11px;
  padding: 2px 8px;
  border-radius: 999px;
  white-space: nowrap;
}
.c-L1 {
  color: #b91c1c;
  background: #fee2e2;
}
.c-L2 {
  color: var(--app-primary-dark);
  background: var(--app-primary-soft);
}
.c-L3 {
  color: #475569;
  background: #eef2f6;
}
.conflict-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.conflict {
  border: 1px solid var(--app-border);
  border-left: 3px solid var(--app-accent);
  border-radius: var(--app-radius-sm);
  padding: 12px 14px;
  background: #fffdf7;
}
.conflict.high {
  border-left-color: var(--app-danger);
  background: #fff7f7;
}
.conflict-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.badge {
  font-size: 11px;
  padding: 2px 8px;
  border-radius: 999px;
  color: #b45309;
  background: #fef3c7;
}
.badge.high {
  color: #b91c1c;
  background: #fee2e2;
}
.conflict-pair {
  font-weight: 600;
  font-size: 14px;
  color: var(--app-text);
}
.conflict-cat {
  font-size: 12px;
  color: var(--app-text-muted);
}
.conflict-effect {
  margin: 8px 0 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--app-text-sub);
}
.conflict-advice {
  margin: 6px 0 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--app-text-sub);
}
.conflict-shift {
  margin-top: 9px;
  padding: 7px 10px;
  border-radius: 8px;
  background: var(--app-primary-soft);
  font-size: 12.5px;
  color: var(--app-primary-dark);
  display: flex;
  gap: 8px;
  align-items: baseline;
}
.shift-label {
  font-weight: 600;
  white-space: nowrap;
}
.conflict-times {
  margin-top: 8px;
  font-size: 12px;
  color: var(--app-text-muted);
}
.footnote {
  margin: 14px 2px 0;
  font-size: 12px;
  line-height: 1.8;
  color: var(--app-text-muted);
}
.footnote span {
  margin-left: 8px;
}
@media (max-width: 1100px) {
  .stat-row {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .grid {
    grid-template-columns: minmax(0, 1fr);
  }
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
.stat {
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: 18px;
  box-shadow: var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04), 0 10px 26px -20px rgba(10, 47, 43, 0.3));
}

.stat-value {
  font-size: 32px;
  font-weight: 750;
  letter-spacing: -0.03em;
  font-variant-numeric: tabular-nums;
}

.stat-value em {
  font-size: 12px;
}

.panel {
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  box-shadow: var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04), 0 10px 26px -20px rgba(10, 47, 43, 0.3));
}

.panel-title {
  font-weight: 750;
  letter-spacing: -0.02em;
}

.plan-name {
  font-weight: 650;
  letter-spacing: -0.01em;
}

/* 关键级别胶囊：浅底同色字，不用高饱和大色块 */
.c-L1 {
  color: #9c2f3b;
  background: rgba(217, 85, 99, 0.1);
}

.c-L2 {
  color: var(--app-primary, #0f766e);
  background: var(--app-primary-soft, #e9f4f1);
}

.c-L3 {
  color: var(--app-text-sub, #4d605b);
  background: var(--app-surface-2, #faf7ef);
}

/* 相互作用每条一个圆角浅底块，严重项换浅珊瑚 + 珊瑚状态条 */
.conflict {
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-left: 3px solid var(--app-accent, #d99a4e);
  border-radius: var(--app-radius-md, 14px);
  padding: 14px 16px;
}

.conflict.high {
  background: rgba(217, 85, 99, 0.07);
  border-color: rgba(217, 85, 99, 0.16);
  border-left-color: var(--app-danger, #d95563);
}

.badge {
  color: #8a5a1c;
  background: rgba(217, 154, 78, 0.16);
}

.badge.high {
  color: #9c2f3b;
  background: rgba(217, 85, 99, 0.12);
}

.conflict-pair {
  font-weight: 700;
  letter-spacing: -0.01em;
}

.conflict-effect,
.conflict-advice {
  color: var(--app-text-sub, #4d605b);
}

.conflict-shift {
  background: var(--app-primary-soft, #e9f4f1);
  color: var(--app-primary-dark, #0b5751);
  border-radius: 10px;
}

/* 未命中冲突的结论卡：浅主色底 + 左侧主色条 */
.empty.safe {
  padding: 16px 18px;
  text-align: left;
  background: var(--app-primary-soft, #e9f4f1);
  border-left: 3px solid var(--app-primary, #0f766e);
  border-radius: var(--app-radius-md, 14px);
  color: var(--app-text-sub, #4d605b);
}

.footnote {
  color: var(--app-text-muted, #8a9a94);
}
</style>
