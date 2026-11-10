<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { bindElder, getAllElders, getMyElders, unbindElder } from '../api/family'
import { getElders, setAuth, getToken, getUser } from '../utils/auth'

const boundElders = ref([])
const allElders = ref([])
const loading = ref(false)

const dialogVisible = ref(false)
const submitting = ref(false)
const form = reactive({ elderId: null, relation: '家属' })

/** 可绑定 = 全部老人 - 已绑定 */
const bindableElders = computed(() =>
  allElders.value.filter((elder) => !boundElders.value.some((item) => item.id === elder.id))
)

async function loadData() {
  loading.value = true
  try {
    const [mine, all] = await Promise.all([getMyElders(), getAllElders()])
    boundElders.value = mine
    allElders.value = all
    // 同步到本地缓存，供其他页面显示老人姓名
    setAuth({ token: getToken(), user: getUser(), elders: mine })
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
    boundElders.value = getElders()
  } finally {
    loading.value = false
  }
}

function openDialog() {
  form.elderId = bindableElders.value[0]?.id ?? null
  form.relation = '家属'
  dialogVisible.value = true
}

async function submitBind() {
  if (!form.elderId) {
    ElMessage.warning('请选择要绑定的老人')
    return
  }
  submitting.value = true
  try {
    const response = await bindElder(form.elderId, form.relation)
    if (response.data?.code !== 0) {
      ElMessage.error(response.data?.message || '绑定失败')
      return
    }
    ElMessage.success('绑定成功')
    dialogVisible.value = false
    await loadData()
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  } finally {
    submitting.value = false
  }
}

async function handleUnbind(row) {
  try {
    await ElMessageBox.confirm(`确定解绑「${row.name}」吗？解绑后将看不到该老人的数据。`, '解绑确认', {
      type: 'warning',
      confirmButtonText: '解绑',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    const response = await unbindElder(row.id)
    if (response.data?.code !== 0) {
      ElMessage.error(response.data?.message || '解绑失败')
      return
    }
    ElMessage.success('已解绑')
    await loadData()
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  }
}

onMounted(loadData)
</script>

<template>
  <div class="page">
    <div class="page-header">
      <div>
        <h2>老人绑定</h2>
        <p class="sub">一个家属账号可绑定多位老人，用药计划与预警数据均按绑定关系隔离。</p>
      </div>
      <div class="actions">
        <el-button :loading="loading" @click="loadData">刷新</el-button>
        <el-button type="primary" :disabled="bindableElders.length === 0" @click="openDialog">绑定老人</el-button>
      </div>
    </div>

    <el-card shadow="never" class="table-card">
      <el-table v-loading="loading" :data="boundElders" stripe style="width: 100%" empty-text="还未绑定任何老人">
        <el-table-column prop="name" label="姓名" min-width="120" />
        <el-table-column label="年龄" width="100">
          <template #default="{ row }">{{ row.age ? row.age + ' 岁' : '-' }}</template>
        </el-table-column>
        <el-table-column label="联系电话" min-width="160">
          <template #default="{ row }">{{ row.phone || '-' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="120">
          <template #default="{ row }">
            <el-button type="danger" link @click="handleUnbind(row)">解绑</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog v-model="dialogVisible" title="绑定老人" width="440px">
      <el-form :model="form" label-width="90px">
        <el-form-item label="老人">
          <el-select v-model="form.elderId" placeholder="选择老人" style="width: 100%">
            <el-option
              v-for="elder in bindableElders"
              :key="elder.id"
              :label="`${elder.name}（${elder.age || '年龄未知'}）`"
              :value="elder.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="关系">
          <el-select v-model="form.relation" style="width: 100%">
            <el-option label="女儿" value="女儿" />
            <el-option label="儿子" value="儿子" />
            <el-option label="儿媳" value="儿媳" />
            <el-option label="家属" value="家属" />
          </el-select>
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitBind">确认绑定</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.actions {
  display: flex;
  gap: 8px;
  flex-shrink: 0;
}
</style>
