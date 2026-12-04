<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  bindByCode,
  cancelUnbind,
  getBindCode,
  getMembers,
  getMyElders,
  getPendingBindings,
  approveBinding,
  rejectBinding,
  requestUnbind
} from '../api/family'
import { getToken, getUser, setAuth } from '../utils/auth'
import { useElderStore } from '../stores/elder'

const router = useRouter()
const { refreshElders } = useElderStore()

const elders = ref([])
const loading = ref(false)
const binding = ref(false)
const form = reactive({ bindCode: '', relation: '家属' })

const inviteVisible = ref(false)
const inviteCode = ref({ elderName: '', bindCode: '' })

// 待我确认的申请
const pendingVisible = ref(false)
const pendingElder = ref(null)
const pendings = ref([])
const pendingLoading = ref(false)

const roleLabel = { primary: '主联系人', member: '家庭成员', viewer: '只读成员' }

const primaryElders = computed(() => elders.value.filter((item) => item.role === 'primary'))

async function loadElders() {
  loading.value = true
  try {
    const list = await getMyElders()
    elders.value = Array.isArray(list) ? list : []
    setAuth({ token: getToken(), user: getUser(), elders: elders.value })
    // 绑定/解绑后同步全局老人列表，顶栏与其他页面无需整页刷新即可看到变化
    refreshElders()
  } catch {
    // 拦截器已统一提示
  } finally {
    loading.value = false
  }
}

async function submitBind() {
  const code = form.bindCode.trim()
  if (!/^\d{4,8}$/.test(code)) {
    ElMessage.warning('请输入老人出示的 6 位绑定码')
    return
  }
  binding.value = true
  try {
    const data = await bindByCode(code, form.relation)
    if (data.status === 'PENDING') {
      ElMessage.success('申请已提交，等待该老人的主联系人确认')
    } else if (data.status === 'ALREADY' || data.status === 'WAITING') {
      ElMessage.info(data.message)
    } else {
      ElMessage.success(data.message || '绑定成功')
    }
    form.bindCode = ''
    await loadElders()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '绑定失败，请核对绑定码')
  } finally {
    binding.value = false
  }
}

async function openInvite(row) {
  try {
    const data = await getBindCode(row.id)
    inviteCode.value = data
    inviteVisible.value = true
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '绑定码获取失败')
  }
}

async function openPending(row) {
  pendingElder.value = row
  pendingVisible.value = true
  await loadPendings()
}

async function loadPendings() {
  if (!pendingElder.value) return
  pendingLoading.value = true
  try {
    pendings.value = await getPendingBindings(pendingElder.value.id)
  } catch {
    pendings.value = []
  } finally {
    pendingLoading.value = false
  }
}

async function approve(row) {
  try {
    await approveBinding(pendingElder.value.id, row.userId)
    ElMessage.success('已同意加入家庭组')
    await Promise.all([loadPendings(), loadElders()])
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '确认失败')
  }
}

