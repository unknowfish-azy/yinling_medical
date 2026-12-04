// @vitest-environment happy-dom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, nextTick } from 'vue'
import { mount } from '@vue/test-utils'
import { extractAfterWake, trimWakeWord } from '../src/utils/wakeWord'
import { useSpeech } from '../src/composables/useSpeech'

describe('唤醒词截断', () => {
  it('砍掉句首的语气词和唤醒词，只留问题', () => {
    expect(extractAfterWake('嗯，小铃，我妈妈今天吃药了吗').rest).toBe('我妈妈今天吃药了吗')
    expect(extractAfterWake('你好小铃 帮我看看昨晚的漏服').rest).toBe('帮我看看昨晚的漏服')
    expect(extractAfterWake('小铃：今天还有几次药？').rest).toBe('今天还有几次药？')
  })

  it('识别成同音字也算喊到了', () => {
    for (const word of ['小玲', '小灵', '银铃', '小银', '药守']) {
      expect(extractAfterWake(`${word}我妈妈今天吃药了吗`).hit).toBe(true)
    }
  })

  it('句中出现的「小铃」是内容，不许砍', () => {
    const result = extractAfterWake('我今天问小铃的事了')

    expect(result.hit).toBe(false)
    expect(result.rest).toBe('我今天问小铃的事了')
  })

  it('只喊名字时 wakeOnly 为真、rest 为空，调用方不能当问题提交', () => {
    expect(extractAfterWake('小铃')).toEqual({ hit: true, wake: '小铃', rest: '', wakeOnly: true })
    expect(extractAfterWake('  小铃？ ').wakeOnly).toBe(true)
    expect(trimWakeWord('小铃，')).toBe('')
  })

  it('没有唤醒词或空输入时原样返回', () => {
    expect(extractAfterWake('今天几点吃药')).toEqual({
      hit: false,
      wake: '',
      rest: '今天几点吃药',
      wakeOnly: false
    })
    expect(extractAfterWake('')).toEqual({ hit: false, wake: '', rest: '', wakeOnly: false })
    expect(extractAfterWake(null).hit).toBe(false)
  })
})

describe('语音识别接线：唤醒词后内容才进输入框', () => {
  const installRecognition = (transcript) => {
    class FakeRecognition {
      start() {
        const result = [{ transcript }]
        result.isFinal = true
        this.onresult?.({ resultIndex: 0, results: [result] })
      }

      abort() {}
    }
    window.SpeechRecognition = FakeRecognition
    return () => {
      delete window.SpeechRecognition
    }
  }

  afterEach(() => {
    delete window.SpeechRecognition
    vi.restoreAllMocks()
  })

  it('带唤醒词说话时，回调拿到的是截断后的句子', async () => {
    installRecognition('嗯，小铃，她今天吃药了吗')
    const onResult = vi.fn()
    const Comp = mount(defineComponent({
      setup() {
        const { startVoiceInput } = useSpeech({ onResult })
        startVoiceInput()
        return () => h('i')
      }
    }))

    await nextTick()
    expect(onResult).toHaveBeenCalledWith('她今天吃药了吗', true)
    Comp.unmount()
  })

  it('只喊名字时走 onWake，不提交空问题', async () => {
    installRecognition('小铃')
    const onResult = vi.fn()
    const onWake = vi.fn()
    const Comp = mount(defineComponent({
      setup() {
        const { startVoiceInput } = useSpeech({ onResult, onWake })
        startVoiceInput()
        return () => h('i')
      }
    }))

    await nextTick()
    expect(onWake).toHaveBeenCalledWith('小铃')
    expect(onResult).not.toHaveBeenCalled()
    Comp.unmount()
  })

  it('一句话分两次吐出来时，前半句不会被后半句顶掉', async () => {
    // 识别器常见行为：先给未定稿的半句，再给整句定稿
    class FakeRecognition {
      start() {
        const interim = [{ transcript: '小铃，她今天' }]
        interim.isFinal = false
        this.onresult?.({ resultIndex: 0, results: [interim] })

        const final = [{ transcript: '小铃，她今天吃药了吗' }]
        final.isFinal = true
        this.onresult?.({ resultIndex: 0, results: [final] })
      }

      abort() {}
    }
    window.SpeechRecognition = FakeRecognition
    const onResult = vi.fn()
    const Comp = mount(defineComponent({
      setup() {
        const { startVoiceInput } = useSpeech({ onResult })
        startVoiceInput()
        return () => h('i')
      }
    }))

    await nextTick()
    expect(onResult).toHaveBeenLastCalledWith('她今天吃药了吗', true)
    Comp.unmount()
  })
})
