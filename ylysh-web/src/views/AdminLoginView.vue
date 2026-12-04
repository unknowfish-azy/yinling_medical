<script setup>
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { adminLogin } from '../api/admin'
import { setAdminAuth } from '../utils/auth'
import { playEntryTransition } from '../composables/entryTransition'
import AuthShell from '../components/AuthShell.vue'

const router = useRouter()
const formRef = ref(null)
const loading = ref(false)
const form = reactive({ username: '', password: '' })

const rules = {
  username: [{ required: true, message: '请输入管理员账号', trigger: 'blur' }],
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
    const body = await adminLogin(form.username.trim(), form.password)
    if (body?.code !== 0) {
      ElMessage.error(body?.message || '登录失败')
      return
    }
    setAdminAuth(body.data || {})
    playEntryTransition(() => router.replace('/admin'), {
      name: body.data?.user?.realName || body.data?.user?.username || '管理员',
      portal: '管理后台',
      hint: '正在校验管理员权限',
      accent: 'slate'
    })
  } catch {
    // 网络异常由 request 拦截器统一提示
  } finally {
    loading.value = false
  }
}

function useDemo() {
  form.username = 'admin'
  form.password = '123456'
}
</script>

<template>
  <AuthShell
    portal="管理后台"
    tone="cool"
    title="用制度与技术，守住每一份养老数据"
    subtitle="账号治理、分级权限与全量审计留痕，让社区协作安全、可追溯。"
    :features="['账号与角色分级治理', '敏感操作全量审计', '数据库迁移与系统观测']"
  >
    <el-alert
        type="info"
        :closable="false"
        show-icon
        title="管理员仅可管理社区账号、查看审计与系统概览，不能查看老人用药数据"
        class="notice"
      />

      <el-form ref="formRef" :model="form" :rules="rules" label-position="top">
        <el-form-item label="管理员账号" prop="username">
          <el-input v-model="form.username" placeholder="如 admin" size="large" clearable />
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
          登 录 后 台
        </el-button>
      </el-form>

      <div class="demo">
        <div class="demo-title">演示账号（开发环境）</div>
        <button type="button" class="demo-btn" @click="useDemo">管理员 admin · 密码 123456</button>
      </div>

    <template #footer>
      <router-link to="/login" class="auth-link">家属端登录 →</router-link>
      <router-link to="/community/login" class="auth-link">社区工作台 →</router-link>
      <router-link to="/elder-login" class="auth-link">老人端登录 →</router-link>
    </template>
  </AuthShell>
</template>

<style scoped>
.notice {
  margin-bottom: 16px;
}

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

.demo-btn {
  width: 100%;
  padding: 9px 10px;
  border: 1px solid var(--app-border);
  background: var(--app-surface-2);
  color: var(--app-text-sub);
  border-radius: 10px;
  font-size: 12px;
  cursor: pointer;
  transition: background var(--app-transition), border-color var(--app-transition);
}

.demo-btn:hover {
  background: var(--app-surface);
  border-color: var(--app-primary);
  color: var(--app-primary);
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
