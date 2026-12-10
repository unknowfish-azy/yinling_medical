import {
  AmbientLight,
  CircleGeometry,
  Color,
  DirectionalLight,
  DoubleSide,
  FrontSide,
  Fog,
  Group,
  HemisphereLight,
  Mesh,
  MeshStandardMaterial,
  PointLight,
  Scene
} from 'three'
import { DEFAULT_SCENE_CONFIG, SCENE_MODES, normalizeSceneConfig } from './sceneConfig'
import { twinError, twinLog } from './twinLogger'

/**
 * 场景环境：home（家庭陪伴）/ showcase（独立展示）。
 *
 * 两者是不同的 Scene 配置（灯光、地面、背景、轮廓光），不是换背景色。
 * 家庭场景走暖光低饱和，避免老年用户视觉疲劳；展示场景走暗底 + 轮廓光，
 * 方便验收时看模型边缘与比例。
 *
 * 参数来源（覆盖顺序：内置默认 < 文件配置 < 显式注入）：
 * - 内置默认见 sceneConfig.js 的 DEFAULT_SCENE_CONFIG，与原硬编码值逐项一致；
 * - 运行时可传 setMode(mode, scene) 注入，缺省即等价于改造前的行为。
 */
export class EnvironmentController {
  constructor() {
    this.scene = new Scene()
    this.group = new Group()
    this.scene.add(this.group)
    this.mode = null
    /** 已生效配置签名，用于判断是否需要重建，避免重复切换时叠加对象 */
    this.signature = null
    this.t = 0
  }

  /**
   * 切换场景模式。
   * @param {'home'|'showcase'|string} mode
   * @param {object} [scene] 单个场景配置，或含 scenes 字段的完整配置；缺省用内置默认
   */
  setMode(mode, scene) {
    const resolved = resolveScene(mode, scene)
    const signature = stringifyScene(resolved.name, resolved.scene)
    // 模式与配置都未变化时不重建，保证切换幂等
    if (this.mode === resolved.name && this.signature === signature) return
    const previous = this.mode
    this.mode = resolved.name
    this.signature = signature
    this.clear()
    if (previous !== null) {
      twinLog('scene', `场景切换 ${previous} → ${resolved.name}`, { source: resolved.source })
    }
    this.buildScene(resolved.scene)
  }

  clear() {
    this.group.clear()
    this.scene.children
      .filter((child) => child.isLight)
      .forEach((light) => this.scene.remove(light))
    this.scene.background = null
    this.scene.fog = null
  }

  /** 按配置构建：背景 → 雾 → 灯光 → 舞台道具 */
  buildScene(scene) {
    this.scene.background = new Color(scene.background)
    const fog = scene.fog
    this.scene.fog = fog ? new Fog(new Color(fog.color), num(fog.near), num(fog.far)) : null

    ;(scene.lights || []).forEach((item) => {
      const light = createLight(item)
      if (!light) return
      light.name = item.name || ''
      if (Array.isArray(item.position)) light.position.set(item.position[0], item.position[1], item.position[2])
      this.scene.add(light)
    })

    ;(scene.stage || []).forEach((item) => this.buildStageItem(item))
  }

  /** 舞台道具：disc（圆板）/ plant（绿植：盆 + 冠）/ stool（圆凳） */
  buildStageItem(item) {
    const pos = Array.isArray(item.position) ? item.position : [0, 0, 0]
    if (item.kind === 'plant') {
      this.group.add(
        makeDisc(item.pot, { position: [pos[0], pos[1] + (item.pot?.y ?? 0), pos[2]] })
      )
      this.group.add(
        makeDisc(item.crown, { position: [pos[0], pos[1] + (item.crown?.y ?? 0), pos[2]] })
      )
      return
    }
    if (item.kind === 'stool') {
      this.group.add(makeDisc(item, { position: pos }))
      return
    }
    if (item.kind === 'disc') {
      this.group.add(makeDisc(item, { position: item.position, flat: item.flat !== false }))
      return
    }
    twinError('scene', `未知舞台道具类型：${JSON.stringify(item.kind)}`, { item })
  }

  update(dt) {
    this.t += dt
  }

  dispose() {
    this.group.traverse((item) => {
      item.geometry?.dispose?.()
      const material = item.material
      const list = Array.isArray(material) ? material : material ? [material] : []
      list.forEach((m) => m?.dispose?.())
    })
    this.group.clear()
    this.scene.children
      .filter((child) => child.isLight)
      .forEach((light) => this.scene.remove(light))
    this.signature = null
  }
}

/** 解析出某个模式的最终场景配置（已合并内置默认） */
function resolveScene(mode, input) {
  const fallback = SCENE_MODES.includes(mode) ? mode : 'showcase'
  const base = DEFAULT_SCENE_CONFIG.scenes[fallback]
  const given = input && typeof input === 'object'
    ? (input.scenes && typeof input.scenes === 'object' ? input.scenes[mode] : input)
    : null
  if (!given || typeof given !== 'object') {
    return { name: mode, scene: base, source: 'default' }
  }
  const normalized = normalizeSceneConfig({ version: 1, scenes: { [fallback]: given } })
  return { name: mode, scene: normalized.scenes[fallback], source: 'config' }
}

function createLight(item) {
  const intensity = num(item.intensity, 1)
  switch (item.type) {
    case 'hemisphere':
      return new HemisphereLight(color(item.skyColor), color(item.groundColor), intensity)
    case 'ambient':
      return new AmbientLight(color(item.color), intensity)
    case 'directional':
      return new DirectionalLight(color(item.color), intensity)
    case 'point':
      return new PointLight(color(item.color), intensity, num(item.distance, 0))
    default:
      twinError('scene', `未知灯光类型：${JSON.stringify(item.type)}`, { item })
      return null
  }
}

/** 圆形板件；flat=true 平铺在地面，false 直立当作背墙/道具片 */
function makeDisc(item, options) {
  const geometry = new CircleGeometry(num(item.radius, 0.2), Math.round(num(item.segments, 48)))
  const material = new MeshStandardMaterial({
    color: color(item.color),
    roughness: num(item.roughness, 0.95),
    metalness: num(item.metalness, 0),
    side: item.side === 2 ? DoubleSide : FrontSide
  })
  const mesh = new Mesh(geometry, material)
  if (options.flat) mesh.rotation.x = -Math.PI / 2
  if (Array.isArray(options.position)) mesh.position.set(options.position[0], options.position[1], options.position[2])
  return mesh
}

function color(value) {
  return value == null ? 0xffffff : value
}

function num(value, fallback = 0) {
  return typeof value === 'number' && Number.isFinite(value) ? value : fallback
}

function stringifyScene(name, scene) {
  // 只对影响构建的字段做稳定序列化，避免对象引用变化导致误判为「配置变了」
  return `${name}:${JSON.stringify(scene)}`
}