async function reject(row) {
  try {
    await ElMessageBox.confirm(`拒绝「${row.nickname}」查看老人数据？`, '驳回申请', {
      type: 'warning',
      confirmButtonText: '驳回',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    await rejectBinding(pendingElder.value.id, row.userId)
    ElMessage.success('已驳回申请')
    await loadPendings()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '驳回失败')
  }
}

async function unbind(row) {
  try {
    await ElMessageBox.confirm(
      `解绑「${row.name}」后将立即看不到其用药与定位数据，24 小时内可撤销。确定申请解绑吗？`,
      '解绑确认',
      { type: 'warning', confirmButtonText: '申请解绑', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await requestUnbind(row.id)
    ElMessage.success('已进入 24 小时冷静期，期间可撤销')
    await loadElders()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '解绑失败')
  }
}

async function undoUnbind(row) {
  try {
    await cancelUnbind(row.id)
    ElMessage.success('已撤销解绑')
    await loadElders()
  } catch (error) {
    ElMessage.error(error?.friendlyMessage || '撤销失败')
  }
}

onMounted(loadElders)
</script>

<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h2>老人绑定</h2>
        <p class="sub">
          必须凭老人出示的绑定码申请，第一位家属成为主联系人；其他家属需主联系人确认后才能查看数据。
        </p>
      </div>
      <el-button :loading="loading" @click="loadElders">刷新</el-button>
    </div>

    <el-card shadow="never" class="bind-card">
      <div class="bind-row">
        <el-input
          v-model="form.bindCode"
          class="code-input"
          maxlength="8"
          placeholder="输入老人出示的 6 位绑定码"
          clearable
        />
        <el-select v-model="form.relation" class="relation-select">
          <el-option label="家属" value="家属" />
          <el-option label="女儿" value="女儿" />
          <el-option label="儿子" value="儿子" />
          <el-option label="儿媳" value="儿媳" />
          <el-option label="女婿" value="女婿" />
          <el-option label="护工" value="护工" />
        </el-select>
        <el-button type="primary" :loading="binding" @click="submitBind">申请绑定</el-button>
      </div>
      <div class="bind-tip">
        绑定码可在老人端「用药确认」页查看，也可由已绑定的主联系人在本页获取。
      </div>
    </el-card>

    <el-card shadow="never" class="table-card">
      <template #header>
        <div class="card-head">
          <span>我已守护的老人</span>
          <el-tag v-if="elders.length" size="small" effect="plain">{{ elders.length }} 位</el-tag>
        </div>
      </template>
      <el-table v-loading="loading" :data="elders" stripe empty-text="还未绑定老人，请向老人索取绑定码">
        <el-table-column prop="name" label="姓名" min-width="110" />
        <el-table-column label="年龄" width="80">
          <template #default="{ row }">{{ row.age ? row.age + ' 岁' : '-' }}</template>
        </el-table-column>
        <el-table-column label="联系电话" min-width="150">
          <template #default="{ row }">
            <a v-if="row.phone" class="tel-link" :href="`tel:${row.phone}`">{{ row.phone }}</a>
            <span v-else>-</span>
          </template>
        </el-table-column>
        <el-table-column label="我的角色" width="120">
          <template #default="{ row }">
            <el-tag size="small" :type="row.role === 'primary' ? 'success' : row.role === 'viewer' ? 'info' : 'primary'" effect="plain">
              {{ roleLabel[row.role] || '家庭成员' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="150">
          <template #default="{ row }">
            <el-tag v-if="row.unbindEffectiveAt" size="small" type="warning" effect="plain">
              冷静期至 {{ row.unbindEffectiveAt }}
            </el-tag>
            <el-tag v-else size="small" type="success" effect="plain">生效中</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" min-width="280">
          <template #default="{ row }">
            <el-button link type="primary" @click="router.push(`/care?elderId=${row.id}`)">家庭协作</el-button>
            <template v-if="row.role === 'primary'">
              <el-button link type="primary" @click="openInvite(row)">邀请家人</el-button>
              <el-button link type="warning" @click="openPending(row)">待确认</el-button>
            </template>
            <el-button v-if="row.unbindEffectiveAt" link type="success" @click="undoUnbind(row)">撤销解绑</el-button>
            <el-button v-else link type="danger" @click="unbind(row)">申请解绑</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-card v-if="primaryElders.length" shadow="never" class="note-card">
      <div class="note-text">
        主联系人可决定谁可以查看老人数据，并可设置紧急联系人顺序与值班人。
        老人触发 SOS 时，系统先通知第一联系人，3 分钟未处理自动升级到下一位。
      </div>
    </el-card>

    <el-dialog v-model="inviteVisible" title="邀请家人绑定" width="420px">
      <div class="invite-box">
        <div class="invite-name">{{ inviteCode.elderName }}</div>
        <div class="invite-code">{{ inviteCode.bindCode }}</div>
        <div class="invite-tip">
          请把绑定码告知家人，让他们在本页输入申请。新成员需您确认后才能查看老人数据。
        </div>
      </div>
    </el-dialog>

    <el-dialog v-model="pendingVisible" :title="`待确认的家属 · ${pendingElder?.name || ''}`" width="520px">
      <el-table v-loading="pendingLoading" :data="pendings" size="small" empty-text="暂无待确认申请">
        <el-table-column prop="nickname" label="申请人" width="110" />
        <el-table-column prop="relation" label="关系" width="90" />
        <el-table-column prop="joinedAt" label="申请时间" min-width="150" />
        <el-table-column label="操作" width="130">
          <template #default="{ row }">
            <el-button link type="success" @click="approve(row)">同意</el-button>
            <el-button link type="danger" @click="reject(row)">驳回</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>
  </div>
</template>

<style scoped>
.bind-card {
  margin-bottom: 16px;
  border-radius: var(--app-radius-lg);
}

.bind-row {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  align-items: center;
}

.code-input {
  width: 280px;
}

.relation-select {
  width: 130px;
}

.bind-tip {
  margin-top: 10px;
  font-size: 12px;
  color: var(--app-text-muted);
}

.table-card,
.note-card {
  border-radius: var(--app-radius-lg);
}

.note-card {
  margin-top: 16px;
}

.note-text {
  font-size: 13px;
  line-height: 1.9;
  color: var(--app-text-sub);
}

.card-head {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 600;
}

.tel-link {
  color: #0d9488;
  font-weight: 600;
  text-decoration: none;
}

.tel-link:hover {
  text-decoration: underline;
}

.invite-box {
  text-align: center;
  padding: 6px 0 2px;
}

.invite-name {
  font-size: 14px;
  color: var(--app-text-sub);
}

.invite-code {
  margin: 14px 0;
  font-size: 42px;
  font-weight: 700;
  letter-spacing: 10px;
  color: #0d9488;
  font-variant-numeric: tabular-nums;
}

.invite-tip {
  font-size: 12px;
  line-height: 1.75;
  color: var(--app-text-muted, #8a9a94);
}

/* ===== 2026-11 视觉改版：静谧医疗科技 ===== */
.bind-card,
.table-card,
.note-card {
  background: var(--app-surface, #fffdf8);
  border: 1px solid var(--app-border, rgba(16, 39, 36, 0.09));
  box-shadow: var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04), 0 10px 26px -20px rgba(10, 47, 43, 0.3));
}

.card-head {
  font-weight: 700;
  letter-spacing: -0.01em;
  color: var(--app-text, #102724);
}

.bind-tip {
  color: var(--app-text-muted, #8a9a94);
  line-height: 1.6;
}

.note-text {
  color: var(--app-text-sub, #4d605b);
  line-height: 1.9;
}

/* 说明卡：浅暖底 + 左侧主色细条，与表格卡拉开层次 */
.note-card {
  background: var(--app-surface-2, #faf7ef);
  box-shadow: inset 3px 0 0 var(--page-accent, #0f766e),
    var(--app-shadow-sm, 0 1px 2px rgba(10, 47, 43, 0.04), 0 10px 26px -20px rgba(10, 47, 43, 0.3));
}

.tel-link {
  color: var(--app-primary, #0f766e);
}

.invite-name {
  font-size: 13px;
  color: var(--app-text-muted, #8a9a94);
}

/* 绑定码：读得清、抄得准，数字等宽 */
.invite-code {
  font-size: 40px;
  font-weight: 750;
  letter-spacing: 8px;
  color: var(--app-text, #102724);
  font-variant-numeric: tabular-nums;
}

.invite-tip {
  line-height: 1.75;
  color: var(--app-text-muted, #8a9a94);
}
</style>
