<script setup>
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { consentPrivacy, login, register } from '../api/auth'
import { clearAuth, setAuth } from '../utils/auth'
import { playEntryTransition } from '../composables/entryTransition'
import AuthShell from '../components/AuthShell.vue'
import PrivacyConsentDialog from '../components/PrivacyConsentDialog.vue'
import { PRIVACY_VERSION } from '../constants/privacyPolicy'
import { DEMO_MODE } from '../config'
import { useElderStore } from '../stores/elder'

const router = useRouter()
const route = useRoute()
const elderStore = useElderStore()

const mode = ref('login')
const loading = ref(false)
const loginFormRef = ref(null)
const registerFormRef = ref(null)

const loginForm = reactive({ username: '', password: '' })
const registerForm = reactive({ username: '', password: '', confirmPassword: '', nickname: '' })

const forgotVisible = ref(false)

// P0-6：健康数据属于敏感个人信息，登录/注册前必须显式勾选协议
const agreed = ref(false)
const agreementTouched = ref(false)
const agreementVisible = ref(false)

function ensureAgreed() {
  if (agreed.value) return true
  agreementTouched.value = true
  ElMessage.warning('请先阅读并勾选《用户协议》与《隐私政策》')
  return false
}

// 首次登录后的隐私协议门禁：未同意不进入主界面
const consentVisible = ref(false)
const consentDeclined = ref(false)
const pendingPayload = ref(null)

const REMEMBER_KEY = 'ylysh-remember-account'
const rememberAccount = ref(false)
try {
  const saved = localStorage.getItem(REMEMBER_KEY)
  if (saved) {
    rememberAccount.value = true
    loginForm.username = saved
  }
} catch {
  // 隐私模式读不到记住账号，不影响登录
}

// 同时挂 change：输入时立即重新校验并清除错误，不必等失焦
const loginRules = {
  username: [{ required: true, message: '请输入账号', trigger: ['blur', 'change'] }],
  password: [{ required: true, message: '请输入密码', trigger: ['blur', 'change'] }]
}

function confirmPasswordRule(rule, value, callback) {
  if (!value) return callback(new Error('请再次输入密码'))
  if (value !== registerForm.password) return callback(new Error('两次输入的密码不一致'))
  callback()
}

const registerRules = {
  username: [
    { required: true, message: '请输入账号', trigger: ['blur', 'change'] },
    { min: 3, message: '账号至少 3 个字符', trigger: ['blur', 'change'] }
  ],
  password: [
    { required: true, message: '请输入密码', trigger: ['blur', 'change'] },
    { min: 6, message: '密码至少 6 位', trigger: ['blur', 'change'] }
  ],
  confirmPassword: [{ validator: confirmPasswordRule, trigger: ['blur', 'change'] }]
}

function clearField(formRef, field) {
  formRef.value?.clearValidate?.(field)
}

function openForgot() {
  forgotVisible.value = true
}

function rememberLoginName(username) {
  try {
    if (rememberAccount.value && username) {
      localStorage.setItem(REMEMBER_KEY, username)
    } else {
      localStorage.removeItem(REMEMBER_KEY)
    }
  } catch {
    // 写不进去只影响下次是否带出账号
  }
}

async function afterLogin(data) {
  if (data?.code !== 0) {
    ElMessage.error(data?.message || '登录失败')
    return false
  }
  const payload = data.data || {}
  setAuth(payload)
  // 登录响应带了绑定列表就立即生效；随后再向 /api/family/elders 对齐一次，
  // 避免旧会话或后台刚绑定时首页显示「未绑定老人」
  if (Array.isArray(payload.elders)) elderStore.applyElders(payload.elders)
  elderStore.ensureEldersLoaded({ force: true })
  if (payload.user?.privacyConsented === false) {
    pendingPayload.value = payload
    consentDeclined.value = false
    consentVisible.value = true
    return true
  }
  await enterHome(payload)
  return true
}

async function enterHome(payload) {
  // 欢迎语放进转场遮罩里，既避免了 toast 被遮罩挡住，也少一次重复提示
  await playEntryTransition(() => router.replace(route.query.redirect || '/home'), {
    variant: 'simple',
    name: payload.user?.nickname || payload.user?.username || '',
    portal: '家属看板',
    hint: '正在载入用药计划与今日提醒',
    accent: 'teal'
  })
}

async function agreePrivacy() {
  try {
    const result = await consentPrivacy(PRIVACY_VERSION)
    if (result?.code !== 0) {
      ElMessage.error(result?.message || '提交隐私协议同意失败')
      return
    }
    const payload = pendingPayload.value || {}
    const user = { ...(payload.user || {}), ...(result.data || {}), privacyConsented: true }
    // 只更新用户信息，token 与老人列表保持不变
    setAuth({ user })
    consentVisible.value = false
    consentDeclined.value = false
    pendingPayload.value = null
    await enterHome({ ...payload, user })
  } catch {
    // 请求拦截器已提示具体原因
  }
}

