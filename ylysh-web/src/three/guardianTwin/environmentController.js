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
  PMREMGenerator,
  PointLight,
  Scene
} from 'three'
import { RoomEnvironment } from 'three/examples/jsm/environments/RoomEnvironment.js'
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
    /** 当前场景的光照 / 阴影 / PBR 参数（归一化后） */
    this.lighting = null
    /** PBR 环境贴图（PMREM 预过滤），随控制器一起释放 */
    this.environmentTarget = null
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

  /** 按配置构建：背景 → 雾 → 光照参数 → 主灯 + 多方向补光 → 舞台道具 */
  buildScene(scene) {
    this.scene.background = new Color(scene.background)
    const fog = scene.fog
    this.scene.fog = fog ? new Fog(new Color(fog.color), num(fog.near), num(fog.far)) : null

    // 光照扩展块：缺省时用内置默认（与原硬编码行为一致），只额外开阴影与补光
    this.lighting = normalizeLighting(scene.lighting)
    if (this.scene.environment) this.scene.environmentIntensity = this.lighting.environment.intensity

    ;(scene.lights || []).forEach((item) => {
      const light = createLight(item, this.lighting.shadow)
      if (!light) return
      light.name = item.name || ''
      if (Array.isArray(item.position)) light.position.set(item.position[0], item.position[1], item.position[2])
      this.scene.add(light)
    })

    // 多方向补光：只补亮暗部，不投影（避免阴影贴图翻倍与摩尔纹）
    this.lighting.fills.forEach((item) => {
      const light = createLight(item, null)
      if (!light) return
      light.name = item.name || ''
      if (Array.isArray(item.position)) light.position.set(item.position[0], item.position[1], item.position[2])
      this.scene.add(light)
    })

    ;(scene.stage || []).forEach((item) => this.buildStageItem(item))
  }

  /**
   * 启用 PBR 环境贴图（PMREM + RoomEnvironment 预过滤）。
   * 环境贴图与场景同生命周期，模式切换不重建；同一控制器只生成一次。
   * @param {import('three').WebGLRenderer} renderer
   * @param {{enabled?: boolean, intensity?: number}} [options]
   * @returns {import('three').Texture|null}
   */
  applyEnvironment(renderer, options = {}) {
    if (this.environmentTarget) return this.environmentTarget.texture
    if (!renderer || options.enabled === false) return null
    try {
      const pmrem = new PMREMGenerator(renderer)
      const room = new RoomEnvironment()
      const target = pmrem.fromScene(room, 0.04)
      this.environmentTarget = target
      this.scene.environment = target.texture
      this.scene.environmentIntensity = num(options.intensity, 0.6)
      room.dispose?.()
      pmrem.dispose()
      twinLog('scene', 'PBR 环境贴图已启用', {
        intensity: this.scene.environmentIntensity,
        anisotropy: num(options.anisotropy, 4)
      })
      return target.texture
    } catch (error) {
      // 环境贴图只是提升真实感，生成失败不该影响模型可见性
      twinError('scene', `PBR 环境贴图生成失败，改用纯灯光照明：${error?.message || error}`, {})
      return null
    }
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
    // 环境贴图是 PMREM 渲染目标，不释放会在切换/重载后残留显存
    this.environmentTarget?.dispose?.()
    this.environmentTarget = null
    this.scene.environment = null
    this.signature = null
    this.lighting = null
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

/** 阴影默认参数：2048 贴图 + PCFSoft 软阴影，兼顾清晰度与移动端开销 */
export const SHADOW_DEFAULTS = {
  enabled: true,
  mapSize: 2048,
  bias: -0.0005,
  normalBias: 0.02,
  radius: 3,
  blurSamples: 12,
  camera: { left: -3, right: 3, top: 4, bottom: -1, near: 0.5, far: 12 }
}

/**
 * 光照扩展块归一化：配置缺项一律用内置默认补齐，保证任何场景都有完整参数。
 * @param {object|null|undefined} input scene.lighting
 */
export function normalizeLighting(input) {
  const src = input && typeof input === 'object' ? input : {}
  const shadowSource = src.shadow && typeof src.shadow === 'object' ? src.shadow : {}
  const environmentSource = src.environment && typeof src.environment === 'object' ? src.environment : {}
  return {
    exposure: num(src.exposure, 1),
    environment: {
      enabled: environmentSource.enabled !== false,
      intensity: num(environmentSource.intensity, 0.6),
      anisotropy: num(environmentSource.anisotropy, 4)
    },
    shadow: {
      ...SHADOW_DEFAULTS,
      ...shadowSource,
      camera: { ...SHADOW_DEFAULTS.camera, ...(shadowSource.camera || {}) }
    },
    fills: Array.isArray(src.fills) ? src.fills : []
  }
}

function createLight(item, shadow) {
  const intensity = num(item.intensity, 1)
  let light = null
  switch (item.type) {
    case 'hemisphere':
      light = new HemisphereLight(color(item.skyColor), color(item.groundColor), intensity)
      break
    case 'ambient':
      light = new AmbientLight(color(item.color), intensity)
      break
    case 'directional':
      light = new DirectionalLight(color(item.color), intensity)
      break
    case 'point':
      light = new PointLight(color(item.color), intensity, num(item.distance, 0))
      break
    default:
      twinError('scene', `未知灯光类型：${JSON.stringify(item.type)}`, { item })
      return null
  }
  if (item.castShadow && shadow?.enabled) configureShadow(light, shadow)
  return light
}

/** 按配置调整阴影：贴图分辨率、偏移、软阴影半径与正交相机范围 */
function configureShadow(light, shadow) {
  if (!light.shadow) return
  light.castShadow = true
  const size = Math.max(256, Math.round(num(shadow.mapSize, 2048)))
  light.shadow.mapSize.set(size, size)
  light.shadow.bias = num(shadow.bias, SHADOW_DEFAULTS.bias)
  light.shadow.normalBias = num(shadow.normalBias, SHADOW_DEFAULTS.normalBias)
  light.shadow.radius = num(shadow.radius, SHADOW_DEFAULTS.radius)
  if ('blurSamples' in light.shadow) {
    light.shadow.blurSamples = Math.max(1, Math.round(num(shadow.blurSamples, SHADOW_DEFAULTS.blurSamples)))
  }
  const camera = light.shadow.camera
  if (camera?.isOrthographicCamera) {
    const box = shadow.camera || SHADOW_DEFAULTS.camera
    camera.left = num(box.left, SHADOW_DEFAULTS.camera.left)
    camera.right = num(box.right, SHADOW_DEFAULTS.camera.right)
    camera.top = num(box.top, SHADOW_DEFAULTS.camera.top)
    camera.bottom = num(box.bottom, SHADOW_DEFAULTS.camera.bottom)
    camera.near = num(box.near, SHADOW_DEFAULTS.camera.near)
    camera.far = num(box.far, SHADOW_DEFAULTS.camera.far)
    camera.updateProjectionMatrix()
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
  // 地面 / 背墙接收阴影，人物阴影才有落点；道具本身不投影，避免自阴影噪点
  mesh.receiveShadow = true
  mesh.castShadow = false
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
