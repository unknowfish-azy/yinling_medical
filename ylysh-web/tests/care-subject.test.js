// @vitest-environment happy-dom
/**
 * 前端主体抽象层（stores/careSubject.js、composables/useCareSubject.js）与
 * 请求令牌分流（api/request.js resolveToken）单元测试。
 *
 * 这里守住两条底线：
 *   1. subjectType='elder' 时 subjectId / subjectLabel 与旧 activeElderId 完全一致；
 *   2. 老人端专属接口（含补上的 /api/evidence/）使用老人令牌，其他端分流不变。
 */
import { describe, it, expect, beforeEach } from 'vitest'
import { resolveToken } from '../src/api/request'
import { useCareSubject } from '../src/composables/useCareSubject'
import { useElderStore } from '../src/stores/elder'
import { clearAuth } from '../src/utils/auth'

const tokenSources = {
  admin: () => 'admin-token',
  elder: () => 'elder-token',
  community: () => 'community-token',
  family: () => 'family-token'
}

describe('令牌分流 · resolveToken', () => {
  it('老人端专属接口使用老人令牌，包含补上的 /api/evidence/', () => {
    const elderApis = [
      '/api/voice/confirm-text',
      '/api/avatar/stream',
      '/api/elder/today-plans',
      '/api/evidence/list',
      '/api/record/pending'
    ]
    for (const url of elderApis) {
      expect(resolveToken(url, '/guardian', tokenSources)).toBe('elder-token')
    }
  })

  it('社区接口使用社区令牌', () => {
    expect(resolveToken('/api/community/dashboard', '/', tokenSources)).toBe('community-token')
    expect(resolveToken('/api/community/auth/login', '/community/login', tokenSources)).toBe('community-token')
  })

  it('管理后台与内嵌平台能力使用管理员令牌', () => {
    expect(resolveToken('/api/admin/auth/login', '/admin/login', tokenSources)).toBe('admin-token')
    expect(resolveToken('/api/model/list', '/model', tokenSources)).toBe('admin-token')
    expect(resolveToken('/api/cloud/probe', '/cloud', tokenSources)).toBe('admin-token')
    expect(resolveToken('/api/iot/devices', '/device', tokenSources)).toBe('admin-token')
  })

  it('社区工作台访问模型中心使用社区令牌', () => {
    expect(resolveToken('/api/model/list', '/community/workbench', tokenSources)).toBe('community-token')
  })

  it('其余接口使用家属令牌', () => {
    expect(resolveToken('/api/family/context', '/', tokenSources)).toBe('family-token')
    expect(resolveToken('/api/record/alerts', '/', tokenSources)).toBe('family-token')
    expect(resolveToken('', '/', tokenSources)).toBe('family-token')
  })
})

describe('主体抽象层 · 长者取值等价', () => {
  beforeEach(() => {
    localStorage.clear()
    clearAuth()
    useElderStore().resetElders()
  })

  it('默认类型为 elder，subjectId 与 activeElderId 完全一致', () => {
    const elderStore = useElderStore()
    elderStore.applyElders([
      { id: 1, name: '王秀兰' },
      { id: 2, name: '李建国' }
    ])
    const subject = useCareSubject()

    expect(subject.subjectType.value).toBe('elder')
    expect(subject.subjectId.value).toBe(elderStore.activeElderId.value)
    expect(subject.subjectId.value).toBe(1)
    expect(subject.subjectLabel.value).toBe('王秀兰')
  })

  it('切换老人后主体自动跟随，标签同步更新', () => {
    const elderStore = useElderStore()
    elderStore.applyElders([
      { id: 1, name: '王秀兰' },
      { id: 2, name: '李建国' }
    ])
    const subject = useCareSubject()

    elderStore.setActiveElder(2)

    expect(subject.subjectId.value).toBe(2)
    expect(subject.subjectLabel.value).toBe('李建国')
  })

  it('无绑定老人时保持空值语义，不伪造主体', () => {
    useElderStore().applyElders([])
    const subject = useCareSubject()

    expect(subject.subjectId.value).toBeNull()
    expect(subject.subjectLabel.value).toBe('')
  })
})