function declinePrivacy() {
  consentVisible.value = false
  consentDeclined.value = true
  pendingPayload.value = null
  // 不同意即清除登录态，避免带着 token 直接访问主界面；
  // 页面上的警示条已足够，不再额外弹 toast，避免重复提示
  clearAuth()
}

async function submitLogin() {
  if (loading.value || !loginFormRef.value) return
  if (!ensureAgreed()) return
  try {
    await loginFormRef.value.validate()
  } catch {
    return
  }
  loading.value = true
  try {
    const username = loginForm.username.trim()
    const ok = await afterLogin(await login(username, loginForm.password))
    if (ok) rememberLoginName(username)
  } catch {
    // 网络/服务异常已由 request 拦截器统一提示
  } finally {
    loading.value = false
  }
}

async function submitRegister() {
  if (loading.value || !registerFormRef.value) return
  if (!ensureAgreed()) return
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
    title="让风险主动浮现，让干预协同发生"
    subtitle="面向全人群、全场景的多模态 AI 健康照护与用药安全平台：老人、儿童、慢病与孕产人群，居家 / 社区 / 机构全场景共用一张守护视图。"
    :features="['多模态 AI 主动感知风险', '全人群用药安全守护', '家庭 · 社区 · 专业角色协同闭环']"
  >
    <el-alert
        v-if="consentDeclined"
        class="consent-declined"
        type="warning"
        show-icon
        :closable="false"
        title="未同意隐私协议，无法进入系统"
        description="如需继续使用，请重新登录并在弹窗中点击“同意并继续”。"
      />

    <el-tabs v-model="mode" class="tabs">
        <el-tab-pane label="登录" name="login">
          <el-form ref="loginFormRef" :model="loginForm" :rules="loginRules" label-position="top">
            <el-form-item label="账号" prop="username">
              <el-input
                v-model="loginForm.username"
                placeholder="请输入账号"
                size="large"
                clearable
                @input="clearField(loginFormRef, 'username')"
              />
            </el-form-item>
            <el-form-item label="密码" prop="password">
              <el-input
                v-model="loginForm.password"
                type="password"
                placeholder="请输入密码"
                size="large"
                show-password
                @input="clearField(loginFormRef, 'password')"
                @keyup.enter="submitLogin"
              />
            </el-form-item>
            <div class="field-row">
              <el-checkbox v-model="rememberAccount" size="small">记住账号</el-checkbox>
              <button type="button" class="text-link" @click="openForgot">忘记密码？</button>
            </div>
            <el-checkbox
              v-model="agreed"
              class="agreement-check"
              :class="{ 'is-alert': agreementTouched && !agreed }"
              @change="agreementTouched = false"
            >
              我已阅读并同意
              <button type="button" class="text-link" @click.stop.prevent="agreementVisible = true">《用户协议》</button>
              与
              <router-link to="/privacy" class="text-link" @click.stop>《隐私政策》</router-link>
            </el-checkbox>
            <el-button type="primary" size="large" class="submit" :loading="loading" @click="submitLogin">
              登 录
            </el-button>
          </el-form>
        </el-tab-pane>

        <el-tab-pane label="注册" name="register">
          <el-form ref="registerFormRef" :model="registerForm" :rules="registerRules" label-position="top">
            <el-form-item label="账号" prop="username">
              <el-input
                v-model="registerForm.username"
                placeholder="至少 3 个字符"
                size="large"
                clearable
                @input="clearField(registerFormRef, 'username')"
              />
            </el-form-item>
            <el-form-item label="密码" prop="password">
              <el-input
                v-model="registerForm.password"
                type="password"
                placeholder="至少 6 位"
                size="large"
                show-password
                @input="clearField(registerFormRef, 'password')"
              />
            </el-form-item>
            <el-form-item label="确认密码" prop="confirmPassword">
              <el-input
                v-model="registerForm.confirmPassword"
                type="password"
                placeholder="请再次输入密码"
                size="large"
                show-password
                @input="clearField(registerFormRef, 'confirmPassword')"
              />
            </el-form-item>
            <el-form-item label="称呼（选填）" prop="nickname">
              <el-input v-model="registerForm.nickname" placeholder="如 大女儿" size="large" clearable />
            </el-form-item>
            <el-checkbox
              v-model="agreed"
              class="agreement-check"
              :class="{ 'is-alert': agreementTouched && !agreed }"
              @change="agreementTouched = false"
            >
              我已阅读并同意
              <button type="button" class="text-link" @click.stop.prevent="agreementVisible = true">《用户协议》</button>
              与
              <router-link to="/privacy" class="text-link" @click.stop>《隐私政策》</router-link>
            </el-checkbox>
            <el-button type="primary" size="large" class="submit" :loading="loading" @click="submitRegister">
              注 册 并 登 录
            </el-button>
            <p class="tip">注册后可进入「老人绑定」页面绑定需要照看的老人。</p>
          </el-form>
        </el-tab-pane>
      </el-tabs>

      <div v-if="DEMO_MODE && mode === 'login'" class="demo">
        <span class="demo-label">演示账号</span>
        <div class="demo-row"><code>wang / 123456</code><span>（绑定王秀兰）</span></div>
        <div class="demo-row"><code>li / 123456</code><span>（绑定李建国）</span></div>
      </div>

    <template #footer>
      <router-link to="/elder-login" class="elder-link">老人端登录入口 →</router-link>
      <router-link to="/community/login" class="elder-link">社区工作台入口 →</router-link>
      <router-link v-if="DEMO_MODE" to="/admin/login" class="elder-link">管理后台入口 →</router-link>
      <router-link to="/privacy" class="elder-link privacy-entry">隐私协议</router-link>
    </template>

    <el-dialog v-model="agreementVisible" title="用户协议（摘要）" width="520px" append-to-body>
      <div class="agreement-body">
        <p>1. 本服务用于家庭与社区协同照护老人的用药提醒、健康记录与异常预警，不替代医生的诊断与处方。</p>
        <p>2. 为提供提醒与预警能力，系统会处理老人姓名、用药计划、服药记录、体征与位置等敏感个人信息，处理范围以《隐私政策》为准。</p>
        <p>3. 你需确保已获得被照护老人或其监护人的授权，不得将账号转借他人使用。</p>
        <p>4. 出现紧急情况请优先拨打 120，系统通知存在网络延迟，不作为急救通道。</p>
        <p>5. 完整条款以正式发布的《用户协议》为准，如有疑问可联系社区工作人员。</p>
      </div>
      <template #footer>
        <el-button @click="agreementVisible = false">关闭</el-button>
        <el-button type="primary" @click="agreed = true; agreementTouched = false; agreementVisible = false">
          我已阅读并同意
        </el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="forgotVisible" title="找回密码" width="440px" append-to-body>
      <div class="agreement-body">
        <p>为避免健康数据被冒领，密码重置需由家庭主联系人确认身份后操作。</p>
        <p>请联系家庭主联系人或社区工作台管理员，在「家庭协作」中为你重置登录密码。</p>
        <p v-if="DEMO_MODE">演示环境可直接使用下方演示账号体验。</p>
      </div>
      <template #footer>
        <el-button type="primary" @click="forgotVisible = false">我知道了</el-button>
      </template>
    </el-dialog>
  </AuthShell>

  <PrivacyConsentDialog
    v-model="consentVisible"
    @agree="agreePrivacy"
    @decline="declinePrivacy"
  />
</template>

<style scoped>
.tabs {
  margin-top: 2px;
}

.submit {
  width: 100%;
  margin-top: 10px;
}

.consent-declined {
  margin-bottom: 12px;
}

/* 错误态：输入框红框 + 提示文案留出稳定行高，避免提交后整页跳动 */
:deep(.el-form-item.is-error .el-input__wrapper) {
  box-shadow: 0 0 0 1px #ff3b30 inset;
}

:deep(.el-form-item__error) {
  position: static;
  padding-top: 6px;
  line-height: 1.4;
}

.field-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin: -4px 0 10px;
}

/* P0-6：协议勾选必须默认未选中，未勾选时用红框突出，且不挤压提交按钮 */
.agreement-check {
  display: flex;
  align-items: flex-start;
  margin: 2px 0 2px;
  font-size: 12px;
  line-height: 1.6;
  color: rgba(60, 60, 67, 0.72);
  white-space: normal;
}

.agreement-check.is-alert {
  padding: 6px 8px;
  border-radius: 8px;
  box-shadow: 0 0 0 1px #ff3b30 inset;
}

.text-link {
  padding: 0;
  font-size: 12px;
  color: #007aff;
  background: transparent;
  border: none;
  cursor: pointer;
}

.text-link:hover {
  text-decoration: underline;
}

.agreement-body p {
  margin: 0 0 10px;
  font-size: 13px;
  line-height: 1.8;
  color: #3a3a3c;
}

/* iOS Safari 在输入框字号小于 16px 时会自动放大页面，移动端统一按 16px 渲染 */
@media (max-width: 640px) {
  :deep(.el-input__inner) {
    font-size: 16px;
  }

  :deep(.el-form-item__label) {
    font-size: 14px;
  }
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
