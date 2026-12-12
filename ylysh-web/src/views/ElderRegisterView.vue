<script setup>
/**
 * 老人端自助注册：只要求账号 + 密码，姓名可选。
 * 适老化：大字号、大按钮、单列布局、错误提示直白。
 */
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { elderRegister } from '../api/auth'
import { setElderAuth } from '../utils/auth'
import { playEntryTransition } from '../composables/entryTransition'

const router = useRouter()
const loading = ref(false)
const showPassword = ref(false)
const form = reactive({ username: '', password: '', confirm: '', name: '' })

async function submit() {
  const username = form.username.trim()
  if (!/^[A-Za-z0-9_]{3,32}$/.test(username)) {
    ElMessage.error('账号需 3-32 位，只能用字母、数字或下划线')
    return
  }
  if (form.password.length < 6 || form.password.length > 32) {
    ElMessage.error('密码需 6-32 位')
    return
  }
  if (form.password !== form.confirm) {
    ElMessage.error('两次输入的密码不一样')
    return
  }
  loading.value = true
  try {
    const body = await elderRegister({
      username,
      password: form.password,
      name: form.name.trim() || undefined
    })
    if (body?.code !== 0) {
      ElMessage.error(body?.message || '注册失败，请稍后再试')
      return
    }
    setElderAuth(body.data || {})
    playEntryTransition(() => router.replace('/guardian'), {
      name: body.data?.user?.name || '',
      portal: '老人端',
      hint: '账号创建成功，正在进入您的守护空间',
      accent: 'amber',
      minDuration: 1400
    })
  } catch {
    // 网络异常由 request 拦截器统一提示
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="elder-register-page">
    <div class="elder-register-card">
      <div class="brand">
        <div class="logo">药</div>
        <div>
          <h1>注册老人账号</h1>
          <p>只需账号和密码，马上就能用</p>
        </div>
      </div>

      <div class="field">
        <label for="reg-username">账号</label>
        <el-input
          id="reg-username"
          v-model="form.username"
          size="large"
          placeholder="字母、数字或下划线，3-32 位"
          clearable
        />
      </div>

      <div class="field">
        <label for="reg-password">密码</label>
        <el-input
          id="reg-password"
          v-model="form.password"
          :type="showPassword ? 'text' : 'password'"
          size="large"
          placeholder="至少 6 位"
        >
          <template #suffix>
            <button type="button" class="pwd-toggle" @click="showPassword = !showPassword">
              {{ showPassword ? '隐藏' : '显示' }}
            </button>
          </template>
        </el-input>
      </div>

      <div class="field">
        <label for="reg-confirm">再输一次密码</label>
        <el-input
          id="reg-confirm"
          v-model="form.confirm"
          :type="showPassword ? 'text' : 'password'"
          size="large"
          placeholder="两次密码要一样"
          @keyup.enter="submit"
        />
      </div>

      <div class="field">
        <label for="reg-name">您的称呼（可不填）</label>
        <el-input id="reg-name" v-model="form.name" size="large" placeholder="例如：王奶奶" />
      </div>

      <el-button class="submit" type="primary" :loading="loading" @click="submit">
        注册并进入
      </el-button>

      <router-link class="back-link" to="/elder-login">← 已有账号，返回登录</router-link>
    </div>
  </div>
</template>

<style scoped>
.elder-register-page {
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

.elder-register-card {
  width: 100%;
  max-width: 520px;
  padding: 32px 28px;
  border-radius: 22px;
  background: rgba(255, 255, 255, 0.97);
  box-shadow: 0 24px 60px rgba(0, 0, 0, 0.3);
}

.brand {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-bottom: 22px;
}

.logo {
  width: 54px;
  height: 54px;
  border-radius: 16px;
  display: grid;
  place-items: center;
  font-size: 26px;
  font-weight: 700;
  color: #0b3a34;
  background: linear-gradient(135deg, #7fe3cf, #d9a44e);
}

.brand h1 {
  margin: 0;
  font-size: 26px;
  color: #103a33;
}

.brand p {
  margin: 4px 0 0;
  font-size: 15px;
  color: #547a72;
}

.field {
  margin-bottom: 18px;
}

.field label {
  display: block;
  margin-bottom: 8px;
  font-size: 18px;
  font-weight: 600;
  color: #173f37;
}

.field :deep(.el-input__wrapper) {
  padding: 10px 14px;
  border-radius: 12px;
}

.field :deep(.el-input__inner) {
  font-size: 18px;
}

.pwd-toggle {
  border: 0;
  background: transparent;
  font-size: 16px;
  color: #1d7a68;
  cursor: pointer;
  padding: 4px 6px;
}

.submit {
  width: 100%;
  height: 56px;
  margin-top: 8px;
  border-radius: 14px;
  font-size: 20px;
  font-weight: 700;
}

.back-link {
  display: block;
  margin-top: 16px;
  text-align: center;
  font-size: 16px;
  color: #1d7a68;
  text-decoration: none;
}
</style>