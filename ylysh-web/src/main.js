import { createApp } from 'vue'
import ElementPlus from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import 'element-plus/dist/index.css'
import App from './App.vue'
import router from './router'
import './styles/global.css'
import './styles/motion.css'
import './styles/ios-family.css'
import { installRipple } from './utils/ripple'

const app = createApp(App).use(router).use(ElementPlus, { locale: zhCn })

// 等首个路由解析完成再挂载：否则直接打开 /login、/admin/login 等独立页时，
// App 会先按家属看板布局渲染一帧并发出无令牌请求，401 后把页面踢回家属登录页
router.isReady().then(() => app.mount('#app'))

// 全局按钮涟漪：委托一次，全站按钮都有按压反馈
installRipple()

// 注册 Service Worker：支持安装到桌面与离线打开，家属在外也能快速查看告警
if ('serviceWorker' in navigator) {
  window.addEventListener('load', () => {
    navigator.serviceWorker.register('/sw.js').catch(() => {
      // 非 HTTPS 或浏览器限制时静默降级，不影响主流程
    })
  })
}
