<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getCareOverview, addCareNote } from '../api/care'
import { daysSince } from '../utils/dateGap'
import {
  approveBinding,
  getMyElders,
  rejectBinding,
  removeMember,
  transferPrimary,
  updateMember
} from '../api/family'

const route = useRoute()

const elders = ref([])
const elderId = ref(null)
const overview = ref(null)
const loading = ref(false)
const saving = ref(false)
const noteForm = reactive({ content: '' })

const roleLabel = { primary: '主联系人', member: '家庭成员', viewer: '只读成员' }
const statusLabel = { active: '生效中', pending: '待确认', unbinding: '解绑冷静期' }

const members = computed(() => overview.value?.members || [])
const pendings = computed(() => overview.value?.pending || [])
const notes = computed(() => overview.value?.notes || [])
const checkins = computed(() => overview.value?.checkins || [])
const isPrimary = computed(() => Boolean(overview.value?.isPrimary))
const canWrite = computed(() => Boolean(overview.value?.canWrite))

function moodMeta(mood) {
  const map = {
    good: { text: '状态很好', type: 'success' },
    normal: { text: '一切都还好', type: 'primary' },
    unwell: { text: '身体不舒服', type: 'danger' }
  }
  return map[mood] || { text: '已报平安', type: 'info' }
}

const checkinDays = computed(() => daysSince(overview.value?.lastCheckin?.createdAt))

/** 页面顶部的一句话：把几条分散的状态翻译成「现在该关注什么」 */
const careFocus = computed(() => {
  const o = overview.value
  if (!o) return null
  const days = checkinDays.value
  const parts = []
  if (days == null) parts.push(`${o.elderName} 还没有报过平安`)
  else if (days >= 3) parts.push(`${o.elderName} 已经 ${days} 天没报平安了`)
  else parts.push(`${o.elderName} ${days === 0 ? '今天' : `${days} 天前`}报过平安`)
  if (pendings.value.length) parts.push(`${pendings.value.length} 位家属等待确认`)
  if (!notes.value.length) parts.push('交班本还是空的')
  return parts.join(' · ')
})

/** 照护重点旁的可执行建议：按当前状态给出下一步入口，复用已有快捷入口路径 */
const focusActions = computed(() => {
  const o = overview.value
  if (!o) return []
  const days = checkinDays.value
  const list = [{ label: '用药计划', path: '/plan' }]
  if (days == null || days >= 1) list.push({ label: '用药记录', path: '/records' })
  if (days == null || days >= 2) list.push({ label: '位置轨迹', path: '/location' })
  if (days == null || days >= 3) list.push({ label: '预警中心', path: '/alerts' })
  return list
})

/** 交班留言点击复制全文，内网 http 下退回 textarea 方案 */
async function copyNote(note) {
  const text = `${note.author} · ${note.createdAt}\n${note.content}`
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
    } else {
      const area = document.createElement('textarea')
      area.value = text
      area.style.position = 'fixed'
      area.style.opacity = '0'
      document.body.appendChild(area)
      area.select()
      document.execCommand('copy')
      document.body.removeChild(area)
    }
    ElMessage.success('交班内容已复制')
  } catch {
    ElMessage.warning('复制失败，请手动选中文字')
  }
}

const noteExamples = [
  { label: '提醒 + 血压 + 值班', text: '上午已提醒妈妈吃药，血压 130/85，晚上我值班。' },
  { label: '复诊 + 补药 + 交接', text: '今天带妈妈复诊，药盒已补满，晚上的药请哥哥提醒。' }
]

const eldersFailed = ref(false)

async function loadElders() {
  try {
    const list = await getMyElders()
    eldersFailed.value = false
    elders.value = Array.isArray(list) ? list : []
    const queryId = Number(route.query.elderId)
    elderId.value = elders.value.some((item) => item.id === queryId)
      ? queryId
      : elders.value[0]?.id ?? null
    if (elderId.value) await loadOverview()
  } catch {
    // 失败时不要显示成「还没绑定老人」，否则会误导家属去重复绑定
    eldersFailed.value = true
    elders.value = []
  }
}

