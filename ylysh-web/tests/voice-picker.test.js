import { describe, expect, it } from 'vitest'
import { pickBestVoice, scoreVoice, sortVoices } from '../src/utils/voicePicker'

const voice = (name, lang = 'zh-CN', extra = {}) => ({
  name,
  lang,
  voiceURI: name,
  localService: true,
  ...extra
})

describe('朗读音色：优先挑像真人的', () => {
  it('Natural / Neural 在线音色排在本机 SAPI 音色之前', () => {
    const sapi = voice('Microsoft Huihui - Chinese (Simplified, PRC)')
    const google = voice('Google 普通话（中国大陆）', 'zh-CN', { localService: false })
    const natural = voice('Microsoft Xiaoxiao Online (Natural) - Chinese (Mainland)')

    expect(pickBestVoice([sapi, google, natural]).name).toContain('Natural')
    expect(pickBestVoice([sapi, google]).name).toContain('Google')
    expect(scoreVoice(natural)).toBeGreaterThan(scoreVoice(sapi))
  })

  it('用户手选的音色优先，哪怕它不是最自然的', () => {
    const sapi = voice('Microsoft Huihui')
    const natural = voice('Microsoft Xiaoxiao Online (Natural)')

    expect(pickBestVoice([sapi, natural], { preferredURI: sapi.voiceURI }).name).toBe('Microsoft Huihui')
  })

  it('方言模式先保口音，再谈自然度', () => {
    const yue = voice('Sinji', 'zh-HK')
    const natural = voice('Microsoft Xiaoxiao Online (Natural)', 'zh-CN')
    const picked = pickBestVoice([natural, yue], {
      lang: 'zh-HK',
      match: /yue|zh-HK|粤|cantonese|香港/i
    })

    expect(picked.name).toBe('Sinji')
  })

  it('普通话场景把港台音色往后放，但取不到别的仍能兜底', () => {
    const tw = voice('Microsoft Yating', 'zh-TW')
    const cn = voice('Microsoft Yunxi', 'zh-CN')
    expect(pickBestVoice([tw, cn]).name).toBe('Microsoft Yunxi')
    expect(pickBestVoice([tw]).name).toBe('Microsoft Yating')
  })

  it('没有中文音色或列表为空时不抛错', () => {
    expect(pickBestVoice([])).toBeNull()
    expect(pickBestVoice([voice('Alex', 'en-US')]).name).toBe('Alex')
  })

  it('设置列表按自然度排序，好音色排在前面', () => {
    const sorted = sortVoices([
      voice('Microsoft Huihui'),
      voice('Microsoft Xiaoxiao Online (Natural)'),
      voice('Google 普通话（中国大陆）', 'zh-CN', { localService: false })
    ])
    expect(sorted[0].name).toContain('Natural')
    expect(sorted[sorted.length - 1].name).toBe('Microsoft Huihui')
  })
})
