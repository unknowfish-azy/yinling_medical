/**
 * 页面主题配色
 *
 * 家属端所有功能页共用同一套布局，长期使用容易「到哪都长得一样」。
 * 这里按路由给每页分配一个主题色，并按功能分组分配一种背景纹理，
 * 由 App.vue 把 CSS 变量注入到内容区，统一的标题装饰、卡片描边、
 * 背景氛围就都跟着当前页面变色，不需要逐页改样式。
 */

const GROUP_META = {
  overview: { label: '概览', motif: 'aurora' },
  knowledge: { label: '用药知识', motif: 'grid' },
  care: { label: '用药照护', motif: 'ribbon' },
  alert: { label: '预警与呼救', motif: 'rings' },
  people: { label: '协同与账号', motif: 'beam' },
  system: { label: '系统与设备', motif: 'scan' }
}

// 每页一个主色：同组共享纹理，颜色区分页面，避免整站一片青绿。
// 统一压深、降饱和，和暖白纸底放在一起更像医疗品牌，而不是后台模板。
const PAGES = {
  '/guardian': { group: 'overview', accent: '#0f8a7c' },
  '/home': { group: 'overview', accent: '#0f766e' },
  '/dashboard': { group: 'overview', accent: '#1d6fb8' },
  '/agent': { group: 'overview', accent: '#7c5cd6' },
  '/tasks': { group: 'overview', accent: '#0e7490' },
  '/weekly': { group: 'overview', accent: '#5b6bd6' },
  '/medical-report': { group: 'overview', accent: '#0f6b64' },
  '/cases': { group: 'overview', accent: '#1473a8' },
  '/effect': { group: 'overview', accent: '#c2843a' },
  '/depth': { group: 'overview', accent: '#8b5cf6' },

  '/kg': { group: 'knowledge', accent: '#7c3aed' },
  '/kg/library': { group: 'knowledge', accent: '#4f46e5' },
  '/kg/quiz': { group: 'knowledge', accent: '#0e8fb8' },
  '/kg/review': { group: 'knowledge', accent: '#b45309' },
  '/rehearsal': { group: 'knowledge', accent: '#d6336c' },

  '/plan': { group: 'care', accent: '#c8873c' },
  '/plan/safety': { group: 'care', accent: '#d06a2c' },
  '/records': { group: 'care', accent: '#1189b0' },
  '/remind': { group: 'care', accent: '#b45309' },
  '/health-track': { group: 'care', accent: '#0e8f7f' },
  '/travel-pack': { group: 'care', accent: '#1d6fb8' },
  '/location': { group: 'care', accent: '#0e7f96' },

  '/alerts': { group: 'alert', accent: '#d9822b' },
  '/emergency': { group: 'alert', accent: '#cf3f52' },

  '/community-care': { group: 'people', accent: '#0f8a6a' },
  '/care': { group: 'people', accent: '#d64b7f' },
  '/caregiver': { group: 'people', accent: '#9a5cd6' },
  '/guardian-modes': { group: 'people', accent: '#0f8a7c' },
  '/notify-settings': { group: 'people', accent: '#566761' },
  '/elders': { group: 'people', accent: '#0f766e' },
  '/audit': { group: 'people', accent: '#5b6b66' },

  '/model': { group: 'system', accent: '#5b6bd6' },
  '/cloud': { group: 'system', accent: '#1473a8' },
  '/device': { group: 'system', accent: '#0f8a83' }
}

const FALLBACK = { group: 'overview', accent: '#0f766e' }
const PAGE_PATHS = Object.keys(PAGES).sort((a, b) => b.length - a.length)

function clamp(value, min, max) {
  return Math.min(max, Math.max(min, value))
}

function normalizePath(path) {
  if (!path) return '/'
  const clean = String(path).split('?')[0].split('#')[0]
  if (clean.length > 1 && clean.endsWith('/')) return clean.slice(0, -1)
  return clean || '/'
}

/** #rrggbb → { r, g, b }，兼容 #rgb 简写 */
export function hexToRgb(hex) {
  let value = String(hex || '').replace('#', '')
  if (value.length === 3) {
    value = value.split('').map((char) => char + char).join('')
  }
  if (!/^[0-9a-f]{6}$/i.test(value)) return { r: 13, g: 148, b: 136 }
  return {
    r: parseInt(value.slice(0, 2), 16),
    g: parseInt(value.slice(2, 4), 16),
    b: parseInt(value.slice(4, 6), 16)
  }
}

/** 主色 → rgba()，用于浅底、描边与光晕 */
export function rgba(hex, alpha) {
  const { r, g, b } = hexToRgb(hex)
  return `rgba(${r}, ${g}, ${b}, ${alpha})`
}

