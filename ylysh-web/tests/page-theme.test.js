/**
 * 页面主题解析测试
 *
 * 外壳靠这层给每个功能页注入主色与背景纹理，解析错会导致整站串色，
 * 所以锁住：精确匹配、嵌套路径前缀匹配、未知路由兜底、派生色格式。
 */
import { describe, it, expect } from 'vitest'
import {
  PAGE_GROUPS,
  contrastOnWhite,
  hexToRgb,
  listPageThemes,
  mix,
  readableOnWhite,
  resolvePageTheme,
  rgba,
  rotateHue
} from '../src/utils/pageTheme'

const HEX = /^#[0-9a-f]{6}$/i
const RGBA = /^rgba\(\d{1,3}, \d{1,3}, \d{1,3}, 0?\.\d+\)$/

describe('页面主题解析', () => {
  it('按路由返回独立主色与分组纹理', () => {
    const weekly = resolvePageTheme('/weekly')
    expect(weekly.key).toBe('/weekly')
    expect(weekly.group).toBe('overview')
    expect(weekly.groupLabel).toBe('概览')
    expect(weekly.motif).toBe('aurora')
    expect(weekly.accent).toBe('#5b6bd6')

    const emergency = resolvePageTheme('/emergency')
    expect(emergency.group).toBe('alert')
    expect(emergency.motif).toBe('rings')
    expect(emergency.accent).toBe('#cf3f52')
  })

  it('嵌套路径按最长前缀匹配，不会掉回默认主题', () => {
    expect(resolvePageTheme('/kg/library').group).toBe('knowledge')
    expect(resolvePageTheme('/kg/library').motif).toBe('grid')
    expect(resolvePageTheme('/kg/unknown-child').group).toBe('knowledge')
    expect(resolvePageTheme('/plan/safety').accent).toBe('#d06a2c')
  })

  it('忽略查询串与结尾斜杠', () => {
    expect(resolvePageTheme('/records?status=7').key).toBe('/records')
    expect(resolvePageTheme('/care/').key).toBe('/care')
    expect(resolvePageTheme('/care/').group).toBe('people')
  })

  it('未知路由兜底到概览主题，不会返回空值', () => {
    const theme = resolvePageTheme('/not-exist')
    expect(theme.group).toBe('overview')
    expect(theme.accent).toBe('#0f766e')
    expect(theme.groupLabel).toBeTruthy()
  })

  it('派生色格式合法，CSS 变量可直接使用', () => {
    listPageThemes().forEach(({ path }) => {
      const theme = resolvePageTheme(path)
      expect(theme.accent).toMatch(HEX)
      expect(theme.accentLight).toMatch(HEX)
      expect(theme.accentSoft).toMatch(RGBA)
      expect(theme.accentBorder).toMatch(RGBA)
      expect(theme.glowA).toMatch(RGBA)
      expect(theme.glowB).toMatch(RGBA)
      expect(theme.primary).toMatch(HEX)
      expect(theme.primaryDark).toMatch(HEX)
      expect(PAGE_GROUPS[theme.group]).toBeTruthy()
    })
  })

  it('主色做按钮底色时白字对比度达标，浅色自动加深', () => {
    listPageThemes().forEach(({ path }) => {
      const theme = resolvePageTheme(path)
      expect(contrastOnWhite(theme.primary)).toBeGreaterThanOrEqual(4.4)
    })
    // 琥珀直接做底色对比不足，必须被压深
    expect(readableOnWhite('#f59e0b')).not.toBe('#f59e0b')
    expect(contrastOnWhite(readableOnWhite('#f59e0b'))).toBeGreaterThanOrEqual(4.4)
    // 本来就够深的颜色保持原样
    expect(readableOnWhite('#1e3a8a')).toBe('#1e3a8a')
  })

  it('页面主题表路径唯一且分组均已登记', () => {
    const paths = listPageThemes().map((item) => item.path)
    expect(new Set(paths).size).toBe(paths.length)
    listPageThemes().forEach((item) => {
      expect(item.path.startsWith('/')).toBe(true)
      expect(PAGE_GROUPS[item.group]).toBeTruthy()
    })
  })

  it('颜色工具输出稳定', () => {
    expect(hexToRgb('#0d9488')).toEqual({ r: 13, g: 148, b: 136 })
    expect(hexToRgb('#fff')).toEqual({ r: 255, g: 255, b: 255 })
    expect(hexToRgb('zzz')).toEqual({ r: 13, g: 148, b: 136 })
    expect(rgba('#0d9488', 0.1)).toBe('rgba(13, 148, 136, 0.1)')
    expect(mix('#000000', '#ffffff', 0.5)).toBe('#808080')
    expect(rotateHue('#0d9488', 42)).toMatch(HEX)
  })
})
