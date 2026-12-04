import { describe, expect, it, vi } from 'vitest'
import { dispatchSseEvent, parseSseChunk } from '../src/utils/sse'

describe('parseSseChunk', () => {
  it('解析事件名与 JSON 数据', () => {
    expect(parseSseChunk('event: delta\ndata: {"text":"你好"}')).toEqual({
      event: 'delta',
      data: { text: '你好' }
    })
  })

  it('多行 data 拼接后再解析', () => {
    const parsed = parseSseChunk('event: meta\ndata: {"sessionId":"s1",\ndata: "provider":"大模型"}')
    expect(parsed).toEqual({ event: 'meta', data: { sessionId: 's1', provider: '大模型' } })
  })

  it('没有 data 行时返回 null', () => {
    expect(parseSseChunk('event: ping')).toBeNull()
    expect(parseSseChunk('')).toBeNull()
  })

  it('非法 JSON 回落为空对象，不抛错', () => {
    expect(parseSseChunk('event: delta\ndata: not-json')).toEqual({ event: 'delta', data: {} })
  })

  it('缺省事件名为 message', () => {
    expect(parseSseChunk('data: {"text":"hi"}')?.event).toBe('message')
  })
})

describe('dispatchSseEvent', () => {
  it('按事件类型分发到对应回调', () => {
    const handlers = {
      onDelta: vi.fn(),
      onMeta: vi.fn(),
      onStep: vi.fn(),
      onDone: vi.fn(),
      onReset: vi.fn()
    }
    dispatchSseEvent({ event: 'meta', data: { sessionId: 's1' } }, handlers)
    dispatchSseEvent({ event: 'delta', data: { text: '你' } }, handlers)
    dispatchSseEvent({ event: 'step', data: { title: '查询用药记录' } }, handlers)
    dispatchSseEvent({ event: 'reset' }, handlers)
    dispatchSseEvent({ event: 'done', data: { reply: '好了' } }, handlers)

    expect(handlers.onMeta).toHaveBeenCalledWith({ sessionId: 's1' })
    expect(handlers.onDelta).toHaveBeenCalledWith('你')
    expect(handlers.onStep).toHaveBeenCalledWith({ title: '查询用药记录' })
    expect(handlers.onReset).toHaveBeenCalledTimes(1)
    expect(handlers.onDone).toHaveBeenCalledWith({ reply: '好了' })
  })

  it('delta 缺少 text 时回落为空字符串', () => {
    const onDelta = vi.fn()
    dispatchSseEvent({ event: 'delta', data: {} }, { onDelta })
    expect(onDelta).toHaveBeenCalledWith('')
  })

  it('error 事件抛出带 friendlyMessage 的异常', () => {
    let caught = null
    try {
      dispatchSseEvent({ event: 'error', data: { message: '今日调用次数已用完' } }, {})
    } catch (error) {
      caught = error
    }
    expect(caught?.message).toBe('今日调用次数已用完')
    expect(caught?.friendlyMessage).toBe('今日调用次数已用完')
  })

  it('未知事件与空回调安全忽略', () => {
    expect(() => dispatchSseEvent({ event: 'unknown', data: {} })).not.toThrow()
    expect(() => dispatchSseEvent({ event: 'delta', data: { text: 'x' } })).not.toThrow()
  })
})
