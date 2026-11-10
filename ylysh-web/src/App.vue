<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  AlarmClock,
  ArrowDown,
  Bell,
  ChatDotRound,
  Cloudy,
  Cpu,
  DataBoard,
  DataAnalysis,
  Document,
  Expand,
  Fold,
  List,
  Location,
  Lock,
  Monitor,
  OfficeBuilding,
  Setting,
  TrendCharts,
  User,
  Warning
} from '@element-plus/icons-vue'
import { USE_MOCK } from './config'
import { clearAuth, getElders, getToken, getUser } from './utils/auth'
import { getEmergencyList } from './api/emergency'
import { getRecordList } from './api/record'
import { useEventStream } from './composables/useEventStream'
import DemoGuide from './components/DemoGuide.vue'
import SosAlertWatcher from './components/SosAlertWatcher.vue'

const route = useRoute()
const router = useRouter()
const activeMenu = computed(() => route.path)
const nickname = computed(() => getUser()?.nickname || getUser()?.username || '家属')
const elders = computed(() => getElders())
const avatarText = computed(() => (nickname.value || '家').slice(0, 1))

// 侧边栏折叠状态持久化，窄屏用户可腾出内容空间
const collapsed = ref(localStorage.getItem('sidebar-collapsed') === '1')
function toggleSidebar() {
  collapsed.value = !collapsed.value
  localStorage.setItem('sidebar-collapsed', collapsed.value ? '1' : '0')
}

const todayText = new Date().toLocaleDateString('zh-CN', {
  month: 'long',
  day: 'numeric',
  weekday: 'long'
})

// 按使用场景分组，避免一长串菜单难以扫读
const menuGroups = [
  {
    title: '概览',
    items: [
      { path: '/dashboard', label: '数据看板', icon: DataBoard },
      { path: '/agent', label: 'AI 照护助手', icon: ChatDotRound },
      { path: '/weekly', label: '健康周报', icon: Document },
      { path: '/screen', label: '数据驾驶舱', icon: Monitor }
    ]
  },
  {
    title: '用药照护',
    items: [
      { path: '/plan', label: '用药计划管理', icon: AlarmClock },
      { path: '/records', label: '用药记录列表', icon: List },
      { path: '/location', label: '老人定位轨迹', icon: Location },
      { path: '/alerts', label: '异常预警监控', icon: Warning },
      { path: '/emergency', label: '紧急呼救监控', icon: Bell }
    ]
  },
  {
    title: '平台能力',
    items: [
      { path: '/device', label: 'IoT 设备模拟器', icon: Cpu },
      { path: '/effect', label: '效果评估中心', icon: TrendCharts },
      { path: '/model', label: 'AI 模型中心', icon: DataAnalysis },
      { path: '/cloud', label: '华为云能力中心', icon: Cloudy },
      { path: '/audit', label: '安全审计日志', icon: Lock }
    ]
  },
  {
    title: '协同与账号',
    items: [
      { path: '/community/login', label: '社区协同工作台', icon: OfficeBuilding },
      { path: '/notify-settings', label: '通知设置', icon: Setting },
      { path: '/elders', label: '老人绑定', icon: User }
    ]
  }
]

// 消息中心：聚合未处理呼救与严重漏服，30 秒轮询 + SSE 实时刷新
const notifyVisible = ref(false)
const sosCount = ref(0)
const severeCount = ref(0)
const notifyTotal = computed(() => sosCount.value + severeCount.value)
let notifyTimer = null
let notifyDebounce = null

async function refreshNotify() {
  if (route.meta.standalone || !getToken()) return
  try {
    const [events, recordResult] = await Promise.all([
      getEmergencyList(0, { silent: true }),
      getRecordList({ page: 1, size: 1, status: 7 })
    ])
    sosCount.value = events.length
    severeCount.value = Number(recordResult?.stats?.severe) || 0
  } catch {
    // 静默失败，不打扰当前操作
  }
}

useEventStream(() => {
  if (notifyDebounce) return
  notifyDebounce = window.setTimeout(() => {
    notifyDebounce = null
    refreshNotify()
  }, 800)
})

