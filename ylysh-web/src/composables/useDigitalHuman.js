/**
 * 数字人形象方案的统一管理。
 *
 * 方案 A（AI 生成）与方案 B（Blender 渲染）的产出规格完全一致：
 * 4096×4096、PNG RGBA8、人物高 86%、脚底 94%、水平居中。所以切换只换图，
 * 不改任何布局参数，也不会出现尺寸跳动。
 *
 * 选择写进 localStorage，全站（/guardian、/elderly）共用同一份状态，
 * 换页面不用重新配置。
 */
import { computed, readonly, ref } from 'vue'

export const STORAGE_KEY = 'lingxi.digitalHuman.solution'
export const DEFAULT_SOLUTION = 'a'

/** 两套方案：dir 对应 public/digital-human 下的发布目录 */
export const SOLUTIONS = [
  {
    id: 'a',
    name: '方案 A',
    label: 'AI 生成',
    desc: 'AI 文生图 + 白底抠像，边缘无杂色',
    dir: '/digital-human/solution-a/'
  },
  {
    id: 'b',
    name: '方案 B',
    label: 'Blender 渲染',
    desc: '3D 模型离线渲染，4K 透明通道',
    dir: '/digital-human/solution-b/'
  }
]

function readStored() {
  try {
    const saved = localStorage.getItem(STORAGE_KEY)
    return SOLUTIONS.some((item) => item.id === saved) ? saved : DEFAULT_SOLUTION
  } catch {
    // 隐私模式下 localStorage 可能不可用，回落默认方案
    return DEFAULT_SOLUTION
  }
}

// 模块级单例：切换控件和形象组件共用一份状态
const selected = ref(readStored())

export function useDigitalHuman() {
  const current = computed(() => SOLUTIONS.find((item) => item.id === selected.value) || SOLUTIONS[0])
  // 舞台用保留透明通道的展示图（preview.png 是工序里的深色底检查图，不能上屏），
  // 4K 母版留给需要原图复用的场景（下载、导出）
  const imageSrc = computed(() => `${current.value.dir}display_1024.png`)
  // 高分屏（DPR≥2）走 2048 版本，避免 4K 原图直接上屏带来的解码与显存开销
  const imageSrcSet = computed(
    () => `${current.value.dir}display_1024.png 1024w, ${current.value.dir}display_2048.png 2048w`
  )
  const masterSrc = computed(() => `${current.value.dir}frame_0001.png`)

  function setSolution(id) {
    if (!SOLUTIONS.some((item) => item.id === id)) return
    selected.value = id
    try {
      localStorage.setItem(STORAGE_KEY, id)
    } catch {
      // 存不了就只在当前会话生效，不影响显示
    }
  }

  function resetSolution() {
    setSolution(DEFAULT_SOLUTION)
  }

  return {
    selected: readonly(selected),
    solutions: SOLUTIONS,
    current,
    imageSrc,
    imageSrcSet,
    masterSrc,
    setSolution,
    resetSolution
  }
}