// 切换老人或连续刷新时，旧响应后到会覆盖新数据；用序号只接受最新一次
let overviewSeq = 0

async function loadOverview() {
  const targetId = elderId.value
  const seq = ++overviewSeq
  if (!targetId) {
    overview.value = null
    loading.value = false
    return
  }
  loading.value = true
  try {
    const data = await getCareOverview(targetId)
    if (seq !== overviewSeq) return
    overview.value = data
  } catch (error) {
    if (seq !== overviewSeq) return
    ElMessage.error(error?.friendlyMessage || '家庭协作信息加载失败')
    overview.value = null
  } finally {
    if (seq === overviewSeq) loading.value = false
  }
}

/** 切换老人：先清空上一位老人的家庭组，加载期间不展示错人信息 */
function switchElder() {
  overview.value = null
  loadOverview()
}

async function submitNote() {
  const content = noteForm.content.trim()
  if (!content) {
    ElMessage.warning('请填写交班内容')
    return
  }
  saving.value = true
  try {
    await addCareNote(elderId.value, content)
    noteForm.content = ''
    ElMessage.success('交班备注已同步给家庭组')
    await loadOverview()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '保存失败')
  } finally {
    saving.value = false
  }
}

async function changeRole(row, role) {
  try {
    await updateMember(elderId.value, row.userId, { role })
    ElMessage.success('成员权限已更新')
    await loadOverview()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '更新失败')
  }
}

async function changePriority(row, priority) {
  try {
    await updateMember(elderId.value, row.userId, { priority })
    ElMessage.success('紧急联系人顺序已更新')
    await loadOverview()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '更新失败')
  }
}

async function changeDuty(row, onDuty) {
  try {
    await updateMember(elderId.value, row.userId, { onDuty })
    ElMessage.success(onDuty ? '已设为当前值班人' : '已取消值班')
    await loadOverview()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '更新失败')
  }
}

async function approve(row) {
  try {
    await approveBinding(elderId.value, row.userId)
    ElMessage.success('已同意加入家庭组')
    await loadOverview()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '确认失败')
  }
}

async function reject(row) {
  try {
    await rejectBinding(elderId.value, row.userId)
    ElMessage.success('已驳回申请')
    await loadOverview()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '驳回失败')
  }
}

