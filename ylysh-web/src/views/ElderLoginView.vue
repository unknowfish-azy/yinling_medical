<script setup>
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { elderLogin } from '../api/auth'
import { setElderAuth } from '../utils/auth'

const router = useRouter()
const route = useRoute()

const loading = ref(false)
const formRef = ref(null)
const form = reactive({ username: '', password: '' })

const rules = {
  username: [{ required: true, message: '请输入账号', trigger: 'blur' }],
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
    const body = await elderLogin(form.username.trim(), form.password)
    if (body?.code !== 0) {
      ElMessage.error(body?.message || '账号或密码错误')
      return
    }
    setElderAuth(body.data || {})
    ElMessage.success(`您好，${body.data?.user?.name || ''}`)
    router.replace(route.query.redirect || '/elderly')
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="elder-login-page">
    <div class="elder-login-card">
      <div class="brand">
        <div class="logo">药</div>
        <div>
          <h1>银铃药守</h1>
          <p>老人端 · 今日用药确认</p>
        </div>
      </div>

      <el-form ref="formRef" :model="form" :rules="rules" label-position="top" size="large">
        <el-form-item label="账号" prop="username">
          <el-input v-model="form.username" placeholder="请输入账号" clearable />
        </el-form-item>
        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            placeholder="请输入密码"
            show-password
            @keyup.enter="submit"
          />
        </el-form-item>
        <el-button class="submit" type="primary" :loading="loading" @click="submit">
          登 录
        </el-button>
      </el-form>

      <div class="demo">
        <p>演示账号（密码均为 123456）</p>
        <p><code>elder1</code> 王秀兰</p>
        <p><code>elder2</code> 李建国</p>
        <p><code>elder3</code> 张桂芳</p>
      </div>

      <router-link class="family-link" to="/login">← 家属端登录</router-link>
    </div>
  </div>
</template>

<style scoped>
.elder-login-page {
  min-height: 100vh;
  padding: 24px 16px;
  display: flex;
  align-items: center;
  justify-content: center;
  background: linear-gradient(165deg, #0d9488 0%, #0f766e 55%, #114e49 100%);
}

.elder-login-card {
  width: 100%;
  max-width: 440px;
  padding: 30px 26px 24px;
  border-radius: 20px;
  background: #ffffff;
  box-shadow: 0 18px 44px rgba(4, 30, 27, 0.3);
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
  font-size: 24px;
  font-weight: 700;
  color: #ffffff;
  background: linear-gradient(135deg, #0d9488, #14b8a6);
}

.brand h1 {
  margin: 0;
  font-size: 23px;
  color: #10302c;
}

.brand p {
  margin: 4px 0 0;
  font-size: 14px;
  color: #8a9199;
}

.submit {
  width: 100%;
  height: 54px;
  margin-top: 6px;
  font-size: 19px;
  font-weight: 600;
}

.demo {
  margin-top: 18px;
  padding-top: 14px;
  border-top: 1px dashed #e8edf2;
  font-size: 14px;
  line-height: 1.9;
  color: #8a9199;
}

.demo p {
  margin: 0;
}

.demo code {
  margin-right: 8px;
  padding: 1px 8px;
  border-radius: 6px;
  background: #f2f5f7;
  color: #0d9488;
  font-size: 15px;
}

.family-link {
  display: block;
  margin-top: 14px;
  text-align: center;
  font-size: 14px;
  color: #0d9488;
  text-decoration: none;
}
</style>
