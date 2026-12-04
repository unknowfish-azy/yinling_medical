import { computed, ref } from 'vue'

/**
 * 增量列表：数据一次性取回，界面按页大小逐步渲染。
 * <p>
 * 用于错题本/复核页这类「后端已返回完整列表、前端只需连续浏览」的场景：
 * 首屏只渲染一小批，用户滚动到底部再追加，避免一次挂几百个可展开卡片。
 *
 * @param {import('vue').Ref<Array>} source 完整数据源
 * @param {number} pageSize 每次追加条数
 */
export function useIncrementalList(source, pageSize = 8) {
  const size = Math.max(1, Number(pageSize) || 8)
  const visibleCount = ref(size)

  const visibleItems = computed(() => source.value.slice(0, visibleCount.value))
  const hasMore = computed(() => visibleCount.value < source.value.length)

  function loadMore() {
    if (!hasMore.value) return false
    visibleCount.value = Math.min(source.value.length, visibleCount.value + size)
    return true
  }

  function reset() {
    visibleCount.value = size
  }

  return { visibleCount, visibleItems, hasMore, loadMore, reset }
}