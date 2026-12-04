// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createSpeechQueue, splitSentences } from '../src/composables/useSpeechQueue'

const flush = () => new Promise((resolve) => setTimeout(resolve, 0))

describe('长答复切句', () => {
  it('按句末标点切开，标点留在前一片', () => {
    const parts = splitSentences('王秀兰今天两次药都吃了。晚上那次还没确认。')

    expect(parts).toEqual(['王秀兰今天两次药都吃了。', '晚上那次还没确认。'])
  })

  it('太短的句子并进下一句，不为「好的。」单独跑一次合成', () => {
    expect(splitSentences('好的。我来看看她的用药记录。')).toEqual(['好的。我来看看她的用药记录。'])
  })

  it('去掉 Markdown 与代码块，不让标记被念出来', () => {
    const parts = splitSentences('**结论**：今天都吃了。\n```js\nconst a = 1\n```\n明天继续观察。')

    expect(parts.join('')).not.toContain('const a')
    expect(parts.some((p) => p.includes('结论'))).toBe(true)
  })

  it('超长句再按逗号切，单片不超过上限', () => {
    const long = `她已经连续三天忘记${'吃晚上的药，'.repeat(24)}需要家属提醒。`
    const parts = splitSentences(long)

    expect(parts.length).toBeGreaterThan(1)
    for (const part of parts) expect(part.length).toBeLessThanOrEqual(90)
  })

  it('首句过长时先在第一个逗号处断开，让第一段更短、更早出声', () => {
    const parts = splitSentences('她已经连续三天忘记吃晚上的药，家属最好在晚饭后提醒一次，并把药盒放在餐桌旁。')

    expect(parts[0]).toBe('她已经连续三天忘记吃晚上的药，')
    expect(parts[0].length).toBeLessThanOrEqual(24)
    expect(parts.slice(1).join('')).toContain('家属最好在晚饭后提醒一次')
  })

  it('首句本来就短就不拆，避免为「好的，」单跑一次合成', () => {
    expect(splitSentences('好的，我看看用药记录。')).toEqual(['好的，我看看用药记录。'])
  })

  it('空内容或纯空白返回空数组', () => {
    expect(splitSentences('')).toEqual([])
    expect(splitSentences('   \n ')).toEqual([])
    expect(splitSentences(null)).toEqual([])
  })
})

describe('分句流水播报', () => {
  let calls = []
  let sentencesHeard = []

  class FakeAudio {
    static playing = null

    constructor(src) {
      this.src = src
      this.paused = true
      this.onended = null
    }

    play() {
      this.paused = false
      FakeAudio.playing = this
      return Promise.resolve()
    }

    pause() {
      this.paused = true
    }
  }

  const makeSynth = (impl) => (text) => {
    calls.push(text)
    return impl ? impl(text) : Promise.resolve({ audioBase64: 'AAA', mime: 'audio/mpeg' })
  }

  beforeEach(() => {
    calls = []
    sentencesHeard = []
    FakeAudio.playing = null
    vi.stubGlobal('Audio', FakeAudio)
  })

  afterEach(() => {
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('播第一句时就把第二句送去合成，句子之间不留空档', async () => {
    const queue = createSpeechQueue({
      synthesize: makeSynth(),
      onSentence: (text) => sentencesHeard.push(text)
    })

    const done = queue.enqueue('王秀兰今天两次药都吃了。晚上那次还没确认。')
    await flush()

    // 第一句还在播，第二句已经在合成队列里
    expect(calls).toEqual(['王秀兰今天两次药都吃了。', '晚上那次还没确认。'])
    expect(sentencesHeard).toEqual(['王秀兰今天两次药都吃了。'])

    FakeAudio.playing.onended?.()
    await flush()
    FakeAudio.playing.onended?.()
    await flush()
    await done

    expect(sentencesHeard).toEqual(['王秀兰今天两次药都吃了。', '晚上那次还没确认。'])
  })

  it('打断后不再播下一句，正在播的音频被暂停', async () => {
    const queue = createSpeechQueue({ synthesize: makeSynth(), onSentence: (t) => sentencesHeard.push(t) })

    const done = queue.enqueue('第一句话在这里。第二句话也在这里。第三句话还在这里。')
    await flush()
    const playing = FakeAudio.playing
    queue.stop()
    playing.onended?.()
    await flush()
    await done

    expect(playing.paused).toBe(true)
    expect(sentencesHeard).toEqual(['第一句话在这里。'])
  })

  it('首句就拿不到音频时返回 false，交给调用方整体降级', async () => {
    const queue = createSpeechQueue({ synthesize: makeSynth(() => Promise.resolve({ fallback: true })) })

    await expect(queue.enqueue('今天都吃了。明天继续。')).resolves.toBe(false)
    expect(sentencesHeard).toEqual([])
  })

  it('浏览器拦下自动播放时也返回 false，别让调用方以为已经播过', async () => {
    // 拦自动播放走的是 play() 的 Promise rejection，不触发 onerror：
    // 早先这里被当成「播完了」，结果是一句声音都没有、也不降级
    class BlockedAudio {
      constructor(src) {
        this.src = src
        this.paused = true
      }

      play() {
        return Promise.reject(new Error('NotAllowedError'))
      }

      pause() {
        this.paused = true
      }
    }
    vi.stubGlobal('Audio', BlockedAudio)

    const queue = createSpeechQueue({ synthesize: makeSynth() })

    await expect(queue.enqueue('今天都吃了。明天继续。')).resolves.toBe(false)
  })

  it('中间一句合成失败就跳过，不拖死后面的句子', async () => {
    let n = 0
    const queue = createSpeechQueue({
      synthesize: makeSynth(() => {
        n += 1
        return n === 2 ? Promise.reject(new Error('tts down')) : Promise.resolve({ audioBase64: 'AAA' })
      }),
      onSentence: (t) => sentencesHeard.push(t)
    })

    const done = queue.enqueue('第一句会成功吧。第二句会失败。第三句应该还能播出去。')
    await flush()
    FakeAudio.playing?.onended?.()
    await flush()
    FakeAudio.playing?.onended?.()
    await flush()
    await done

    expect(sentencesHeard).toEqual(['第一句会成功吧。', '第三句应该还能播出去。'])
  })
})
