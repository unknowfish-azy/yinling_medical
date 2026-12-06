/**
 * 全局开关：USE_MOCK = true 时所有接口走本地模拟数据，不请求后端。
 * 后端联调时改为 false（或后续改成读取 import.meta.env.VITE_USE_MOCK）。
 */
export const USE_MOCK = false

/**
 * 演示模式：控制登录页是否展示演示账号、一键填充与管理后台入口。
 * 正式环境打包时设置 VITE_DEMO_MODE=false 即可隐藏，无需改代码。
 */
export const DEMO_MODE = import.meta.env.VITE_DEMO_MODE !== 'false'

// 接口前缀。开发环境由 vite.config.js 的 proxy 把 /backend 转发到 http://localhost:8080，
// 因此实际请求仍是 http://localhost:8080/api/medication-plan/list 等地址。
// 打包部署时若前后端同域，可保持为空字符串 ''；若跨域部署，改成后端的完整地址。
export const API_BASE = '/backend'

/**
 * 高德地图 Web 端 Key（可选）。
 * 不配置时定位轨迹页自动降级为 ECharts 自绘轨迹，功能不受影响；
 * 配置后展示真实街道底图、围栏圆圈与地址反查。
 * 本地可在 .env.local 中设置：VITE_AMAP_KEY=xxx、VITE_AMAP_SECURITY_CODE=xxx
 *
 * 注意：高德 JS API 2.0 必须同时提供 Key 与安全密钥（securityJsCode），
 * 缺任意一项都会报 INVALID_USER_SCODE / INVALID_USER_KEY 导致底图空白，
 * 因此这里要求两者齐全才启用高德，否则继续使用内置轨迹图。
 */
export const AMAP_KEY = import.meta.env.VITE_AMAP_KEY || ''
export const AMAP_SECURITY_CODE = import.meta.env.VITE_AMAP_SECURITY_CODE || ''
export const AMAP_ENABLED = Boolean(AMAP_KEY && AMAP_SECURITY_CODE)
