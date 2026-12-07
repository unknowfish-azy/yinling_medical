// @vitest-environment happy-dom
/**
 * 数字健康助手文本路由（utils/nurseText.js）单元测试
 *
 * 回归点：老人说「我没吃药」时，不能再被旧正则 `没有|没吃|忘` 当成疑问句，
 * 而要识别为未服药反馈；带「吗」的问句仍走查询。
 */
import { describe, it, expect } from 'vitest'
import { isMedicationNegation, isMedicationQuestion } from '../src/utils/nurseText'

describe('数字健康助手文本路由 · 未服药反馈', () => {
  it('识别明确的未服药陈述', () => {
    expect(isMedicationNegation('我没吃药')).toBe(true)
    expect(isMedicationNegation('我还没吃药')).toBe(true)
    expect(isMedicationNegation('我今天没吃药')).toBe(true)
    expect(isMedicationNegation('我忘记吃药了')).toBe(true)
    expect(isMedicationNegation('我漏服了')).toBe(true)
    expect(isMedicationNegation('我没有服药')).toBe(true)
  })

  it('覆盖常见口语变体，不只识别「没吃药」', () => {
    expect(isMedicationNegation('我没吃')).toBe(true)
    expect(isMedicationNegation('我还没吃')).toBe(true)
    expect(isMedicationNegation('今天没吃')).toBe(true)
    expect(isMedicationNegation('药没吃')).toBe(true)
    expect(isMedicationNegation('药还没吃')).toBe(true)
    expect(isMedicationNegation('我忘了吃药')).toBe(true)
    expect(isMedicationNegation('我漏了一顿')).toBe(true)
    expect(isMedicationNegation('我没按时吃药')).toBe(true)
    expect(isMedicationNegation('我没有按时吃药')).toBe(true)
    expect(isMedicationNegation('我没服用过')).toBe(true)
  })

  it('带疑问语气的否定句不当作反馈', () => {
    expect(isMedicationNegation('我没吃药吗')).toBe(false)
    expect(isMedicationNegation('我还没吃吗')).toBe(false)
    expect(isMedicationNegation('我漏了一顿吗')).toBe(false)
    expect(isMedicationQuestion('我没吃药吗')).toBe(true)
  })

  it('肯定句、拒绝服药、进食与固定搭配不算未服药反馈', () => {
    expect(isMedicationNegation('我吃药了')).toBe(false)
    expect(isMedicationNegation('我不想吃')).toBe(false)
    expect(isMedicationNegation('我没吃饭')).toBe(false)
    expect(isMedicationNegation('我忘了吃饭')).toBe(false)
    expect(isMedicationNegation('我没吃早饭')).toBe(false)
    expect(isMedicationNegation('我没吃错药')).toBe(false)
    expect(isMedicationNegation('我没服气')).toBe(false)
    expect(isMedicationNegation('')).toBe(false)
  })
})

describe('数字健康助手文本路由 · 服药查询', () => {
  it('识别常见疑问说法', () => {
    expect(isMedicationQuestion('我吃药了吗')).toBe(true)
    expect(isMedicationQuestion('我吃过了吗')).toBe(true)
    expect(isMedicationQuestion('我吃没吃药')).toBe(true)
    expect(isMedicationQuestion('今天有没有吃药')).toBe(true)
    expect(isMedicationQuestion('下一顿什么时候吃？')).toBe(true)
  })

  it('陈述句不算查询', () => {
    expect(isMedicationQuestion('我吃药了')).toBe(false)
    expect(isMedicationQuestion('我没吃药')).toBe(false)
  })
})