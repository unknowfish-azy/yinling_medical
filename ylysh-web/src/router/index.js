import { createRouter, createWebHistory } from 'vue-router'
import { getCommunityToken, getElderToken, getToken } from '../utils/auth'

const routes = [
  { path: '/', redirect: '/dashboard' },
  {
    path: '/login',
    name: 'Login',
    component: () => import('../views/LoginView.vue'),
    meta: { title: '家属端登录', standalone: true }
  },
  {
    path: '/elder-login',
    name: 'ElderLogin',
    component: () => import('../views/ElderLoginView.vue'),
    meta: { title: '老人端登录', standalone: true }
  },
  {
    path: '/community/login',
    name: 'CommunityLogin',
    component: () => import('../views/CommunityLoginView.vue'),
    meta: { title: '社区工作台登录', standalone: true }
  },
  {
    path: '/community',
    name: 'CommunityWorkbench',
    component: () => import('../views/CommunityWorkbench.vue'),
    meta: { title: '社区协同工作台', standalone: true, requiresCommunity: true }
  },
  {
    path: '/screen',
    name: 'BigScreen',
    component: () => import('../views/BigScreen.vue'),
    meta: { title: '用药数据驾驶舱', standalone: true, requiresFamily: true }
  },
  {
    path: '/dashboard',
    name: 'Dashboard',
    component: () => import('../views/Dashboard.vue'),
    meta: { title: '用药健康看板' }
  },
  {
    path: '/agent',
    name: 'AgentAssistant',
    component: () => import('../views/AgentAssistant.vue'),
    meta: { title: 'AI 照护助手' }
  },
  {
    path: '/weekly',
    name: 'WeeklyReport',
    component: () => import('../views/WeeklyReport.vue'),
    meta: { title: '健康周报' }
  },
  {
    path: '/plan',
    name: 'PlanManage',
    component: () => import('../views/PlanManage.vue'),
    meta: { title: '用药计划管理' }
  },
  {
    path: '/records',
    name: 'RecordList',
    component: () => import('../views/RecordList.vue'),
    meta: { title: '用药记录列表' }
  },
  {
    path: '/location',
    name: 'LocationTrajectory',
    component: () => import('../views/LocationTrajectory.vue'),
    meta: { title: '老人定位轨迹' }
  },
  {
    path: '/alerts',
    name: 'AlertBoard',
    component: () => import('../views/AlertBoard.vue'),
    meta: { title: '异常预警监控' }
  },
  {
    path: '/emergency',
    name: 'EmergencyBoard',
    component: () => import('../views/EmergencyBoard.vue'),
    meta: { title: '紧急呼救监控' }
  },
  {
    path: '/elders',
    name: 'ElderBind',
    component: () => import('../views/ElderBind.vue'),
    meta: { title: '老人绑定' }
  },
  {
    path: '/notify-settings',
    name: 'NotifySettings',
    component: () => import('../views/NotifySettings.vue'),
    meta: { title: '通知设置' }
  },
  {
    path: '/effect',
    name: 'EffectCenter',
    component: () => import('../views/EffectCenter.vue'),
    meta: { title: '效果评估中心' }
  },
  {
    path: '/model',
    name: 'ModelCenter',
    component: () => import('../views/ModelCenter.vue'),
    meta: { title: 'AI 模型中心' }
  },
  {
    path: '/cloud',
    name: 'CloudCenter',
    component: () => import('../views/CloudCenter.vue'),
    meta: { title: '华为云能力中心' }
  },
  {
    path: '/audit',
    name: 'AuditLog',
    component: () => import('../views/AuditLog.vue'),
    meta: { title: '安全审计日志' }
  },
  {
    path: '/device',
    name: 'DeviceSimulator',
    component: () => import('../views/DeviceSimulator.vue'),
    meta: { title: 'IoT 设备模拟器' }
  },
  {
    path: '/elderly',
    name: 'ElderlyConfirm',
    component: () => import('../views/ElderlyConfirm.vue'),
    meta: { title: '用药确认', standalone: true, requiresElder: true }
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

router.beforeEach((to) => {
  // 社区工作台使用独立账号体系
  if (to.meta.requiresCommunity && !getCommunityToken()) {
    return { path: '/community/login', query: { redirect: to.fullPath } }
  }
  // 老人端页面需要老人端登录
  if (to.meta.requiresElder && !getElderToken()) {
    return { path: '/elder-login', query: { redirect: to.fullPath } }
  }
  // 独立布局但需要家属登录的页面（如全屏数据驾驶舱）
  if (to.meta.requiresFamily && !getToken()) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  // 登录页、老人端登录页不需要家属登录
  if (to.meta.standalone) return true
  if (!getToken()) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  return true
})

router.afterEach((to) => {
  const title = to.meta.title
  document.title = title ? `${title} · 银铃药守` : '银铃药守 · 家属看板'
})

export default router
