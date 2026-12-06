<script setup>
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { elderLogin } from '../api/auth'
import { setElderAuth } from '../utils/auth'
import { playEntryTransition } from '../composables/entryTransition'

const router = useRouter()
const route = useRoute()

const loading = ref(false)
const formRef = ref(null)
const form = reactive({ username: '', password: '' })
// 适老化：密码显隐做成常驻大按钮，不等聚焦、不靠小图标
const showPassword = ref(false)

/** 演示账号一键填充：老人不需要记英文账号 */
function fillDemo(username) {
  form.username = username
  form.password = '123456'
  formRef.value?.clearValidate?.()
}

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
    // 老人端字少、动作慢一点，看得清再进页面
    playEntryTransition(() => router.replace(route.query.redirect || '/guardian'), {
      name: body.data?.user?.name || '',
      portal: '老人端',
      hint: '正在打开您的数字守护空间',
      accent: 'amber',
      minDuration: 1600
    })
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
          <p>数字守护空间 · 长者守护</p>
        </div>
      </div>

      <el-form ref="formRef" :model="form" :rules="rules" label-position="top" size="large" class="elder-form">
        <el-form-item label="账号" prop="username">
          <el-input v-model="form.username" placeholder="请输入账号" clearable size="large" />
        </el-form-item>
        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            :type="showPassword ? 'text' : 'password'"
            placeholder="请输入密码"
            size="large"
            @keyup.enter="submit"
          >
            <template #suffix>
              <button
                type="button"
                class="pwd-toggle"
                :aria-label="showPassword ? '隐藏密码' : '显示密码'"
                @click="showPassword = !showPassword"
              >
                {{ showPassword ? '隐藏' : '显示' }}
              </button>
            </template>
          </el-input>
        </el-form-item>
        <el-button class="submit" type="primary" :loading="loading" @click="submit">
          登 录
        </el-button>
      </el-form>

      <div class="demo">
        <p>演示账号（密码均为 123456，点一下直接填入）</p>
        <div class="demo-list">
          <button type="button" class="demo-item" @click="fillDemo('elder1')">
            <code>elder1</code>
            <span>王秀兰</span>
          </button>
          <button type="button" class="demo-item" @click="fillDemo('elder2')">
            <code>elder2</code>
            <span>李建国</span>
          </button>
          <button type="button" class="demo-item" @click="fillDemo('elder3')">
            <code>elder3</code>
            <span>张桂芳</span>
          </button>
        </div>
      </div>

      <router-link class="family-link" to="/login">← 返回家属端登录</router-link>
    </div>
  </div>
</template>

<style scoped>
.elder-login-page {
  min-height: 100vh;
  padding: 28px 16px;
  display: flex;
  align-items: center;
  justify-content: center;
  background:
    radial-gradient(110% 66% at 12% -10%, rgba(61, 214, 191, 0.24), transparent 62%),
    radial-gradient(100% 60% at 100% 102%, rgba(217, 154, 78, 0.16), transparent 64%),
    linear-gradient(168deg, #0b3a34 0%, #08251f 55%, #051a16 100%);
}

.elder-login-card {
  width: 100%;
  max-width: 440px;
  padding: 32px 28px 26px;
  border-radius: 26px;
  background: #fffdf8;
  border: 1px solid rgba(233, 255, 249, 0.4);
  box-shadow: 0 30px 70px -34px rgba(4, 24, 21, 0.75);
}

.brand {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 20px;
}

.logo {
  width: 50px;
  height: 50px;
  border-radius: 15px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 23px;
  font-weight: 700;
  color: #05332d;
  background: linear-gradient(145deg, #b8ffee 0%, #6ee7d4 48%, #3dd6bf 100%);
  box-shadow: 0 12px 26px -10px rgba(61, 214, 191, 0.6), inset 0 1px 0 rgba(255, 255, 255, 0.7);
}

.brand h1 {
  margin: 0;
  font-size: 24px;
  font-weight: 750;
  letter-spacing: -0.02em;
  color: #102724;
}

.brand p {
  margin: 4px 0 0;
  font-size: 14px;
  color: #5f6f69;
}

.submit {
  width: 100%;
  height: 54px;
  margin-top: 6px;
  font-size: 19px;
  font-weight: 650;
}

.demo {
  margin-top: 18px;
  padding-top: 14px;
  border-top: 1px dashed var(--app-border);
  font-size: 14px;
  line-height: 1.9;
  color: #5f6f69;
}

.demo p {
  margin: 0;
}

.demo code {
  margin-right: 8px;
  padding: 1px 8px;
  border-radius: 6px;
  background: var(--app-primary-soft);
  color: #0b5751;
  font-size: 15px;
}

.family-link {
  display: block;
  margin-top: 14px;
  text-align: center;
  font-size: 16px;
  padding: 10px 0;
  color: var(--app-primary);
  text-decoration: none;
}

/* 适老化：标签、输入、占位符统一放大到 18px，输入框加高、热区更大 */
.elder-form :deep(.el-form-item__label) {
  font-size: 18px;
  line-height: 1.4;
  padding-bottom: 8px;
  color: #1c2b28;
}

.elder-form :deep(.el-input__wrapper) {
  min-height: 58px;
  padding: 0 14px;
  border-radius: 12px;
}

.elder-form :deep(.el-input__inner) {
  font-size: 19px;
  height: 56px;
}

.elder-form :deep(.el-input__inner::placeholder) {
  font-size: 18px;
  color: #8a9a94;
}

.elder-form :deep(.el-form-item.is-error .el-input__wrapper) {
  box-shadow: 0 0 0 2px #ff3b30 inset;
}

.elder-form :deep(.el-form-item__error) {
  position: static;
  padding-top: 8px;
  font-size: 15px;
  line-height: 1.4;
}

.pwd-toggle {
  padding: 6px 4px;
  font-family: inherit;
  font-size: 16px;
  color: var(--app-primary);
  background: transparent;
  border: none;
  cursor: pointer;
}

.demo-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 8px;
}

.demo-item {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 12px 14px;
  font-family: inherit;
  font-size: 17px;
  text-align: left;
  color: #1c2b28;
  background: var(--app-primary-soft);
  border: 1px solid rgba(15, 118, 110, 0.16);
  border-radius: 12px;
  cursor: pointer;
}

.demo-item:hover {
  border-color: var(--app-primary);
}

.demo-item code {
  margin: 0;
  font-size: 16px;
}
</style>
