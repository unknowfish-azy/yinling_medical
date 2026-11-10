<script setup>
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { communityLogin } from '../api/community'
import { setCommunityAuth } from '../utils/auth'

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
    ElMessage.success(`欢迎，${body.data?.user?.realName || body.data?.user?.username || ''}`)
    router.replace('/community')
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
  <div class="community-login">
    <div class="login-card">
      <div class="brand">
        <div class="logo">社</div>
        <div>
          <h1>社区协同工作台</h1>
          <p>银铃药守 · 网格员 / 社区医生入口</p>
        </div>
      </div>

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

      <div class="demo">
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

      <div class="links">
        <router-link to="/login">家属端登录 →</router-link>
        <router-link to="/elder-login">老人端登录 →</router-link>
      </div>
    </div>
  </div>
</template>

<style scoped>
.community-login {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background: radial-gradient(circle at 15% 20%, #e0f2fe 0%, #f8fafc 45%, #ffffff 100%);
}

.login-card {
  width: 440px;
  max-width: calc(100vw - 32px);
  padding: 34px 34px 26px;
  background: #ffffff;
  border-radius: 18px;
  box-shadow: 0 20px 52px rgba(37, 99, 235, 0.12);
}

.brand {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 18px;
}

.logo {
  width: 48px;
  height: 48px;
  border-radius: 14px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 22px;
  font-weight: 700;
  color: #ffffff;
  background: linear-gradient(135deg, #2563eb, #0ea5e9);
}

.brand h1 {
  margin: 0;
  font-size: 20px;
  color: #0f172a;
}

.brand p {
  margin: 4px 0 0;
  font-size: 12px;
  color: #8a9199;
}

.submit {
  width: 100%;
}

.demo {
  margin-top: 18px;
  padding-top: 14px;
  border-top: 1px dashed #e2e8f0;
}

.demo-title {
  font-size: 12px;
  color: #8a9199;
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
  padding: 8px 10px;
  border: 1px solid #dbeafe;
  background: #f0f7ff;
  color: #1d4ed8;
  border-radius: 8px;
  font-size: 12px;
  cursor: pointer;
}

.demo-btn:hover {
  background: #e0efff;
}

.links {
  margin-top: 16px;
  display: flex;
  justify-content: space-between;
  font-size: 12px;
}

.links a {
  color: #64748b;
  text-decoration: none;
}

.links a:hover {
  color: #2563eb;
}
</style>