async function transfer(row) {
  try {
    await ElMessageBox.confirm(`将主联系人转给「${row.nickname}」？转让后您将变为普通成员。`, '转让主联系人', {
      type: 'warning',
      confirmButtonText: '确认转让',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    await transferPrimary(elderId.value, row.userId)
    ElMessage.success('主联系人已转让')
    await loadOverview()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '转让失败')
  }
}

async function remove(row) {
  try {
    await ElMessageBox.confirm(`将「${row.nickname}」移出家庭组？移出后对方将立即看不到老人数据。`, '移出成员', {
      type: 'warning',
      confirmButtonText: '移出',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    await removeMember(elderId.value, row.userId)
    ElMessage.success('已移出家庭组')
    await loadOverview()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '移出失败')
  }
}

onMounted(loadElders)
</script>

<template>
  <div class="page care-page">
    <div class="page-header">
      <div>
        <h2>家庭协作</h2>
        <p class="sub">多家属共同照护：成员权限、紧急联系人顺序、值班交接与老人报平安都在这里。</p>
      </div>
      <div class="header-actions">
        <el-select v-if="elders.length > 1" v-model="elderId" style="width: 150px" @change="switchElder">
          <el-option v-for="elder in elders" :key="elder.id" :label="elder.name" :value="elder.id" />
        </el-select>
        <el-button :loading="loading" @click="loadOverview">刷新</el-button>
      </div>
    </div>

    <div v-if="careFocus" class="care-focus">
      <div class="focus-main">
        <span class="focus-dot"></span>
        <span>{{ careFocus }}</span>
      </div>
      <div v-if="focusActions.length" class="focus-actions">
        <button
          v-for="item in focusActions"
          :key="item.path"
          type="button"
          class="focus-link"
          @click="$router.push(item.path)"
        >
          {{ item.label }}
        </button>
      </div>
    </div>

    <el-empty
      v-if="!loading && !elders.length"
      :description="eldersFailed ? '家庭协作信息加载失败，请稍后重试' : '还没有绑定老人，请先在「老人绑定」页申请'"
    >
      <el-button v-if="eldersFailed" type="primary" @click="loadElders">重新加载</el-button>
      <el-button v-else type="primary" @click="$router.push('/elders')">去绑定</el-button>
    </el-empty>

    <template v-else-if="overview">
      <div class="care-layout">
        <el-card shadow="never" class="elder-card">
          <div class="elder-head">
            <div class="elder-avatar">{{ overview.elderName?.slice(0, 1) || '老' }}</div>
            <div class="elder-main">
              <div class="elder-name">
                {{ overview.elderName }}
                <el-tag size="small" effect="plain" :type="isPrimary ? 'success' : 'info'">
                  {{ roleLabel[overview.myRole] || '家庭成员' }}
                </el-tag>
              </div>
              <div class="elder-meta">
                {{ overview.elderPhoneMasked || '未登记电话' }} · {{ members.length }} 位家属共同照护
              </div>
            </div>
            <a v-if="overview.elderPhone" class="call-btn" :href="`tel:${overview.elderPhone}`">一键拨号</a>
          </div>

          <div class="checkin-block">
            <div class="block-title">老人报平安</div>
            <div v-if="overview.lastCheckin" class="checkin-latest">
              <el-tag :type="moodMeta(overview.lastCheckin.mood).type" effect="dark" size="small">
                {{ moodMeta(overview.lastCheckin.mood).text }}
              </el-tag>
              <span class="checkin-time">
                {{ overview.lastCheckin.createdAt }}
                <em v-if="checkinDays != null" class="checkin-gap">
                  {{ checkinDays === 0 ? '今天' : `${checkinDays} 天前` }}
                </em>
              </span>
              <span v-if="overview.lastCheckin.note" class="checkin-note">{{ overview.lastCheckin.note }}</span>
            </div>
            <div v-else class="empty-tip">老人还没有报平安，可在老人端点击「我很好」一键打卡。</div>
            <div v-if="checkins.length > 1" class="checkin-history">
              <span v-for="item in checkins.slice(1, 6)" :key="item.id" class="checkin-chip">
                {{ item.createdAt }} · {{ moodMeta(item.mood).text }}
              </span>
            </div>
          </div>

          <div class="quick-block">
            <div class="block-title">常用入口</div>
            <div class="quick-grid">
              <button type="button" class="quick-item" @click="$router.push('/records')">
                <span class="quick-icon">记</span><span>用药记录</span>
              </button>
              <button type="button" class="quick-item" @click="$router.push('/plan')">
                <span class="quick-icon">药</span><span>用药计划</span>
              </button>
              <button type="button" class="quick-item" @click="$router.push('/location')">
                <span class="quick-icon">位</span><span>位置轨迹</span>
              </button>
              <button type="button" class="quick-item" @click="$router.push('/alerts')">
                <span class="quick-icon">警</span><span>预警中心</span>
              </button>
            </div>
          </div>
        </el-card>

        <el-card shadow="never" class="note-panel">
          <template #header>
            <div class="card-head">
              <span>交班备注</span>
              <el-tag size="small" effect="plain">多家属同步</el-tag>
            </div>
          </template>
          <div v-if="canWrite" class="note-form">
            <el-input
              v-model="noteForm.content"
              type="textarea"
              :rows="3"
              maxlength="300"
              show-word-limit
              placeholder="例如：上午已提醒妈妈吃药，血压 130/85，晚上我值班。"
            />
            <el-button type="primary" :loading="saving" @click="submitNote">发布交班</el-button>
          </div>
          <div v-else class="empty-tip">只读成员不能发布交班备注。</div>

          <el-timeline v-if="notes.length" class="note-timeline">
            <el-timeline-item
              v-for="note in notes"
              :key="note.id"
              :timestamp="`${note.author} · ${note.createdAt}`"
              placement="top"
            >
              <button
                type="button"
                class="note-content note-copy"
                title="点击复制这条交班全文"
                @click="copyNote(note)"
              >
                {{ note.content }}
                <span class="note-copy-hint">点击复制</span>
              </button>
            </el-timeline-item>
          </el-timeline>
          <div v-else class="note-guide">
            <div class="note-guide-icon">交</div>
            <div class="note-guide-title">还没有交班记录</div>
            <p class="note-guide-desc">
              交班备注会让全家同步：今天谁提醒了吃药、血压多少、晚上谁值班。写下第一条，其他家属就能看到。
            </p>
            <div v-if="canWrite" class="note-examples">
              <span class="example-label">点一下填入：</span>
              <button
                v-for="example in noteExamples"
                :key="example.label"
                type="button"
                class="example-chip"
                @click="noteForm.content = example.text"
              >
                {{ example.label }}
              </button>
            </div>
          </div>
        </el-card>
      </div>

      <el-card v-if="pendings.length" shadow="never" class="pending-card">
        <template #header>
          <div class="card-head">
            <span>待我确认的家属</span>
            <el-tag type="warning" size="small" effect="plain">{{ pendings.length }} 条</el-tag>
          </div>
        </template>
        <el-table :data="pendings" size="small">
          <el-table-column prop="nickname" label="申请人" width="120" />
          <el-table-column prop="relation" label="关系" width="90" />
          <el-table-column prop="joinedAt" label="申请时间" min-width="160" />
          <el-table-column label="操作" width="140">
            <template #default="{ row }">
              <el-button link type="success" @click="approve(row)">同意</el-button>
              <el-button link type="danger" @click="reject(row)">驳回</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-card>

      <el-card shadow="never" class="member-card">
        <template #header>
          <div class="card-head">
            <span>家庭成员与紧急联系人</span>
            <span class="hint">优先级 1 为第一联系人，SOS 先通知值班人，再按优先级自动升级</span>
          </div>
        </template>
        <el-table :data="members" size="small" empty-text="暂无成员">
          <el-table-column prop="nickname" label="成员" min-width="110" />
          <el-table-column prop="relation" label="关系" width="80" />
          <el-table-column label="角色" width="130">
            <template #default="{ row }">
              <el-select
                v-if="isPrimary && row.role !== 'primary' && row.status === 'active'"
                :model-value="row.role"
                size="small"
                @change="(value) => changeRole(row, value)"
              >
                <el-option label="家庭成员" value="member" />
                <el-option label="只读成员" value="viewer" />
              </el-select>
              <el-tag v-else size="small" :type="row.role === 'primary' ? 'success' : 'info'" effect="plain">
                {{ roleLabel[row.role] || '家庭成员' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="紧急优先级" width="130">
            <template #default="{ row }">
              <el-select
                v-if="isPrimary && row.status === 'active' && row.role !== 'primary'"
                :model-value="row.priority"
                size="small"
                @change="(value) => changePriority(row, value)"
              >
                <el-option v-for="n in 5" :key="n" :label="`第 ${n} 位`" :value="n" />
              </el-select>
              <span v-else>{{ row.priority ? '第 ' + row.priority + ' 位' : '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="值班" width="90">
            <template #default="{ row }">
              <el-switch
                v-if="isPrimary && row.status === 'active'"
                :model-value="row.onDuty"
                size="small"
                @change="(value) => changeDuty(row, value)"
              />
              <el-tag v-else-if="row.onDuty" size="small" type="success" effect="plain">值班</el-tag>
              <span v-else>-</span>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="120">
            <template #default="{ row }">
              <el-tag size="small" :type="row.status === 'active' ? 'success' : 'warning'" effect="plain">
                {{ statusLabel[row.status] || row.status }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" min-width="180">
            <template #default="{ row }">
              <template v-if="isPrimary && row.status === 'active' && row.role !== 'primary'">
                <el-button link type="primary" @click="transfer(row)">设为主联系人</el-button>
                <el-button link type="danger" @click="remove(row)">移出</el-button>
              </template>
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
        </el-table>
      </el-card>
    </template>
  </div>
</template>

<style scoped>
.header-actions {
  display: flex;
  gap: 10px;
  align-items: center;
}

/* 一句话焦点：把分散的状态翻译成「现在该关注什么」 */
.care-focus {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 10px 14px;
  margin-bottom: 16px;
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-lg);
  background: var(--app-surface);
  font-size: 13px;
  color: #5b6670;
}

.focus-dot {
  width: 7px;
  height: 7px;
  flex-shrink: 0;
  border-radius: 50%;
  background: #f59e0b;
  box-shadow: 0 0 0 4px #fef3c7;
}

/* 引导式空状态：不摆一张灰图占满卡片，而是说清用途并给一键填入 */
.note-guide {
  padding: 22px 8px 8px;
  text-align: center;
}

.note-guide-icon {
  display: inline-flex;
  width: 36px;
  height: 36px;
  align-items: center;
  justify-content: center;
  border: 1px solid #b6e3dd;
  border-radius: 10px;
  background: #f0fdfa;
  color: #0f766e;
  font-size: 14px;
  font-weight: 600;
}

.note-guide-title {
  margin-top: 10px;
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text);
}

.note-guide-desc {
  max-width: 46ch;
  margin: 6px auto 14px;
  font-size: 12px;
  line-height: 1.7;
  color: #8a9199;
}

.note-examples {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  justify-content: center;
}

.example-label {
  font-size: 12px;
  color: #8a9199;
}

.example-chip {
  padding: 5px 10px;
  border: 1px dashed #b6e3dd;
  border-radius: 999px;
  background: #f8fdfc;
  color: #0f766e;
  font-size: 12px;
  cursor: pointer;
  transition: border-color var(--app-transition), background var(--app-transition);
}

.example-chip:hover {
  border-style: solid;
  border-color: #0d9488;
  background: #f0fdfa;
}

.checkin-gap {
  margin-left: 6px;
  padding: 1px 6px;
  border-radius: 4px;
  background: #fef3c7;
  color: #b45309;
  font-size: 11px;
  font-style: normal;
}

/* 常用入口：让老人卡的下半屏从装饰性留白变成真正省一步的操作区 */
.quick-block {
  margin-top: 22px;
  padding-top: 16px;
  border-top: 1px dashed var(--app-border);
}

.quick-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
  margin-top: 10px;
}

.quick-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 9px 10px;
  border: 1px solid var(--app-border);
  border-radius: 10px;
  background: var(--app-surface);
  color: #5b6670;
  font-size: 12px;
  cursor: pointer;
  transition: border-color var(--app-transition), background var(--app-transition);
}

.quick-item:hover {
  border-color: #0d9488;
  background: #f0fdfa;
}

.quick-icon {
  display: inline-flex;
  width: 24px;
  height: 24px;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  border-radius: 7px;
  background: #e6f7f4;
  color: #0f766e;
  font-size: 12px;
  font-weight: 600;
}

.care-layout {
  display: grid;
  grid-template-columns: 380px minmax(0, 1fr);
  gap: 16px;
  margin-bottom: 16px;
}

.elder-card,
.note-panel,
.member-card,
.pending-card {
  border-radius: var(--app-radius-lg);
}

.pending-card {
  margin-bottom: 16px;
}

.elder-head {
  display: flex;
  align-items: center;
  gap: 12px;
}

.elder-avatar {
  width: 48px;
  height: 48px;
  border-radius: 14px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 20px;
  font-weight: 700;
  color: #fff;
  background: linear-gradient(135deg, #14b8a6, #0d9488);
}

.elder-main {
  flex: 1;
  min-width: 0;
}

.elder-name {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 17px;
  font-weight: 650;
  color: var(--app-text);
}

.elder-meta {
  margin-top: 4px;
  font-size: 12px;
  color: var(--app-text-muted);
}

.call-btn {
  flex: none;
  padding: 6px 12px;
  font-size: 12px;
  font-weight: 600;
  color: #0d9488;
  text-decoration: none;
  background: rgba(13, 148, 136, 0.08);
  border: 1px solid rgba(13, 148, 136, 0.25);
  border-radius: 999px;
}

.checkin-block {
  margin-top: 18px;
  padding-top: 14px;
  border-top: 1px dashed var(--app-border);
}

.block-title {
  margin-bottom: 10px;
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text);
}

.checkin-latest {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 12px;
}

.checkin-time {
  color: var(--app-text-muted);
}

.checkin-note {
  color: var(--app-text-sub);
}

.checkin-history {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 10px;
}

.checkin-chip {
  padding: 3px 8px;
  font-size: 11px;
  color: var(--app-text-sub);
  background: #f5f8f9;
  border-radius: 999px;
}

.note-form {
  display: flex;
  flex-direction: column;
  gap: 10px;
  align-items: flex-end;
  margin-bottom: 16px;
}

.note-timeline {
  padding-left: 4px;
  max-height: 320px;
  overflow-y: auto;
}

.note-content {
  font-size: 13px;
  line-height: 1.7;
  color: var(--app-text-sub);
  white-space: pre-wrap;
}

.card-head {
  display: flex;
  align-items: center;
  gap: 10px;
  font-weight: 600;
}

.hint {
  font-size: 11px;
  font-weight: 400;
  color: var(--app-text-muted);
}

.empty-tip {
  font-size: 12px;
  color: var(--app-text-muted);
}

.muted {
  color: #c0c4cc;
}

@media (max-width: 1100px) {
  .care-layout {
    grid-template-columns: minmax(0, 1fr);
  }
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
.care-focus {
  border-color: var(--app-border, rgba(16, 39, 36, 0.09));
  background: var(--app-surface, #fffdf8);
  box-shadow: var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04), 0 10px 26px -20px rgba(10, 47, 43, 0.3));
  color: var(--app-text-sub, #4d605b);
  font-size: 13px;
  line-height: 1.6;
}

.focus-dot {
  background: var(--app-accent, #d99a4e);
  box-shadow: 0 0 0 4px rgba(217, 154, 78, 0.16);
}

.elder-card,
.note-panel,
.member-card,
.pending-card {
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  box-shadow: var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04), 0 10px 26px -20px rgba(10, 47, 43, 0.3));
}

/* 首字母头像：主色低饱和底 + 同色字，替代整块高饱和渐变 */
.elder-avatar {
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
  border: 1px solid var(--page-accent-border, rgba(15, 118, 110, 0.28));
  color: var(--page-accent, #0f766e);
  font-weight: 750;
  letter-spacing: -0.02em;
  border-radius: var(--app-radius-md, 14px);
}

.elder-name {
  font-size: 17px;
  font-weight: 750;
  letter-spacing: -0.02em;
  color: var(--app-text, #102724);
}

.block-title {
  font-weight: 700;
  letter-spacing: -0.01em;
  color: var(--app-text, #102724);
}

.checkin-chip {
  background: var(--app-surface-2, #faf7ef);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  color: var(--app-text-sub, #4d605b);
}

.checkin-gap {
  background: rgba(217, 154, 78, 0.16);
  color: #8a5a1c;
  border-radius: 999px;
}

.note-guide-icon {
  border-color: var(--app-border, rgba(16, 39, 36, 0.09));
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
  color: var(--page-accent, #0f766e);
  border-radius: 12px;
  font-weight: 700;
}

.note-guide-desc,
.example-label {
  color: var(--app-text-muted, #8a9a94);
}

.example-chip {
  border-color: var(--app-border-strong, rgba(16, 39, 36, 0.16));
  background: var(--app-surface, #fffdf8);
  color: var(--app-primary, #0f766e);
}

.example-chip:hover {
  border-color: var(--page-accent, #0f766e);
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
}

.quick-item {
  border-radius: var(--app-radius-sm, 11px);
  background: var(--app-surface, #fffdf8);
  color: var(--app-text-sub, #4d605b);
}

.quick-item:hover {
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
}

.quick-icon {
  background: var(--app-primary-soft, #e9f4f1);
  color: var(--app-primary, #0f766e);
  border-radius: 8px;
}

.call-btn {
  color: var(--app-primary, #0f766e);
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
}

.muted {
  color: var(--app-text-muted, #8a9a94);
}

/* 照护重点右侧的执行入口：只做轻量胶囊，不额外占一整行 */
.care-focus {
  flex-wrap: wrap;
  justify-content: space-between;
}

.focus-main {
  display: flex;
  align-items: center;
  gap: 9px;
  min-width: 0;
}

.focus-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-left: auto;
}

.focus-link {
  padding: 4px 10px;
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  border-radius: 999px;
  background: var(--app-surface, #fffdf8);
  color: var(--app-text-sub, #4d605b);
  font-size: 12px;
  cursor: pointer;
  transition: color var(--app-transition, 0.2s ease), border-color var(--app-transition, 0.2s ease),
    background var(--app-transition, 0.2s ease);
}

.focus-link:hover,
.focus-link:focus-visible {
  border-color: var(--page-accent-border, rgba(15, 118, 110, 0.28));
  background: var(--page-accent-soft, rgba(15, 118, 110, 0.1));
  color: var(--app-primary, #0f766e);
  outline: none;
}

.focus-link:focus-visible {
  box-shadow: 0 0 0 2px var(--page-accent-border, rgba(15, 118, 110, 0.28));
}

/* 交班留言整块可点复制，保持原文字排版不变 */
.note-copy {
  position: relative;
  display: block;
  width: 100%;
  margin: -4px -6px;
  padding: 4px 6px;
  border: 1px solid transparent;
  border-radius: 10px;
  background: transparent;
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition: background var(--app-transition, 0.2s ease), border-color var(--app-transition, 0.2s ease);
}

.note-copy:hover,
.note-copy:focus-visible {
  border-color: var(--app-border, rgba(16, 39, 36, 0.09));
  background: var(--app-surface-2, #faf7ef);
  outline: none;
}

.note-copy:focus-visible {
  box-shadow: 0 0 0 2px var(--page-accent-border, rgba(15, 118, 110, 0.28));
}

.note-copy-hint {
  position: absolute;
  right: 6px;
  bottom: 2px;
  padding: 1px 6px;
  border-radius: 999px;
  background: var(--app-surface, #fffdf8);
  color: var(--app-primary, #0f766e);
  font-size: 11px;
  opacity: 0;
  pointer-events: none;
  transition: opacity var(--app-transition, 0.2s ease);
}

.note-copy:hover .note-copy-hint,
.note-copy:focus-visible .note-copy-hint {
  opacity: 1;
}

@media (prefers-reduced-motion: reduce) {
  .focus-link,
  .note-copy,
  .note-copy-hint {
    transition: none;
  }
}
</style>