function goMessage(path) {
  notifyVisible.value = false
  router.push(path)
}

function logout() {
  clearAuth()
  ElMessage.success('已退出登录')
  router.replace('/login')
}

function handleUserCommand(command) {
  if (command === 'logout') {
    logout()
  }
}

onMounted(() => {
  refreshNotify()
  notifyTimer = window.setInterval(refreshNotify, 30000)
})

onBeforeUnmount(() => {
  if (notifyTimer) window.clearInterval(notifyTimer)
  if (notifyDebounce) window.clearTimeout(notifyDebounce)
})
</script>

<template>
  <!-- 老人端 H5 等独立页面不套家属看板布局 -->
  <router-view v-if="route.meta.standalone" />

  <el-container v-else class="layout">
    <el-aside :width="collapsed ? '78px' : '236px'" class="sidebar" :class="{ collapsed }">
      <div class="brand">
        <div class="logo">药</div>
        <div v-show="!collapsed" class="brand-text">
          <div class="brand-title">银铃药守</div>
          <div class="brand-sub">家属看板</div>
        </div>
      </div>

      <el-menu
        :default-active="activeMenu"
        router
        :collapse="collapsed"
        :collapse-transition="false"
        class="side-menu"
      >
        <template v-for="group in menuGroups" :key="group.title">
          <div v-show="!collapsed" class="menu-group-title">{{ group.title }}</div>
          <el-menu-item v-for="item in group.items" :key="item.path" :index="item.path">
            <el-icon><component :is="item.icon" /></el-icon>
            <template #title>{{ item.label }}</template>
          </el-menu-item>
        </template>
      </el-menu>

      <div v-show="!collapsed" class="sidebar-footer">
        <span class="status-dot" :class="{ mock: USE_MOCK }"></span>
        <span class="status-text">{{ USE_MOCK ? '模拟数据模式' : '已连接后端' }}</span>
      </div>
    </el-aside>

    <el-container class="workspace">
      <!-- 全局呼救强提醒：任意家属端页面收到 SOS 都会弹出红条与警报 -->
      <SosAlertWatcher />

      <el-header class="topbar">
        <div class="topbar-left">
          <button type="button" class="icon-btn" :title="collapsed ? '展开菜单' : '收起菜单'" @click="toggleSidebar">
            <el-icon><Expand v-if="collapsed" /><Fold v-else /></el-icon>
          </button>
          <div class="topbar-heading">
            <span class="topbar-title">{{ route.meta.title || '家属看板' }}</span>
            <span class="topbar-crumb">银铃药守 · 家属端</span>
          </div>
        </div>

        <div class="topbar-user">
          <span class="date-chip">{{ todayText }}</span>

          <el-badge :value="notifyTotal" :hidden="!notifyTotal" :max="99" class="notify-badge">
            <el-popover v-model:visible="notifyVisible" placement="bottom-end" :width="330" trigger="click">
              <template #reference>
                <button type="button" class="icon-btn notify-btn" title="消息中心">
                  <el-icon><Bell /></el-icon>
                </button>
              </template>
              <div class="notify-panel">
                <div class="notify-head">
                  <span>待关注消息</span>
                  <b>{{ notifyTotal }}</b>
                </div>
                <button type="button" class="notify-item" @click="goMessage('/emergency')">
                  <span class="notify-dot danger"></span>
                  <span class="notify-text">
                    <span class="notify-title">待处理紧急呼救</span>
                    <span class="notify-desc">老人触发 SOS 后立即告警，3 分钟未处理自动升级</span>
                  </span>
                  <span class="notify-count">{{ sosCount }}</span>
                </button>
                <button type="button" class="notify-item" @click="goMessage('/records?status=7')">
                  <span class="notify-dot warn"></span>
                  <span class="notify-text">
                    <span class="notify-title">严重漏服记录</span>
                    <span class="notify-desc">建议立刻电话联系老人确认身体状况</span>
                  </span>
                  <span class="notify-count">{{ severeCount }}</span>
                </button>
                <div v-if="!notifyTotal" class="notify-empty">暂无待关注消息</div>
                <div class="notify-foot">
                  <button type="button" class="link-btn" @click="goMessage('/notify-settings')">
                    配置飞书 / 短信通知
                  </button>
                </div>
              </div>
            </el-popover>
          </el-badge>

          <el-tag v-if="elders.length && !collapsed" type="success" effect="plain" size="small" class="elder-tag">
            照看 {{ elders.map((elder) => elder.name).join('、') }}
          </el-tag>

          <el-dropdown trigger="click" @command="handleUserCommand">
            <button type="button" class="user-chip">
              <span class="avatar">{{ avatarText }}</span>
              <span class="user-name">{{ nickname }}</span>
              <el-icon class="chevron"><ArrowDown /></el-icon>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item disabled>当前账号：{{ nickname }}</el-dropdown-item>
                <el-dropdown-item command="logout" divided>退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </el-header>

      <el-main class="main">
        <router-view />
      </el-main>
    </el-container>

    <DemoGuide />
  </el-container>
