import { Color } from 'three'
import { twinLog } from './twinLogger'

/**
 * 外观控制器：肤色 / 发色 / 服装配色 / 发型显隐 / 身高体型。
 *
 * 边界说明（必须诚实）：
 * guardian-b 只有 12 个表情形态键，**没有脸型、五官与服装的独立网格或形态键**，
 * 因此这里做的是「外观参数」而不是真正意义上的捏脸：
 * - 肤色 / 发色 / 服装：修改材质 color 作为贴图乘子（只会压暗，不会凭空提亮）；
 * - 发型：切换头发网格显隐（模型自带两层头发：avaturn_hair_0 / avaturn_hair_1）；
 * - 身高 / 体型：整体缩放模型根节点。
 * 真正的脸型捏合需要在 VRM 资产上用 three-vrm 的 blendshape / morph 完成，不在本轮范围。
 *
 * 该控制器只改材质与节点变换，不写任何形态键，与 FaceController 互不干扰。
 */

/** 网格名 → 外观分组；与 FACE_ASSET_AUDIT 中的实测网格名一致 */
const GROUPS = {
  skin: ['Head_Mesh', 'Body_Mesh'],
  hair: ['avaturn_hair_0', 'avaturn_hair_1'],
  outfit: ['avaturn_look_0'],
  shoes: ['avaturn_shoes_0']
}

/** 发型：控制两层头发网格的显隐，不做几何替换 */
export const HAIR_STYLES = [
  { key: 'full', label: '完整发型', hidden: [] },
  { key: 'light', label: '轻盈发丝', hidden: ['avaturn_hair_1'] },
  { key: 'none', label: '无头发', hidden: ['avaturn_hair_0', 'avaturn_hair_1'] }
]

/**
 * 配色预设。全部作为「乘子」使用：
 * `#ffffff` 表示保持原始贴图，其余颜色按分量相乘（因此只能压暗对应通道）。
 */
export const APPEARANCE_PRESETS = {
  skin: [
    { key: 'natural', label: '自然', color: '#ffffff' },
    { key: 'warm', label: '暖白', color: '#ffe6d5' },
    { key: 'honey', label: '蜜色', color: '#f2c9a8' },
    { key: 'wheat', label: '小麦', color: '#e0b28c' },
    { key: 'cool', label: '冷白', color: '#f2f6ff' }
  ],
  hair: [
    { key: 'original', label: '原色', color: '#ffffff' },
    { key: 'ink', label: '乌黑', color: '#8a8a8a' },
    { key: 'chestnut', label: '栗棕', color: '#c08a52' },
    { key: 'flaxen', label: '亚麻', color: '#d8c39a' },
    { key: 'mist', label: '雾蓝', color: '#7fa8c9' },
    { key: 'silver', label: '银灰', color: '#cfd8e3' }
  ],
  outfit: [
    { key: 'original', label: '原色', color: '#ffffff' },
    { key: 'obsidian', label: '曜石黑', color: '#9aa3ad' },
    { key: 'silver', label: '银灰', color: '#c8d2dc' },
    { key: 'ice', label: '冰蓝', color: '#9fd8ff' },
    { key: 'forest', label: '墨绿', color: '#9fbfa8' },
    { key: 'amber', label: '暖橙', color: '#f0b58a' }
  ]
}

/** 默认外观：全部保持模型原始状态 */
export const DEFAULT_APPEARANCE = {
  skin: '#ffffff',
  hair: '#ffffff',
  outfit: '#ffffff',
  hairStyle: 'full',
  height: 1,
  build: 1
}

export class AppearanceController {
  /**
   * @param {import('three').Object3D|null} model
   */
  constructor(model) {
    this.model = model || null
    /** 分组 → [{ mesh, material, baseColor }] */
    this.slots = { skin: [], hair: [], outfit: [], shoes: [] }
    /** 分组 → 网格数组（发型显隐用） */
    this.meshes = { skin: [], hair: [], outfit: [], shoes: [] }
    /** 模型根节点原始缩放，身高 / 体型以它为基准 */
    this.baseScale = model?.scale?.clone?.() ?? null
    this.state = { ...DEFAULT_APPEARANCE }
    this.collect()
  }

