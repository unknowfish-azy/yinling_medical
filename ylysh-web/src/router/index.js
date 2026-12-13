import { createRouter, createWebHistory } from 'vue-router'
import { nextTick } from 'vue'
import { getAdminToken, getCommunityToken, getElderToken, getToken } from '../utils/auth'

/** 端角色枚举：路由 meta 与守卫统一取值，避免各处散落字符串 */
export const ROLE = Object.freeze({
  ADMIN: 'admin',
  COMMUNITY: 'community',
  FAMILY: 'family',
  ELDER: 'elder'
})

const routes = [
  { path: '/', redirect: '/home' },
  {
    path: '/login',
    name: 'Login',
    component: () => import('../views/LoginView.vue'),
    meta: { title: '家属端登录', standalone: true }
  },
  {
    // 隐私协议独立页：未登录也可查看，登录页与账号设置均指向这里
    path: '/privacy',
    name: 'PrivacyPolicy',
    component: () => import('../views/PrivacyPolicyView.vue'),
    meta: { title: '隐私协议', standalone: true }
  },
  {
    path: '/elder-login',
    name: 'ElderLogin',
    component: () => import('../views/ElderLoginView.vue'),
    meta: { title: '老人端登录', standalone: true }
  },
  {
    path: '/elder-register',
    name: 'ElderRegister',
    component: () => import('../views/ElderRegisterView.vue'),
    meta: { title: '老人端注册', standalone: true }
  },
  {
    path: '/community/login',
    name: 'CommunityLogin',
    component: () => import('../views/CommunityLoginView.vue'),
    meta: { title: '社区工作台登录', standalone: true }
  },
  {
    path: '/admin/login',
    name: 'AdminLogin',
    component: () => import('../views/AdminLoginView.vue'),
    meta: { title: '管理后台登录', standalone: true }
  },
  {
    path: '/admin',
    name: 'AdminConsole',
    component: () => import('../views/AdminConsole.vue'),
    meta: { title: '系统管理后台', standalone: true, requiresAdmin: true }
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
    meta: { title: '照护态势驾驶舱', standalone: true, requiresFamily: true }
  },
  {
    path: '/home',
    name: 'HomeIndex',
    component: () => import('../views/HomeIndex.vue'),
    // 首页自带门户侧栏，不再叠加全局上下文栏
    meta: { title: '照护智能入口', hideContext: true }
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
    // 对话页本身带右侧依据栏，避免与全局上下文栏重复
    meta: { title: '照护决策智能体', hideContext: true }
  },
  {
    path: '/tasks',
    name: 'EdaTaskCenter',
    component: () => import('../views/EdaTaskCenter.vue'),
    meta: { title: '智能体任务中心' }
  },
  {
    path: '/weekly',
    name: 'WeeklyReport',
    component: () => import('../views/WeeklyReport.vue'),
    meta: { title: '健康周报' }
  },
  {
    path: '/medical-report',
    name: 'MedicalReport',
    component: () => import('../views/MedicalReport.vue'),
    meta: { title: '就诊报告' }
  },
  {
    // 家属上传的病历原件：只有本家庭绑定的老人可见，社区端据此做护理
    path: '/cases',
    name: 'MedicalCaseArchive',
    component: () => import('../views/MedicalCaseArchive.vue'),
    meta: { title: '病例档案' }
  },
  {
    path: '/care',
    name: 'FamilyCare',
    component: () => import('../views/FamilyCare.vue'),
    meta: { title: '家庭协作' }
  },
  {
    path: '/plan',
    name: 'PlanManage',
    component: () => import('../views/PlanManage.vue'),
    meta: { title: '用药计划管理' }
  },
  {
    path: '/plan/safety',
    name: 'MedicationSafety',
    component: () => import('../views/MedicationSafety.vue'),
    meta: { title: '在服用药安全' }
  },
  {
    // 拍照识别落库后逐字段人工确认，确认结果才允许用于创建用药计划
    path: '/plan/ocr',
    name: 'OcrConfirm',
    component: () => import('../views/OcrConfirmView.vue'),
    meta: { title: '药品识别确认' }
  },
  {
    path: '/records',
    name: 'RecordList',
    component: () => import('../views/RecordList.vue'),
    meta: { title: '用药记录列表' }
  },
  {
    // 家属主动提醒：老人端数字健康助手朗读并回执
    path: '/remind',
    name: 'FamilyReminder',
    component: () => import('../views/FamilyReminder.vue'),
    meta: { title: '提醒与关怀' }
  },
  {
    // 体征记录 + 复诊日程
    path: '/health-track',
    name: 'HealthTrack',
    component: () => import('../views/HealthTrack.vue'),
    meta: { title: '健康跟踪' }
  },
  {
    // 一页式就医摘要，可打印/另存 PDF
    path: '/travel-pack',
    name: 'TravelPack',
    component: () => import('../views/TravelPack.vue'),
    meta: { title: '就医随身包' }
  },
  {
    // 照护者负担评估与分工建议
    path: '/caregiver',
    name: 'CaregiverSupport',
    component: () => import('../views/CaregiverSupport.vue'),
    meta: { title: '照护者支持' }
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
    meta: { title: '照护效果' }
  },
  {
    // 决策深度：不确定性 / 因果稳健性 / 最优分配 / 知识推理
    path: '/depth',
    name: 'DepthCenter',
    component: () => import('../views/DepthCenter.vue'),
    meta: { title: '决策深度' }
  },
  {
    // 用药知识：照顾者侧的用药素养（图谱 + 测评 + 掌握度），不进老人端
    path: '/kg',
    name: 'KnowledgeGraph',
    component: () => import('../views/KnowledgeGraph.vue'),
    meta: { title: '用药知识图谱' }
  },
  {
    path: '/kg/library',
    name: 'DrugLibrary',
    component: () => import('../views/DrugLibrary.vue'),
    meta: { title: '用药知识库' }
  },
  {
    path: '/kg/quiz',
    name: 'KnowledgeQuiz',
    component: () => import('../views/KnowledgeQuiz.vue'),
    meta: { title: '用药知识测评' }
  },
  {
    path: '/kg/review',
    name: 'KnowledgeReview',
    component: () => import('../views/KnowledgeReview.vue'),
    meta: { title: '错题本与成长档案' }
  },
  {
    path: '/rehearsal',
    name: 'RehearsalPractice',
    component: () => import('../views/RehearsalPractice.vue'),
    // 演练页自带场景侧栏，保证对话区宽度
    meta: { title: '照护沟通演练', hideContext: true }
  },
  {
    path: '/community-care',
    name: 'CommunityCare',
    component: () => import('../views/CommunityCare.vue'),
    meta: { title: '社区关怀' }
  },
  {
    path: '/model',
    name: 'ModelCenter',
    component: () => import('../views/ModelCenter.vue'),
    meta: { title: 'AI 模型中心', requiresAdmin: true, hideContext: true }
  },
  {
    path: '/cloud',
    name: 'CloudCenter',
    component: () => import('../views/CloudCenter.vue'),
    meta: { title: '华为云能力中心', requiresAdmin: true, hideContext: true }
  },
  {
    path: '/audit',
    name: 'AuditLog',
    component: () => import('../views/AuditLog.vue'),
    meta: { title: '隐私与访问记录' }
  },
  {
    path: '/device',
    name: 'DeviceSimulator',
    component: () => import('../views/DeviceSimulator.vue'),
    meta: { title: 'IoT 设备管理', requiresAdmin: true, hideContext: true }
  },
  {
    // 家属端多人群守护模式配置：本地演示配置，后端人群策略尚未接入
    path: '/guardian-modes',
    name: 'GuardianModeSettings',
    component: () => import('../views/GuardianModeSettings.vue'),
    meta: { title: '守护模式配置' }
  },
  {
    // 数字守护空间：老人端主入口，只有「用药确认 / 紧急呼救 / 语音问答」三个操作
    path: '/guardian',
    name: 'GuardianSpace',
    component: () => import('../views/GuardianSpace.vue'),
    // requiresSubject 是主体语义（当前仅长者）；requiresElder 保留兼容旧读取方
    // familySkin：虽然是独立页（不套家属端外壳），但仍需要 body.ios-family，
    // 由 ios-family.css 统一接管深浅色令牌，避免老人端深色样式散落在各页面里
    meta: { title: '数字守护空间', standalone: true, familySkin: true, requiresSubject: ROLE.ELDER, requiresElder: true }
  },
  {
    // 旧版完整功能页保留，作为守护空间里「用药确认完整页」的落地页
    path: '/elderly',
    name: 'ElderlyConfirm',
    component: () => import('../views/ElderlyConfirm.vue'),
    meta: { title: '用药确认', standalone: true, requiresSubject: ROLE.ELDER, requiresElder: true }
  },
  {
    // GLB 数字人独立预览：先给评审验收，通过前不接入老人端
    path: '/digital-human-preview',
    name: 'DigitalHumanPreview',
    component: () => import('../views/DigitalHumanPreview.vue'),
    meta: { title: '数字人预览', standalone: true }
  },
  {
    // 数字伙伴独立展示页：验证 3D 场景的旋转/缩放/动作/表情/双环境与降级，通过前不接入老人端
    path: '/guardian-twin-showcase',
    name: 'GuardianTwinShowcase',
    component: () => import('../views/GuardianTwinShowcase.vue'),
    meta: { title: '数字伙伴展示', standalone: true }
  },
  {
    // Face Lab：面部动画专项调试（形态键 / 表情 / 口型 / TTS），仅验收使用，不接入业务流程
    path: '/digital-human/face-lab',
    name: 'DigitalHumanFaceLab',
    component: () => import('../views/DigitalHumanFaceLab.vue'),
    meta: { title: '面部调试 Face Lab', standalone: true }
  },
  {
    // 数字人工作室：科技风场景 / 坐姿对话 / 动作与表情 / 外观参数，独立验收，不接入业务流程
    path: '/digital-human/studio',
    name: 'DigitalHumanStudio',
    component: () => import('../views/DigitalHumanStudio.vue'),
    meta: { title: '数字人工作室', standalone: true }
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

/**
 * View Transitions 渐进增强
 * 只有家庭端同布局页面之间才做原生转场；支持度不足或用户减少动效时直接跳过。
 */
function canUseViewTransition(to, from) {
  if (typeof document === 'undefined' || typeof document.startViewTransition !== 'function') return false
  if (typeof window !== 'undefined' && window.matchMedia?.('(prefers-reduced-motion: reduce)').matches) return false
  if (!from || !from.name || to.path === from.path) return false
  if (to.meta.standalone || from.meta.standalone) return false
  if (to.meta.requiresAdmin || from.meta.requiresAdmin) return false
  if (to.meta.requiresCommunity || from.meta.requiresCommunity) return false
  return true
}

router.beforeEach(async (to, from) => {
  // 管理后台使用独立账号体系
  if (to.meta.requiresAdmin && !getAdminToken()) {
    return { path: '/admin/login', query: { redirect: to.fullPath } }
  }
  // 仅管理员可进的页面（如 /model、/cloud、/device）只需管理员令牌，不再要求家属端登录
  if (to.meta.requiresAdmin) return true
  // 社区工作台使用独立账号体系
  if (to.meta.requiresCommunity && !getCommunityToken()) {
    return { path: '/community/login', query: { redirect: to.fullPath } }
  }
  // 主体页面需要老人端登录：优先读 requiresSubject，旧 requiresElder 继续兼容
  const requiresElderSubject = to.meta.requiresSubject === ROLE.ELDER || to.meta.requiresElder
  if (requiresElderSubject && !getElderToken()) {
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
  if (canUseViewTransition(to, from)) {
    await new Promise((resolve) => {
      try {
        document.startViewTransition(async () => {
          document.body.classList.add('vt-active')
          resolve()
          await nextTick()
          window.setTimeout(() => document.body.classList.remove('vt-active'), 420)
        })
      } catch {
        resolve()
      }
    })
  }
  return true
})

router.afterEach((to) => {
  const title = to.meta.title
  document.title = title ? `${title} · 灵犀守护` : '灵犀守护 · 全人群全场景多模态 AI 健康照护与用药安全平台'
})

export default router