</template>

<style scoped>
.layout {
  height: 100vh;
  background: transparent;
}

.sidebar {
  display: flex;
  flex-direction: column;
  padding: 18px 12px 14px;
  background: rgba(255, 255, 255, 0.92);
  border-right: 1px solid var(--app-border);
  backdrop-filter: blur(10px);
  transition: width var(--app-transition);
  overflow: hidden;
}

.brand {
  display: flex;
  align-items: center;
  gap: 11px;
  padding: 2px 8px 18px;
}

.logo {
  flex: none;
  width: 42px;
  height: 42px;
  border-radius: 13px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 20px;
  font-weight: 700;
  color: #ffffff;
  background: linear-gradient(135deg, #14b8a6, #0d9488 60%, #0a776e);
  box-shadow: 0 8px 18px rgba(13, 148, 136, 0.28);
}

.brand-text {
  min-width: 0;
  white-space: nowrap;
}

.brand-title {
  font-size: 17px;
  font-weight: 650;
  letter-spacing: 0.3px;
  color: var(--app-text);
}

.brand-sub {
  margin-top: 2px;
  font-size: 11.5px;
  letter-spacing: 0.4px;
  color: var(--app-text-muted);
}

.side-menu {
  flex: 1;
  overflow-y: auto;
  border-right: none;
  background: transparent;
}

.side-menu::-webkit-scrollbar {
  width: 0;
}

.menu-group-title {
  padding: 14px 12px 6px;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.12em;
  color: #9aa7ad;
}

.side-menu .el-menu-item {
  position: relative;
  height: 42px;
  line-height: 42px;
  margin-bottom: 4px;
  border-radius: 10px;
  font-size: 13.5px;
  color: #4a5560;
  transition: background-color var(--app-transition), color var(--app-transition);
}

.side-menu .el-menu-item .el-icon {
  font-size: 17px;
  color: #7d8b93;
  transition: color var(--app-transition);
}

.side-menu .el-menu-item:hover {
  background: #f3f8f7;
  color: var(--app-text);
}

.side-menu .el-menu-item.is-active {
  background: linear-gradient(90deg, #e6f4f2, #f2fbf9);
  color: var(--app-primary-dark);
  font-weight: 600;
}

.side-menu .el-menu-item.is-active::before {
  content: '';
  position: absolute;
  left: 0;
  top: 50%;
  width: 3px;
  height: 18px;
  border-radius: 3px;
  transform: translateY(-50%);
  background: linear-gradient(180deg, #2dd4bf, #0d9488);
}

.side-menu .el-menu-item.is-active .el-icon {
  color: var(--app-primary);
}

.sidebar.collapsed {
  padding-left: 10px;
  padding-right: 10px;
}

.sidebar.collapsed .brand {
  justify-content: center;
  padding-left: 0;
  padding-right: 0;
}

.sidebar.collapsed .side-menu .el-menu-item {
  justify-content: center;
  padding: 0 !important;
}

.sidebar-footer {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px 10px 2px;
  border-top: 1px solid #f0f3f6;
  font-size: 12px;
  color: var(--app-text-muted);
  white-space: nowrap;
}

.status-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #10b981;
  box-shadow: 0 0 0 3px rgba(16, 185, 129, 0.14);
}

.status-dot.mock {
  background: #f59e0b;
  box-shadow: 0 0 0 3px rgba(245, 158, 11, 0.16);
}

.workspace {
  min-width: 0;
}

.topbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  height: 62px;
  padding: 0 22px;
  background: rgba(255, 255, 255, 0.86);
  border-bottom: 1px solid var(--app-border);
  backdrop-filter: blur(10px);
}

.topbar-left {
  display: flex;
  align-items: center;
  gap: 12px;
}

.icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  padding: 0;
  color: #5b6b73;
  background: #f5f8f9;
  border: 1px solid transparent;
  border-radius: 10px;
  cursor: pointer;
  transition: all var(--app-transition);
}

