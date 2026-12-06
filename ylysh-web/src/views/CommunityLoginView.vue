<script setup>
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { communityLogin } from '../api/community'
import { setCommunityAuth } from '../utils/auth'
import { playEntryTransition } from '../composables/entryTransition'
import AuthShell from '../components/AuthShell.vue'
import { DEMO_MODE } from '../config'

const router = useRouter()
const formRef = ref(null)
const loading = ref(false)
const form = reactive({ username: '', password: '' })

const rules = {
  username: [{ required: true, message: '请输入社区账号', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }]
}

async function submit() {
  if (!formRef.value) return
  try {
    await formRef.value.validate()
  } catch {
    return
  }
  loading.value = true
  try {
    const body = await communityLogin(form.username.trim(), form.password)
    if (body?.code !== 0) {
      ElMessage.error(body?.message || '登录失败')
      return
    }
    setCommunityAuth(body.data || {})
    playEntryTransition(() => router.replace('/community'), {
      name: body.data?.user?.realName || body.data?.user?.username || '',
      portal: '社区工作台',
      hint: '正在同步社区老人档案',
      accent: 'blue'
    })
  } catch {
    // 网络异常由 request 拦截器统一提示
  } finally {
    loading.value = false
  }
}

function useDemo(account) {
  form.username = account
  form.password = '123456'
}
</script>

<template>
  <AuthShell
    portal="社区端"
    tone="cool"
    title="把社区关怀，落到每一次随访里"
    subtitle="网格员与社区医生共享一张工单视图，SLA 超时自动升级、处置全程留痕。"
    :features="['工单 SLA 自动升级', '定位与电子围栏', '随访与用药协同']"
  >
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top">
        <el-form-item label="社区账号" prop="username">
          <el-input v-model="form.username" placeholder="如 grid01" size="large" clearable />
        </el-form-item>
        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            placeholder="请输入密码"
            size="large"
            show-password
            @keyup.enter="submit"
          />
        </el-form-item>
        <el-button type="primary" size="large" class="submit" :loading="loading" @click="submit">
          登 录 工 作 台
        </el-button>
      </el-form>

      <div v-if="DEMO_MODE" class="demo">
        <div class="demo-title">演示账号（密码均为 123456）</div>
        <div class="demo-row">
          <button type="button" class="demo-btn" @click="useDemo('grid01')">
            网格员 grid01 · 张敏
          </button>
          <button type="button" class="demo-btn" @click="useDemo('doctor01')">
            社区医生 doctor01 · 陈医生
          </button>
        </div>
      </div>

    <template #footer>
      <router-link to="/login" class="auth-link">家属端登录 →</router-link>
      <router-link to="/elder-login" class="auth-link">老人端登录 →</router-link>
      <router-link to="/admin/login" class="auth-link">管理员登录 →</router-link>
    </template>
  </AuthShell>
</template>

<style scoped>
.submit {
  width: 100%;
}

.demo {
  margin-top: 18px;
  padding-top: 14px;
  border-top: 1px dashed var(--app-border);
}

.demo-title {
  font-size: 12px;
  color: var(--app-text-muted);
  margin-bottom: 8px;
}

.demo-row {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.demo-btn {
  flex: 1;
  min-width: 150px;
  padding: 9px 10px;
  border: 1px solid rgba(15, 138, 106, 0.24);
  background: rgba(15, 138, 106, 0.07);
  color: #0b6b52;
  border-radius: 10px;
  font-size: 12px;
  cursor: pointer;
  transition: background var(--app-transition), border-color var(--app-transition);
}

.demo-btn:hover {
  background: rgba(15, 138, 106, 0.13);
  border-color: rgba(15, 138, 106, 0.36);
}

.auth-link {
  color: var(--app-text-muted);
  font-size: 12.5px;
  text-decoration: none;
  transition: color var(--app-transition);
}

.auth-link:hover {
  color: var(--app-primary);
}
</style>
