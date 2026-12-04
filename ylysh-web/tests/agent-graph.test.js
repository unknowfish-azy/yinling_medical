// @vitest-environment happy-dom
import { describe, expect, it, vi, beforeEach } from 'vitest'
import { mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'

/**
 * 智能体答复里的在服用药关系图
 * 只测交互与文案，不测 ECharts 内部渲染（图表实例被 mock 掉）。
 */
const charts = []

vi.mock('../src/utils/echarts', () => {
  const init = () => {
    const handlers = {}
    const chart = {
      handlers,
      option: null,
      setOption: vi.fn((option) => {
        chart.option = option
      }),
      on: vi.fn((event, handler) => {
        handlers[event] = handler
      }),
      resize: vi.fn(),
      dispose: vi.fn()
    }
    charts.push(chart)
    return chart
  }
  return { default: { init } }
})

import AgentGraphMini from '../src/components/AgentGraphMini.vue'

const sampleGraph = () => ({
  center: 'elder:current',
  elderName: '王秀兰',
  nodes: [
    { key: 'elder:current', type: 'ELDER', label: '王秀兰', detail: '在服 2 种药物', weight: 34, level: 'normal' },
    {
      key: 'drug:华法林钠片',
      type: 'DRUG',
      label: '华法林钠片',
      detail: 'L1 关键药 · 餐后 · 08:00',
      weight: 18,
      level: 'high',
      hasConflict: true
    },
    {
      key: 'drug:阿司匹林肠溶片',
      type: 'DRUG',
      label: '阿司匹林肠溶片',
      detail: 'L2 需关注 · 餐后 · 12:00',
      weight: 13,
      level: 'high',
      hasConflict: true
    }
  ],
  links: [
    { source: 'elder:current', target: 'drug:华法林钠片', relation: 'TAKES', label: '在服', level: 'normal' },
    { source: 'elder:current', target: 'drug:阿司匹林肠溶片', relation: 'TAKES', label: '在服', level: 'normal' },
    {
      source: 'drug:华法林钠片',
      target: 'drug:阿司匹林肠溶片',
      relation: 'INTERACTS',
      label: '出血风险',
      level: 'high'
    }
  ],
  stats: { drugCount: 2, conflictCount: 1, highCount: 1, criticalCount: 1 }
})

/** 图表在 watch 的 nextTick 里初始化，测试要等一拍才能拿到实例 */
const flush = () => new Promise((resolve) => setTimeout(resolve, 0))

function mountGraph(graph) {
  return mount(AgentGraphMini, {
    props: { graph },
    global: { plugins: [ElementPlus] },
    attachTo: document.body
  })
}

beforeEach(() => {
  charts.length = 0
  document.body.innerHTML = ''
})

describe('在服用药关系图', () => {
  it('渲染统计与说明，冲突数正确', () => {
    const wrapper = mountGraph(sampleGraph())
    const text = wrapper.text()
    expect(text).toContain('在服用药关系')
    expect(text).toContain('2 在服药')
    expect(text).toContain('1 关键药')
    expect(text).toContain('1 组相互作用')
    expect(text).toContain('1 组严重')
    wrapper.unmount()
  })

  it('固定写明「未标红线不等于可以同服」，防止被改成「用药安全」', () => {
    const wrapper = mountGraph(sampleGraph())
    expect(wrapper.text()).toContain('未标红线不代表可以随意同服')
    wrapper.unmount()
  })

  it('切换「只看冲突」后只保留相互作用边，其余边淡出', async () => {
    const wrapper = mountGraph(sampleGraph())
    await flush()
    const chart = charts[0]
    expect(chart).toBeTruthy()
    const chips = wrapper.findAll('button.graph-chip')
    expect(chips.length).toBe(2)

    await chips[1].trigger('click')
    const links = chart.option.series[0].links
    expect(links.length).toBe(1)
    expect(links[0].relation).toBe('INTERACTS')
    expect(links[0].lineStyle.width).toBeGreaterThan(2)
    wrapper.unmount()
  })

  it('点图上的节点会展开这味药的详情与关联关系', async () => {
    const wrapper = mountGraph(sampleGraph())
    await flush()
    const chart = charts[0]
    expect(chart).toBeTruthy()
    expect(typeof chart.handlers.click).toBe('function')

    chart.handlers.click({ dataType: 'node', data: { id: 'drug:华法林钠片' } })
    await wrapper.vm.$nextTick()

    const detail = wrapper.find('.agent-graph-detail')
    expect(detail.exists()).toBe(true)
    expect(detail.text()).toContain('L1 关键药')
    expect(detail.text()).toContain('出血风险')
    wrapper.unmount()
  })

  it('没有图数据时不渲染任何内容', () => {
    const wrapper = mountGraph(null)
    expect(wrapper.find('.agent-graph').exists()).toBe(false)
    wrapper.unmount()
  })
})