.icon-btn:hover {
  color: var(--app-primary);
  background: var(--app-primary-soft);
  border-color: #d4ece8;
}

.topbar-heading {
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.topbar-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--app-text);
}

.topbar-crumb {
  font-size: 11px;
  letter-spacing: 0.3px;
  color: var(--app-text-muted);
}

.topbar-user {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 13px;
  color: var(--app-text-muted);
}

.date-chip {
  padding: 5px 10px;
  font-size: 12px;
  color: var(--app-text-sub);
  background: #f5f8f9;
  border-radius: 999px;
}

.notify-btn {
  position: relative;
}

.elder-tag {
  max-width: 220px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.user-chip {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 8px 4px 4px;
  background: #f5f8f9;
  border: 1px solid transparent;
  border-radius: 999px;
  cursor: pointer;
  transition: all var(--app-transition);
}

.user-chip:hover {
  background: #eef6f4;
  border-color: #d9ece9;
}

.avatar {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  font-size: 12px;
  font-weight: 700;
  color: #ffffff;
  border-radius: 50%;
  background: linear-gradient(135deg, #14b8a6, #0d9488);
}

.user-name {
  max-width: 96px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
  font-weight: 500;
  color: var(--app-text);
}

.chevron {
  font-size: 12px;
  color: #9aa7ad;
}

.notify-panel {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.notify-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-bottom: 8px;
  margin-bottom: 2px;
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text);
  border-bottom: 1px solid #eef2f5;
}

.notify-head b {
  color: #d97706;
}

.notify-item {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 10px;
  text-align: left;
  background: #fafcfc;
  border: 1px solid #eef2f5;
  border-radius: 10px;
  cursor: pointer;
  transition: all var(--app-transition);
}

.notify-item:hover {
  background: #f0fdfa;
  border-color: #a7f3d0;
}

.notify-dot {
  flex: none;
  width: 8px;
  height: 8px;
  border-radius: 50%;
}

.notify-dot.danger {
  background: #ef4444;
}

.notify-dot.warn {
  background: #f59e0b;
}

.notify-text {
  display: flex;
  flex-direction: column;
  gap: 2px;
  flex: 1;
}

.notify-title {
  font-size: 13px;
  font-weight: 600;
  color: #1f2d3d;
}

.notify-desc {
  font-size: 11px;
  line-height: 1.5;
  color: var(--app-text-muted);
}

.notify-count {
  font-size: 16px;
  font-weight: 700;
  color: #b45309;
}

.notify-empty {
  padding: 18px 0;
  font-size: 12px;
  color: #9aa7ad;
  text-align: center;
}

.notify-foot {
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px dashed var(--app-border);
  text-align: center;
}

.link-btn {
  border: none;
  background: transparent;
  font-size: 12px;
  color: var(--app-primary);
  cursor: pointer;
  padding: 2px 6px;
  border-radius: 6px;
  transition: background-color var(--app-transition);
}

.link-btn:hover {
  background: var(--app-primary-soft);
}

.main {
  padding: 0;
  overflow-y: auto;
  background: transparent;
}

@media (max-width: 1280px) {
  .date-chip {
    display: none;
  }
}

@media (max-width: 900px) {
  .topbar {
    padding: 0 14px;
  }

  .topbar-crumb,
  .user-name {
    display: none;
  }

  .elder-tag {
    max-width: 130px;
  }
}
</style>
