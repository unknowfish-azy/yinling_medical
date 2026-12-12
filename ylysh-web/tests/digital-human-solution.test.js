// @vitest-environment happy-dom
/**
 * 数字人两套方案（A：AI 生成 / B：Blender 渲染）的切换能力测试
 *
 * 盯住四条底线：
 *   1. 两套方案指向各自的发布目录，舞台用 1024 缩略图、母版仍是 4K PNG；
 *   2. 选择写进 localStorage，刷新与换页面都不丢，非法值回落默认方案；
 *   3. 切换控件可被键盘操作、aria-pressed 与选中态一致；
 *   4. 图片加载失败时立刻回退到 SVG 形象，舞台不留空白。
 */
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount } from '@vue/test-utils'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import {
  DEFAULT_SOLUTION,
  SOLUTIONS,
  STORAGE_KEY,
  useDigitalHuman
} from '../src/composables/useDigitalHuman'
import DigitalHumanSwitcher from '../src/components/DigitalHumanSwitcher.vue'
import DigitalHumanFigure from '../src/components/DigitalHumanFigure.vue'
import LuxoAvatar from '../src/components/LuxoAvatar.vue'

const { selected, setSolution, resetSolution, imageSrc, imageSrcSet, masterSrc, current } =
  useDigitalHuman()

beforeEach(() => {
  localStorage.clear()
  resetSolution()
})

describe('数字人方案清单', () => {
  it('两套方案的目录、缩略图与 4K 母版地址互不冲突', () => {
    expect(SOLUTIONS.map((item) => item.id)).toEqual(['a', 'b'])

    setSolution('a')
    expect(imageSrc.value).toBe('/digital-human/solution-a/display_1024.png')
    expect(masterSrc.value).toBe('/digital-human/solution-a/frame_0001.png')

    setSolution('b')
    expect(imageSrc.value).toBe('/digital-human/solution-b/display_1024.png')
    expect(masterSrc.value).toBe('/digital-human/solution-b/frame_0001.png')
  })

  it('默认用方案 A，切换后写入 localStorage，非法值不改状态', () => {
    expect(selected.value).toBe(DEFAULT_SOLUTION)

    setSolution('b')
    expect(selected.value).toBe('b')
    expect(current.value.label).toBe('Blender 渲染')
    expect(localStorage.getItem(STORAGE_KEY)).toBe('b')

    setSolution('not-exist')
    expect(selected.value).toBe('b')
  })
})

describe('方案切换控件', () => {
  it('渲染两个方案按钮，选中态与 aria-pressed 一致', async () => {
    const wrapper = mount(DigitalHumanSwitcher)
    const buttons = wrapper.findAll('button')

    expect(buttons).toHaveLength(2)
    expect(buttons[0].attributes('aria-pressed')).toBe('true')
    expect(buttons[1].attributes('aria-pressed')).toBe('false')

    await buttons[1].trigger('click')
    expect(buttons[1].attributes('aria-pressed')).toBe('true')
    expect(buttons[0].attributes('aria-pressed')).toBe('false')
    expect(localStorage.getItem(STORAGE_KEY)).toBe('b')
  })
})

describe('形象组件', () => {
  it('默认展示方案 A 的成品图，同时保留 SVG 形象做表情联动', () => {
    const wrapper = mount(DigitalHumanFigure, { props: { expression: 'smile', status: 'listening' } })

    const img = wrapper.find('img.dh-figure-img')
    expect(img.exists()).toBe(true)
    expect(img.attributes('src')).toBe('/digital-human/solution-a/display_1024.png')
    expect(wrapper.classes()).toContain('is-image')
    expect(wrapper.findComponent(LuxoAvatar).props('expression')).toBe('smile')
  })

  it('图片加载失败时回退到 SVG，不出现空白舞台', async () => {
    const wrapper = mount(DigitalHumanFigure)

    await wrapper.find('img.dh-figure-img').trigger('error')
    expect(wrapper.find('img.dh-figure-img').exists()).toBe(false)
    expect(wrapper.classes()).not.toContain('is-image')
    expect(wrapper.findComponent(LuxoAvatar).exists()).toBe(true)
  })
})

describe('4K 素材与高分屏适配', () => {
  it('1024 / 2048 双档 srcset，母版仍是 4K PNG', () => {
    setSolution('a')
    expect(imageSrcSet.value).toBe(
      '/digital-human/solution-a/display_1024.png 1024w, /digital-human/solution-a/display_2048.png 2048w'
    )
    expect(masterSrc.value).toBe('/digital-human/solution-a/frame_0001.png')

    setSolution('b')
    expect(imageSrcSet.value).toContain('/digital-human/solution-b/display_2048.png 2048w')
  })

  it('图片标签带 srcset / sizes 与固有尺寸，避免布局跳动', () => {
    const wrapper = mount(DigitalHumanFigure)
    const img = wrapper.find('img.dh-figure-img')

    expect(img.attributes('srcset')).toContain('display_2048.png 2048w')
    expect(img.attributes('sizes')).toBeTruthy()
    expect(img.attributes('width')).toBe('1024')
    expect(img.attributes('height')).toBe('1024')
    expect(img.attributes('decoding')).toBe('async')
  })

  it('发布目录里 1024 / 2048 两档都是 RGBA 且透明通道保留', () => {
    for (const name of ['display_1024.png', 'display_2048.png']) {
      const buffer = readFileSync(
        resolve(process.cwd(), 'public/digital-human/solution-a', name)
      )
      // PNG IHDR：宽高在 16~24 字节，颜色类型 6 表示 RGBA
      expect(buffer.readUInt32BE(16), name).toBeGreaterThanOrEqual(1024)
      expect(buffer.readUInt32BE(20), name).toBeGreaterThanOrEqual(1024)
      expect(buffer[25], name).toBe(6)
    }
  })
})