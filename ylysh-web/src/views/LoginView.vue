<script setup>
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { login, register } from '../api/auth'
import { setAuth } from '../utils/auth'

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

function afterLogin(data) {
  if (data?.code !== 0) {
    ElMessage.error(data?.message || '登录失败')
    return false
  }
  const payload = data.data || {}
  setAuth(payload)
  ElMessage.success(`欢迎回来，${payload.user?.nickname || payload.user?.username || ''}`)
  router.replace(route.query.redirect || '/plan')
  return true
}

async function submitLogin() {
  if (!loginFormRef.value) return
  try {
    await loginFormRef.value.validate()
  } catch {
    return
  }
  loading.value = true
  try {
    afterLogin(await login(loginForm.username.trim(), loginForm.password))
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  } finally {
    loading.value = false
  }
}

async function submitRegister() {
  if (!registerFormRef.value) return
  try {
    await registerFormRef.value.validate()
  } catch {
    return
  }
  loading.value = true
  try {
    afterLogin(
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
  <div class="login-page">
    <div class="login-card">
      <div class="brand">
        <div class="logo">药</div>
        <div>
          <h1>银铃药守</h1>
          <p>适老化用药安全与关怀系统 · 家属端</p>
        </div>
      </div>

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
        <span>演示账号：</span>
        <code>wang / 123456</code>
        <span>（绑定王秀兰）</span>
        <code>li / 123456</code>
        <span>（绑定李建国）</span>
      </div>
    </div>

    <div class="entry-links">
      <router-link to="/elder-login" class="elder-link">老人端登录入口 →</router-link>
      <router-link to="/community/login" class="elder-link">社区工作台入口 →</router-link>
    </div>
  </div>
</template>

<style scoped>
.login-page {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 16px;
  background: linear-gradient(160deg, #e6f4f2 0%, #f7fafc 55%, #ffffff 100%);
}

.login-card {
  width: 420px;
  max-width: calc(100vw - 32px);
  padding: 32px 32px 24px;
  background: #ffffff;
  border-radius: 18px;
  box-shadow: 0 18px 48px rgba(13, 148, 136, 0.12);
}

.brand {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 8px;
}

.logo {
  width: 46px;
  height: 46px;
  border-radius: 14px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 22px;
  font-weight: 700;
  color: #ffffff;
  background: linear-gradient(135deg, #0d9488, #14b8a6);
}

.brand h1 {
  margin: 0;
  font-size: 20px;
  color: #10302c;
}

.brand p {
  margin: 4px 0 0;
  font-size: 12px;
  color: #8a9199;
}

.tabs {
  margin-top: 8px;
}

.submit {
  width: 100%;
  margin-top: 4px;
}

.tip {
  margin: 10px 0 0;
  font-size: 12px;
  color: #8a9199;
}

.demo {
  margin-top: 16px;
  padding-top: 14px;
  border-top: 1px dashed #e8edf2;
  font-size: 12px;
  line-height: 1.8;
  color: #8a9199;
}

.demo code {
  margin: 0 4px;
  padding: 1px 6px;
  border-radius: 4px;
  background: #f2f5f7;
  color: #0d9488;
}

.entry-links {
  display: flex;
  gap: 22px;
  margin-top: 6px;
}

.elder-link {
  font-size: 13px;
  color: #0d9488;
  text-decoration: none;
}
</style>