  /** 模型里实际存在的外观分组，供页面只渲染可用项 */
  get availableGroups() {
    return Object.keys(this.slots).filter((key) => this.slots[key].length > 0)
  }

  /** 按网格名收集材质，并记录原始颜色作为乘子基准 */
  collect() {
    if (!this.model) return
    const index = new Map()
    this.model.traverse((item) => {
      if (item.isMesh && item.name) index.set(item.name, item)
    })
    Object.entries(GROUPS).forEach(([group, names]) => {
      names.forEach((name) => {
        const mesh = index.get(name)
        if (!mesh) return
        this.meshes[group].push(mesh)
        const list = Array.isArray(mesh.material) ? mesh.material : [mesh.material]
        list.forEach((material) => {
          if (!material?.color) return
          this.slots[group].push({ mesh, material, baseColor: material.color.clone() })
        })
      })
    })
    twinLog('appearance', '外观槽位收集完成', {
      groups: this.availableGroups,
      materials: Object.fromEntries(Object.entries(this.slots).map(([key, list]) => [key, list.length]))
    })
  }

  /**
   * 应用外观参数（部分更新即可）。
   * @param {Partial<typeof DEFAULT_APPEARANCE>} patch
   */
  apply(patch = {}) {
    const next = { ...this.state }
    ;['skin', 'hair', 'outfit'].forEach((key) => {
      if (isColorLike(patch[key])) next[key] = patch[key]
    })
    if (HAIR_STYLES.some((item) => item.key === patch.hairStyle)) next.hairStyle = patch.hairStyle
    if (isRatio(patch.height)) next.height = clamp(patch.height, 0.9, 1.1)
    if (isRatio(patch.build)) next.build = clamp(patch.build, 0.9, 1.1)
    this.state = next

    this.tint('skin', next.skin)
    this.tint('hair', next.hair)
    this.tint('outfit', next.outfit)
    this.setHairStyle(next.hairStyle)
    this.setBodyScale(next.height, next.build)
    return this.getState()
  }

  /** 材质 color = 原始颜色 × 预设颜色（乘子语义，只压暗不提亮） */
  tint(group, hex) {
    const tint = new Color(hex)
    this.slots[group].forEach((entry) => {
      entry.material.color.copy(entry.baseColor).multiply(tint)
    })
  }

  /** 发型显隐：只切 visible，不动几何与材质 */
  setHairStyle(style) {
    const preset = HAIR_STYLES.find((item) => item.key === style) || HAIR_STYLES[0]
    this.meshes.hair.forEach((mesh) => {
      mesh.visible = !preset.hidden.includes(mesh.name)
    })
  }

  /** 身高与体型：整体缩放根节点；体型只作用于水平轴 */
  setBodyScale(height, build) {
    if (!this.model?.scale || !this.baseScale) return
    const h = isRatio(height) ? height : 1
    const w = isRatio(build) ? build : 1
    this.model.scale.set(this.baseScale.x * h * w, this.baseScale.y * h, this.baseScale.z * h * w)
  }

  /** 恢复默认外观 */
  reset() {
    return this.apply({ ...DEFAULT_APPEARANCE })
  }

  getState() {
    return { ...this.state, available: this.availableGroups }
  }

  /** 只改材质与节点变换，没有需要显式释放的资源 */
  dispose() {
    this.slots = { skin: [], hair: [], outfit: [], shoes: [] }
    this.meshes = { skin: [], hair: [], outfit: [], shoes: [] }
    this.model = null
    this.baseScale = null
  }
}

function isColorLike(value) {
  return typeof value === 'string' && /^#[0-9a-f]{6}$/i.test(value)
}

function isRatio(value) {
  return typeof value === 'number' && Number.isFinite(value)
}

function clamp(value, min, max) {
  return Math.min(max, Math.max(min, value))
}