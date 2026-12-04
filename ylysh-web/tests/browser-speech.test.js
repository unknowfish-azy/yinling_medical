import { afterEach, describe, expect, it, vi } from 'vitest'
import { playBrowserSpeech } from '../src/utils/browserSpeech'

const flush = () => new Promise((resolve) => setTimeout(resolve, 5))

let spoken = []

function installSynth() {
  spoken = []
  vi.stubGlobal('speechSynthesis', {
    speak: (utterance) => spoken.push(utterance)
  })
}

const build = (text) => ({ text })

describe('浏览器朗读按句串联', () => {
  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('一句播完才接下一句，句与句之间留换气', async () => {
    installSynth()
    const heard = []
    const done = vi.fn()

    playBrowserSpeech(['第一句话。', '第二句话。'], {
      build,
      gap: 5,
      onStart: (text) => heard.push(text),
      onAllDone: done
    })

    expect(spoken.length).toBe(1)
    spoken[0].onstart?.()
    expect(heard).toEqual(['第一句话。'])

    spoken[0].onend?.()
    await flush()
    expect(spoken.length).toBe(2)
    spoken[1].onstart?.()
    spoken[1].onend?.()
    await flush()

    expect(heard).toEqual(['第一句话。', '第二句话。'])
    expect(done).toHaveBeenCalledTimes(1)
  })

  it('某一句被浏览器拒绝时跳过它，不把整段卡死', async () => {
    installSynth()
    const done = vi.fn()

    playBrowserSpeech(['一。', '二。', '三。'], { build, gap: 5, onAllDone: done })

    spoken[0].onerror?.()
    expect(spoken.length).toBe(2)
    spoken[1].onend?.()
    await flush()
    spoken[2].onend?.()
    await flush()

    expect(done).toHaveBeenCalledTimes(1)
  })

  it('打断后不再播下一句，也不触发完成回调', async () => {
    installSynth()
    const done = vi.fn()

    const chain = playBrowserSpeech(['第一句。', '第二句。'], { build, gap: 5, onAllDone: done })
    chain.stop()
    spoken[0].onend?.()
    await flush()

    expect(spoken.length).toBe(1)
    expect(done).not.toHaveBeenCalled()
  })

  it('空内容直接完成，不抛错', () => {
    installSynth()
    const done = vi.fn()

    playBrowserSpeech([], { build, onAllDone: done })

    expect(spoken.length).toBe(0)
    expect(done).toHaveBeenCalledTimes(1)
  })
})
