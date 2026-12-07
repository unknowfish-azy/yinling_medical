// @vitest-environment happy-dom
/**
 * 路由 meta 演进（router/index.js）单元测试
 *
 * 主体化改造后：
 *   1. 老人端页面同时声明 requiresSubject 与 requiresElder，语义一致；
 *   2. 守卫统一读取 ROLE 枚举，不再依赖散落的 'elder' 字符串。
 */
import { describe, it, expect } from 'vitest'

const router = (await import('../src/router')).default
const { ROLE } = await import('../src/router')

describe('路由 meta · 主体化', () => {
  it('定义统一的端角色枚举', () => {
    expect(ROLE).toMatchObject({
      ADMIN: 'admin',
      COMMUNITY: 'community',
      FAMILY: 'family',
      ELDER: 'elder'
    })
  })

  it('老人端页面同时保留 requiresElder 兼容值与 requiresSubject 主体值', () => {
    const elderRoutes = router
      .getRoutes()
      .filter((route) => route.meta?.requiresElder || route.meta?.requiresSubject)

    expect(elderRoutes.map((route) => route.path)).toEqual(['/guardian', '/elderly'])
    for (const route of elderRoutes) {
      expect(route.meta.requiresElder).toBe(true)
      expect(route.meta.requiresSubject).toBe(ROLE.ELDER)
    }
  })

  it('没有把普通家属端页面误标成主体页面', () => {
    const home = router.getRoutes().find((route) => route.path === '/family/dashboard')
    expect(home?.meta?.requiresElder).toBeFalsy()
    expect(home?.meta?.requiresSubject).toBeUndefined()
  })
})
