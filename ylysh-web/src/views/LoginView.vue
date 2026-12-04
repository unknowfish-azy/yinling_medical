<script setup>
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { login, register } from '../api/auth'
import { setAuth } from '../utils/auth'
import { playEntryTransition } from '../composables/entryTransition'
import AuthShell from '../components/AuthShell.vue'

const router = useRouter()
const route = useRoute()

const mode = ref('login')
const loading = ref(false)
const loginFormRef = ref(null)
const registerFormRef = ref(null)

const loginForm = reactive({ username: '', password: '' })
const registerForm = reactive({ username: '', password: '', nickname: '' })

const loginRules = {
  username: [{ required: true, message: '请输入账号', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }]
}

const registerRules = {
  username: [
    { required: true, message: '请输入账号', trigger: 'blur' },
    { min: 3, message: '账号至少 3 个字符', trigger: 'blur' }
  ],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 6, message: '密码至少 6 位', trigger: 'blur' }
  ]
}

async function afterLogin(data) {
  if (data?.code !== 0) {
    ElMessage.error(data?.message || '登录失败')
    return false
  }
  const payload = data.data || {}
  setAuth(payload)
  // 欢迎语放进转场遮罩里，既避免了 toast 被遮罩挡住，也少一次重复提示
  await playEntryTransition(() => router.replace(route.query.redirect || '/home'), {
    variant: 'simple',
    name: payload.user?.nickname || payload.user?.username || '',
    portal: '家属看板',
    hint: '正在载入用药计划与今日提醒',
    accent: 'teal'
  })
  return true
}

async function submitLogin() {
  if (loading.value || !loginFormRef.value) return
  try {
    await loginFormRef.value.validate()
  } catch {
    return
  }
  loading.value = true
  try {
    await afterLogin(await login(loginForm.username.trim(), loginForm.password))
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  } finally {
    loading.value = false
  }
}

async function submitRegister() {
  if (loading.value || !registerFormRef.value) return
  try {
    await registerFormRef.value.validate()
  } catch {
    return
  }
  loading.value = true
  try {
    await afterLogin(
      await register({
        username: registerForm.username.trim(),
        password: registerForm.password,
        nickname: registerForm.nickname.trim()
      })
    )
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <AuthShell
    portal="家属端"
    tone="ios"
    title="每一次按时吃药，家里人都看得见"
    subtitle="家人、社区与 AI 一起守护老人用药，漏服第一时间提醒，异常自动升级。"
    :features="['语音确认与否定词拦截', '漏服预警自动通知家属', '家庭协作与就诊报告']"
  >
    <el-tabs v-model="mode" class="tabs">
        <el-tab-pane label="登录" name="login">
          <el-form ref="loginFormRef" :model="loginForm" :rules="loginRules" label-position="top">
            <el-form-item label="账号" prop="username">
              <el-input v-model="loginForm.username" placeholder="请输入账号" size="large" clearable />
            </el-form-item>
            <el-form-item label="密码" prop="password">
              <el-input
                v-model="loginForm.password"
                type="password"
                placeholder="请输入密码"
                size="large"
                show-password
                @keyup.enter="submitLogin"
              />
            </el-form-item>
            <el-button type="primary" size="large" class="submit" :loading="loading" @click="submitLogin">
              登 录
            </el-button>
          </el-form>
        </el-tab-pane>

        <el-tab-pane label="注册" name="register">
          <el-form ref="registerFormRef" :model="registerForm" :rules="registerRules" label-position="top">
            <el-form-item label="账号" prop="username">
              <el-input v-model="registerForm.username" placeholder="至少 3 个字符" size="large" clearable />
            </el-form-item>
            <el-form-item label="密码" prop="password">
              <el-input
                v-model="registerForm.password"
                type="password"
                placeholder="至少 6 位"
                size="large"
                show-password
              />
            </el-form-item>
            <el-form-item label="称呼（选填）" prop="nickname">
              <el-input v-model="registerForm.nickname" placeholder="如 大女儿" size="large" clearable />
            </el-form-item>
            <el-button type="primary" size="large" class="submit" :loading="loading" @click="submitRegister">
              注 册 并 登 录
            </el-button>
            <p class="tip">注册后可进入「老人绑定」页面绑定需要照看的老人。</p>
          </el-form>
        </el-tab-pane>
      </el-tabs>

      <div class="demo">
        <span class="demo-label">演示账号</span>
        <div class="demo-row"><code>wang / 123456</code><span>（绑定王秀兰）</span></div>
        <div class="demo-row"><code>li / 123456</code><span>（绑定李建国）</span></div>
      </div>

    <template #footer>
      <router-link to="/elder-login" class="elder-link">老人端登录入口 →</router-link>
      <router-link to="/community/login" class="elder-link">社区工作台入口 →</router-link>
      <router-link to="/admin/login" class="elder-link">管理后台入口 →</router-link>
    </template>
  </AuthShell>
</template>

<style scoped>
.tabs {
  margin-top: 2px;
}

.submit {
  width: 100%;
  margin-top: 4px;
}

.tip {
  margin: 10px 0 0;
  font-size: 12px;
  color: rgba(60, 60, 67, 0.56);
}

.demo {
  display: grid;
  gap: 4px;
  margin-top: 16px;
  padding-top: 14px;
  border-top: 1px dashed rgba(60, 60, 67, 0.14);
  font-size: 12px;
  line-height: 1.7;
  color: rgba(60, 60, 67, 0.56);
}

.demo-label {
  color: rgba(60, 60, 67, 0.46);
}

.demo-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
}

.demo code {
  padding: 1px 6px;
  border-radius: 6px;
  white-space: nowrap;
  background: rgba(0, 122, 255, 0.08);
  color: #007aff;
}

.elder-link {
  font-size: 13px;
  color: #007aff;
  text-decoration: none;
  transition: color var(--app-transition);
}

.elder-link:hover {
  color: #0062cc;
  text-decoration: underline;
}
</style>