/** 与指定颜色混合，ratio 为目标色占比 */
export function mix(hex, target, ratio) {
  const a = hexToRgb(hex)
  const b = hexToRgb(target)
  const toHex = (value) => clamp(Math.round(value), 0, 255).toString(16).padStart(2, '0')
  return `#${toHex(a.r + (b.r - a.r) * ratio)}${toHex(a.g + (b.g - a.g) * ratio)}${toHex(a.b + (b.b - a.b) * ratio)}`
}

function rgbToHsl({ r, g, b }) {
  const rn = r / 255
  const gn = g / 255
  const bn = b / 255
  const max = Math.max(rn, gn, bn)
  const min = Math.min(rn, gn, bn)
  const l = (max + min) / 2
  if (max === min) return { h: 0, s: 0, l }
  const d = max - min
  const s = l > 0.5 ? d / (2 - max - min) : d / (max + min)
  let h
  if (max === rn) h = ((gn - bn) / d + (gn < bn ? 6 : 0)) / 6
  else if (max === gn) h = ((bn - rn) / d + 2) / 6
  else h = ((rn - gn) / d + 4) / 6
  return { h, s, l }
}

function hslToHex({ h, s, l }) {
  if (s === 0) {
    const gray = clamp(Math.round(l * 255), 0, 255).toString(16).padStart(2, '0')
    return `#${gray}${gray}${gray}`
  }
  const hue2rgb = (p, q, t) => {
    let next = t
    if (next < 0) next += 1
    if (next > 1) next -= 1
    if (next < 1 / 6) return p + (q - p) * 6 * next
    if (next < 1 / 2) return q
    if (next < 2 / 3) return p + (q - p) * (2 / 3 - next) * 6
    return p
  }
  const q = l < 0.5 ? l * (1 + s) : l + s - l * s
  const p = 2 * l - q
  const toHex = (value) => clamp(Math.round(value * 255), 0, 255).toString(16).padStart(2, '0')
  return `#${toHex(hue2rgb(p, q, h + 1 / 3))}${toHex(hue2rgb(p, q, h))}${toHex(hue2rgb(p, q, h - 1 / 3))}`
}

/** 旋转色相，用来生成背景里第二团柔光，避免单色氛围 */
export function rotateHue(hex, deg) {
  const hsl = rgbToHsl(hexToRgb(hex))
  const h = ((hsl.h + deg / 360) % 1 + 1) % 1
  return hslToHex({ h, s: hsl.s, l: hsl.l })
}

/** WCAG 相对亮度 */
export function luminance(hex) {
  const { r, g, b } = hexToRgb(hex)
  const channel = (value) => {
    const c = value / 255
    return c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4
  }
  return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b)
}

/** 与白色文字的对比度 */
export function contrastOnWhite(hex) {
  return 1.05 / (luminance(hex) + 0.05)
}

/** 浅色主色（如琥珀）直接做按钮底会看不清白字，按对比度逐步加深 */
export function readableOnWhite(hex, target = 4.5) {
  const hsl = rgbToHsl(hexToRgb(hex))
  let current = hex
  for (let i = 0; i < 24 && contrastOnWhite(current) < target; i += 1) {
    hsl.l = Math.max(0.16, hsl.l - 0.03)
    current = hslToHex(hsl)
  }
  return current
}

function matchPath(path) {
  if (PAGES[path]) return PAGES[path]
  const key = PAGE_PATHS.find((item) => path.startsWith(`${item}/`))
  return key ? PAGES[key] : FALLBACK
}

/**
 * 解析当前路由对应的主题
 * @param {string} path 路由 path
 * @returns 主题色与分组纹理
 */
export function resolvePageTheme(path) {
  const normalized = normalizePath(path)
  const page = matchPath(normalized)
  const group = GROUP_META[page.group] || GROUP_META.overview
  const accent = page.accent
  const glowAccent = rotateHue(accent, 42)
  const primary = readableOnWhite(accent)
  return {
    key: normalized,
    group: page.group,
    groupLabel: group.label,
    motif: group.motif,
    accent,
    accentLight: mix(accent, '#ffffff', 0.42),
    accentSoft: rgba(accent, 0.1),
    accentBorder: rgba(accent, 0.28),
    glowA: rgba(accent, 0.13),
    glowB: rgba(glowAccent, 0.1),
    // Element Plus 主色：按钮、标签、开关、分页、聚焦框都跟着页面变
    primary,
    primaryDark: mix(primary, '#000000', 0.16)
  }
}

/** 全部页面主题，供测试与菜单标注使用 */
export function listPageThemes() {
  return PAGE_PATHS.map((path) => ({ path, ...PAGES[path] }))
}

export const PAGE_GROUPS = GROUP_META
