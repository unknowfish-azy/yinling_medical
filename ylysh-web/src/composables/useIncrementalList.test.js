import { describe, expect, it } from 'vitest'
import { ref } from 'vue'
import { useIncrementalList } from './useIncrementalList'

function source(size) {
  return ref(Array.from({ length: size }, (_, index) => ({ key: `q-${index}` })))
}

describe('useIncrementalList', () => {
  it('首屏只渲染一页，滚动加载按页追加直到全部加载', () => {
    const list = useIncrementalList(source(20), 8)

    expect(list.visibleItems.value).toHaveLength(8)
    expect(list.hasMore.value).toBe(true)

    expect(list.loadMore()).toBe(true)
    expect(list.visibleItems.value).toHaveLength(16)
    expect(list.hasMore.value).toBe(true)

    expect(list.loadMore()).toBe(true)
    expect(list.visibleItems.value).toHaveLength(20)
    expect(list.hasMore.value).toBe(false)

    expect(list.loadMore()).toBe(false)
    expect(list.visibleItems.value).toHaveLength(20)
  })

  it('数据少于一页时直接全部展示，不显示加载更多', () => {
    const list = useIncrementalList(source(3), 8)
    expect(list.visibleItems.value).toHaveLength(3)
    expect(list.hasMore.value).toBe(false)
  })

  it('重置后回到首屏数量，用于重新加载错题本', () => {
    const list = useIncrementalList(source(20), 8)
    list.loadMore()
    expect(list.visibleItems.value).toHaveLength(16)

    list.reset()
    expect(list.visibleItems.value).toHaveLength(8)
    expect(list.hasMore.value).toBe(true)
  })

  it('页大小非法时回退到 8', () => {
    const list = useIncrementalList(source(20), 0)
    expect(list.visibleItems.value).toHaveLength(8)
  })
})