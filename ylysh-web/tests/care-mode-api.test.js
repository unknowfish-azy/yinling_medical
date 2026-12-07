// @vitest-environment happy-dom
/**
 * 守护模式服务端读取通道（api/careMode.js）单元测试
 *
 * 后端尚未提供 /api/care-mode，这里验证：
 *   1. 服务端可用时读取优先服务端；
 *   2. 服务端 404 / 网络异常 / 非法值时逐字节回落 localStorage；
 *   3. 保存始终先落本地，服务端同步失败不影响结果。
 */
import { describe, it, expect, beforeEach, vi } from 'vitest'

const requestMock = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn()
}))

vi.mock('../src/api/request', () => ({
  default: requestMock
}))

const { fetchCareMode, loadCareMode, persistCareMode } = await import('../src/api/careMode')

describe('守护模式 · 服务端读取通道', () => {
  beforeEach(() => {
    localStorage.clear()
    requestMock.get.mockReset()
    requestMock.post.mockReset()
  })

  it('服务端可用时优先返回服务端模式', async () => {
    localStorage.setItem('guardian-care-mode:1', 'support')
    requestMock.get.mockResolvedValue({ data: { code: 0, data: { modeKey: 'child' } } })

    expect(await loadCareMode(1)).toBe('child')
    expect(await fetchCareMode(1)).toBe('child')
  })

  it('服务端 404 时回落本地配置', async () => {
    localStorage.setItem('guardian-care-mode:1', 'youth')
    requestMock.get.mockRejectedValue({ response: { status: 404 } })

    expect(await loadCareMode(1)).toBe('youth')
  })

  it('网络异常时回落本地配置', async () => {
    localStorage.setItem('guardian-care-mode:1', 'support')
    requestMock.get.mockRejectedValue(new Error('network down'))

    expect(await loadCareMode(1)).toBe('support')
  })

  it('服务端返回非法模式时回落本地配置', async () => {
    localStorage.setItem('guardian-care-mode:1', 'child')
    requestMock.get.mockResolvedValue({ data: { code: 0, data: { modeKey: '坏数据' } } })

    expect(await loadCareMode(1)).toBe('child')
  })

  it('无本地配置且服务端不可用时回落长者守护', async () => {
    requestMock.get.mockRejectedValue({ response: { status: 404 } })

    expect(await loadCareMode(9)).toBe('elder')
  })

  it('保存先落本地，再尽力同步服务端', async () => {
    requestMock.post.mockResolvedValue({ data: { code: 0 } })

    await expect(persistCareMode(1, 'child')).resolves.toBe('child')
    expect(localStorage.getItem('guardian-care-mode:1')).toBe('child')
    expect(requestMock.post).toHaveBeenCalledWith(
      '/api/care-mode',
      { subjectId: 1, modeKey: 'child' },
      { silentError: true }
    )
  })

  it('服务端保存失败时本地结果不受影响', async () => {
    requestMock.post.mockRejectedValue({ response: { status: 404 } })

    await expect(persistCareMode(2, 'youth')).resolves.toBe('youth')
    expect(localStorage.getItem('guardian-care-mode:2')).toBe('youth')
  })
})
