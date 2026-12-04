// @vitest-environment happy-dom
/**
 * 答题进度暂存的边界：
 * 能恢复的必须是完整进度；过期、损坏、版本不符的存档一律当作没有，
 * 否则恢复出来是一页点不动的空题，比从头开始更糟。
 */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { clearQuizSession, loadQuizSession, saveQuizSession } from '../src/utils/quizSession'

const session = {
  mode: 'practice',
  size: 2,
  dimension: 'SPECIAL',
  questions: [
    { key: 'TIMING:阿司匹林', options: ['餐前', '餐后'], question: '服用时机？' },
    { key: 'SPECIAL:华法林', options: ['高龄老人', '无特殊限制'], question: '哪类人群慎用？' }
  ],
  answers: { 'TIMING:阿司匹林': '餐后' },
  feedback: { 'TIMING:阿司匹林': { correct: true, answer: '餐后' } },
  index: 1,
  startedAt: 1_700_000_000_000,
  excludeKeys: ['CATEGORY:二甲双胍']
}

describe('quizSession', () => {
  beforeEach(() => {
    localStorage.clear()
    vi.useRealTimers()
  })

  it('保存后能原样恢复', () => {
    expect(saveQuizSession(session)).toBe(true)
    const restored = loadQuizSession()
    expect(restored.mode).toBe('practice')
    expect(restored.questions).toHaveLength(2)
    expect(restored.answers['TIMING:阿司匹林']).toBe('餐后')
    expect(restored.index).toBe(1)
    expect(restored.excludeKeys).toEqual(['CATEGORY:二甲双胍'])
  })

  it('超过 24 小时的进度不再恢复', () => {
    saveQuizSession(session)
    const later = Date.now() + 25 * 60 * 60 * 1000
    expect(loadQuizSession(later)).toBeNull()
  })

  it('损坏的 JSON 静默返回 null', () => {
    localStorage.setItem('ylysh.kg.quiz.session', '{not-json')
    expect(loadQuizSession()).toBeNull()
  })

  it('版本不符或题目结构不完整时不恢复', () => {
    saveQuizSession({ ...session, version: 99 })
    expect(loadQuizSession()).toBeNull()

    localStorage.clear()
    saveQuizSession({ ...session, questions: [{ key: 'TIMING:阿司匹林' }] })
    expect(loadQuizSession()).toBeNull()
  })

  it('页码越界时不恢复，避免落到不存在的题上', () => {
    saveQuizSession({ ...session, index: 9 })
    expect(loadQuizSession()).toBeNull()
  })

  it('清空后读不到存档', () => {
    saveQuizSession(session)
    clearQuizSession()
    expect(loadQuizSession()).toBeNull()
  })
})
