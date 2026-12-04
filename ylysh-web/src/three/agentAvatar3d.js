/**
 * 3D 形象建模（纯构建，不含渲染与动画循环）。
 *
 * 拆出来的原因：造型只能靠「看」来改，和渲染循环混在一起就没法单独截图比对。
 * 这里只吐一个 Group 和几个可动部件的引用，`Avatar3D.vue` 负责把张嘴量、眨眼、
 * 呼吸接到这些引用上。
 *
 * 坐标约定：头中心在原点，单位球半径 1，正面朝 +z。头先按 SKULL 做三轴缩放，
 * 所以五官的贴面深度一律用 `faceZ(x, y)` 算，不要手写 z——手写必然埋进脸里。
 *
 * 踩过的坑（改之前先读）：
 * 1. 头不是「球 + 下方收窄」，那是鸡蛋：颅顶宽、太阳穴略收、颧骨外扩、下颌自耳前收、
 *    下巴略前突。分段写在 sculptHead 里，一次只动一段，动完截图。
 * 2. 眼窝必须先挖再放眼珠。脸是凸的，直接摆球体只有两种结果：看不见，或者像贴了两颗珠子。
 * 3. 发帽的倾斜方向极易写反。rotation.x 取负值，前缘才抬到眉上、后缘才落到后颈。
 * 4. 一整片球壳=泳帽。头发是「贴颅面的头皮壳 + 颜色贴图 + 法线贴图」三件套：
 *    壳给体积与发际线（hairlineEl 按方位查表），贴图给毛流，法线给发丝高光。
 *    想靠几何做出「一根根」要密到几十万面，不值得；靠发束拼又会变成一圈钉子。
 * 5. 皱纹不能用圆环（Torus）：圆环是平面曲线，贴在凸脸上两端必然飘起来。
 *    一律用 `faceTube` 沿脸面取点，线才贴着皮肤走。
 * 6. 灯按物理单位给：白皮肤 + 高强度环境光会整片过曝，五官全糊掉。
 * 7. 肩不能是压扁的球，那是团面。用 LatheGeometry 旋出斜肩，脖子才接得上。
 * 8. 72 岁的人：发色银灰、皮肤偏暖、法令纹与眼袋给一点暗调，否则是塑料人。
 *    但顶点色只是「很淡的一层」，压太重会像脏脸。
 */
import {
  BufferAttribute,
  BufferGeometry,
  CanvasTexture,
  CapsuleGeometry,
  CatmullRomCurve3,
  Color,
  CylinderGeometry,
  DoubleSide,
  Euler,
  Group,
  LatheGeometry,
  Matrix4,
  Mesh,
  MeshStandardMaterial,
  Quaternion,
  RepeatWrapping,
  SRGBColorSpace,
  SphereGeometry,
  TorusGeometry,
  TubeGeometry,
  Vector2,
  Vector3
} from 'three'

/** 与 AgentRole 对齐：只影响衣领、前襟与内搭的点缀色 */
export const PALETTES = {
  safety: '#0f766e',
  adherence: '#1d4ed8',
  communicate: '#be123c',
  brief: '#6d28d9'
}

/** 头的三轴缩放：宽 < 深，高最饱满，人才不像球 */
const SKULL = { x: 0.81, y: 0.97, z: 0.86 }

/** 眼窝中心（脸面坐标），挖窝和放眼珠共用，不能各写一份 */
const EYE = { x: 0.29, y: 0.02, socket: 0.05 }

const SKIN = '#f4d6c0'
const SKIN_SHADE = '#dcae92'
const SKIN_LIP = '#b17f76'
const HAIR = '#b4c1d1'
const HAIR_DARK = '#9dabbd'
const BROW = '#6e7c8c'
const IRIS = '#5f4738'
const COAT = '#f4f8fc'
const EYE_WHITE = '#f6efe4'
const LASH = '#4a3f42'
const CAVITY = '#7c4450'

const clamp01 = (x) => Math.min(1, Math.max(0, x))
/** edge0 → 0，edge1 → 1；两个方向都成立，所以也能用于「越小越亮」 */
const smooth = (edge0, edge1, x) => {
  const t = clamp01((x - edge0) / (edge1 - edge0 || 1e-6))
  return t * t * (3 - 2 * t)
}
/** 稳定的伪随机：每次构建同一束头发都在同一位置，否则每次刷新脸都在变 */
const hash = (n) => {
  const x = Math.sin(n * 127.1 + 311.7) * 43758.5453
  return x - Math.floor(x)
}

const mat = (color, extra) =>
  new MeshStandardMaterial({ color, roughness: 0.72, metalness: 0, ...extra })

function add(parent, geometry, material, position, scale, rotation) {
  const item = new Mesh(geometry, material)
  if (position) item.position.set(position[0], position[1], position[2])
  if (scale) item.scale.set(scale[0], scale[1], scale[2])
  if (rotation) item.rotation.set(rotation[0], rotation[1], rotation[2])
  parent.add(item)
  return item
}

/**
 * 脸面在 (x, y) 处的 z。inset 往里让，用来把东西埋进皮肤一半；
 * 传负值就是浮在皮肤外面一点，皱纹线和腮红都靠这个。
 */
function faceZ(x, y, inset = 0) {
  const nx = x / SKULL.x
  const ny = y / SKULL.y
  const k = 1 - nx * nx - ny * ny
  return k <= 0 ? 0 : SKULL.z * Math.sqrt(k) - inset
}

/** 椭球面外法线，把发束压扁贴颅面时要用 */
function ellipsoidNormal(p) {
  return new Vector3(
    p.x / (SKULL.x * SKULL.x),
    p.y / (SKULL.y * SKULL.y),
    p.z / (SKULL.z * SKULL.z)
  ).normalize()
}

/** 圆环弧段，并把弧心转到 centerAngle（0=右，π/2=上，π=左，-π/2=下） */
function arcRing(radius, tube, arc, centerAngle, radial = 6, tubular = 24) {
  const geo = new TorusGeometry(radius, tube, radial, tubular, arc)
  geo.rotateZ(centerAngle - arc / 2)
  return geo
}

/** 把几何体摆到位（位置 / 旋转 / 缩放都在这里定，便于合并时烘焙进去） */
function place(geo, pos, rot = [0, 0, 0], scale = [1, 1, 1]) {
  const quaternion = new Quaternion().setFromEuler(new Euler(rot[0], rot[1], rot[2]))
  const matrix = new Matrix4().compose(
    new Vector3(pos[0], pos[1], pos[2]),
    quaternion,
    new Vector3(scale[0], scale[1], scale[2])
  )
  geo.applyMatrix4(matrix)
  return geo
}

/**
 * 合并几何体。脸上那些皱纹、发束都是几十个小东西，
 * 不合并就是几十次 draw call——150px 的小画布上不值得。
 */
function mergeGeos(list) {
  const parts = list.map((geo) => (geo.index ? geo.toNonIndexed() : geo))
  let total = 0
  parts.forEach((geo) => {
    total += geo.attributes.position.count
  })
  const position = new Float32Array(total * 3)
  const normal = new Float32Array(total * 3)
  const uv = new Float32Array(total * 2)
  let offset = 0
  parts.forEach((geo) => {
    position.set(geo.attributes.position.array, offset * 3)
    if (geo.attributes.normal) normal.set(geo.attributes.normal.array, offset * 3)
    if (geo.attributes.uv) uv.set(geo.attributes.uv.array, offset * 2)
    offset += geo.attributes.position.count
  })
  const merged = new BufferGeometry()
  merged.setAttribute('position', new BufferAttribute(position, 3))
  merged.setAttribute('normal', new BufferAttribute(normal, 3))
  merged.setAttribute('uv', new BufferAttribute(uv, 2))
  return merged
}

/** 沿一串三维点铺一根管子（发束、听诊器都用它） */
function tubeAlong(points, radius, tubular = 18, radial = 5) {
  return new TubeGeometry(new CatmullRomCurve3(points), tubular, radius, radial, false)
}

/**
 * 贴着脸走的细线：每个 (x, y) 都从 faceZ 取深度。
 * 这是皱纹唯一正确的做法——用圆环会在脸颊两侧飘起来（踩过）。
 */
function faceTube(points2, radius, offset = 0.003, tubular = 26) {
  const points = points2.map(([x, y]) => new Vector3(x, y, faceZ(x, y, -offset)))
  return tubeAlong(points, radius, tubular, 4)
}

/** 大褂胸廓剖面（半径, 高度），从颈根往下铺。Lathe 和 bustZ 共用这一份 */
const BUST_PROFILE = [
  [0.42, -1.26],
  [0.44, -1.38],
  [0.6, -1.46],
  [0.83, -1.56],
  [1.05, -1.68],
  [1.22, -1.84],
  [1.34, -2.04],
  [1.42, -2.26],
  [1.43, -2.6]
]

/** 该高度上胸廓的半径（剖面线性插值） */
function bustR(y) {
  const profile = BUST_PROFILE
  if (y >= profile[0][1]) return profile[0][0]
  for (let i = 1; i < profile.length; i += 1) {
    if (y >= profile[i][1]) {
      const [r0, y0] = profile[i - 1]
      const [r1, y1] = profile[i]
      return r0 + ((r1 - r0) * (y - y0)) / (y1 - y0)
    }
  }
  return profile[profile.length - 1][0]
}

/** 胸廓正面 z。贴在前襟上的东西都从这里取深度，别手写 */
function bustZ(x, y, inset = 0) {
  const r = bustR(y)
  const k = r * r - x * x
  return k <= 0 ? 0 : Math.sqrt(k) - inset
}

/**
 * 贴在胸廓上的一条带子（前襟、镶边）。胸廓是旋转体，方盒放上去上端必然悬空，
 * 所以带子必须逐点从 bustZ 取深度，这就是为什么不用 Box。
 */
function coatRibbon(path, width, lift = 0.008) {
  const positions = []
  const uvs = []
  const indices = []
  path.forEach(([x, y], i) => {
    const prev = path[Math.max(0, i - 1)]
    const next = path[Math.min(path.length - 1, i + 1)]
    let tx = next[0] - prev[0]
    let ty = next[1] - prev[1]
    const len = Math.hypot(tx, ty) || 1
    tx /= len
    ty /= len
    const nx = -ty
    const ny = tx
    const half = width / 2
    const lx = x + nx * half
    const ly = y + ny * half
    const rx = x - nx * half
    const ry = y - ny * half
    positions.push(lx, ly, bustZ(lx, ly, -lift))
    positions.push(rx, ry, bustZ(rx, ry, -lift))
    uvs.push(0, i / (path.length - 1), 1, i / (path.length - 1))
    if (i < path.length - 1) {
      const a = i * 2
      indices.push(a, a + 1, a + 2, a + 1, a + 3, a + 2)
    }
  })
  const geo = new BufferGeometry()
  geo.setAttribute('position', new BufferAttribute(new Float32Array(positions), 3))
  geo.setAttribute('uv', new BufferAttribute(new Float32Array(uvs), 2))
  geo.setIndex(indices)
  geo.computeVertexNormals()
  return geo
}

/**
 * 发丝纹理：一张竖向条纹的 2D 画布当颜色贴图。
 * 纯色 + 光滑材质在 150px 下一定是「塑料帽子」，一层很淡的竖向条纹就能读出毛流。
 * 失败时返回 undefined（无贴图照常渲染，不能因为画布不可用就白屏）。
 */
let hairMapCache
function hairTexture() {
  if (hairMapCache !== undefined) return hairMapCache
  try {
    const canvas = document.createElement('canvas')
    canvas.width = 256
    canvas.height = 256
    const ctx = canvas.getContext('2d')
    if (!ctx) return (hairMapCache = undefined)
    // 底：中性灰。颜色贴图 × 材质色决定发色，凹凸贴图用同一张的明暗
    ctx.fillStyle = '#c8c8c8'
    ctx.fillRect(0, 0, 256, 256)
    // 一张图上只画 10 股：横向总共铺 4.5 次 ≈ 45 股，正好是 150px 头宽能分辨的上限。
    // 之前一张图画 420 股又铺 12 次，等于 5000 股，只会糊成一片灰（踩过）
    const STRANDS = 10
    for (let i = 0; i < STRANDS; i += 1) {
      const x = (i / STRANDS) * 256 + (Math.random() - 0.5) * 6
      const width = 5 + Math.random() * 9
      const drift = (Math.random() - 0.5) * 16
      // 每股中间亮、两侧暗，读起来才有圆柱感
      const grad = ctx.createLinearGradient(x - width, 0, x + width, 0)
      grad.addColorStop(0, 'rgba(52,60,74,0.72)')
      grad.addColorStop(0.42, 'rgba(255,255,255,0.62)')
      grad.addColorStop(1, 'rgba(52,60,74,0.66)')
      ctx.strokeStyle = grad
      ctx.lineWidth = width
      ctx.beginPath()
      ctx.moveTo(x, -10)
      ctx.bezierCurveTo(x + drift, 70, x - drift * 0.6, 180, x + drift * 0.4, 266)
      ctx.stroke()
    }
    // 再补一层极细的杂丝，把每段的边缘打碎
    for (let i = 0; i < 60; i += 1) {
      const x = Math.random() * 256
      ctx.strokeStyle = Math.random() > 0.5 ? 'rgba(60,68,80,0.18)' : 'rgba(255,255,255,0.22)'
      ctx.lineWidth = 0.6 + Math.random()
      ctx.beginPath()
      ctx.moveTo(x, -6)
      ctx.lineTo(x + (Math.random() - 0.5) * 8, 262)
      ctx.stroke()
    }
    hairMapCache = new CanvasTexture(canvas)
    // 颜色贴图必须标 sRGB，否则 190 的灰被当成线性值，条纹会被整体提亮冲平
    hairMapCache.colorSpace = SRGBColorSpace
    hairMapCache.wrapS = RepeatWrapping
    hairMapCache.wrapT = RepeatWrapping
    hairMapCache.repeat.set(2, 1)
    return hairMapCache
  } catch {
    return (hairMapCache = undefined)
  }
}

/**
 * 发丝法线贴图：几何起伏再大，平滑法线也打不出「一根根」的光。
 * 这里按竖向沟槽解析算出法线，直接写进贴图——毛流的高光全靠它。
 * 返回 null 时材质不带法线贴图，只是少一层碎光，不影响可见性。
 */
let hairNormalCache
function hairNormalTexture() {
  if (hairNormalCache !== undefined) return hairNormalCache
  try {
    const size = 256
    const canvas = document.createElement('canvas')
    canvas.width = size
    canvas.height = size
    const ctx = canvas.getContext('2d')
    if (!ctx) return (hairNormalCache = null)
    const image = ctx.createImageData(size, size)
    // 三层不同频率的沟槽叠起来，才不会看出「一根根等宽」
    const grooves = [
      { n: 9, amp: 1.0, phase: 0.0, power: 3 },
      { n: 19, amp: 0.45, phase: 1.7, power: 2.4 },
      { n: 41, amp: 0.2, phase: 4.1, power: 2 }
    ]
    for (let x = 0; x < size; x += 1) {
      const u = x / size
      let slope = 0
      grooves.forEach(({ n, amp, phase, power }) => {
        const w = Math.PI * 2 * n
        const base = 0.5 + 0.5 * Math.cos(w * u + phase)
        slope += amp * power * Math.pow(base, power - 1) * -0.5 * w * Math.sin(w * u + phase)
      })
      // 斜率换算成倾斜量，0.0055 是「看得出沟、又不至于满脸麻子」的量
      const nx = Math.max(-1, Math.min(1, -slope * 0.0055))
      const nz = Math.sqrt(Math.max(0.0001, 1 - nx * nx))
      const r = Math.round((nx * 0.5 + 0.5) * 255)
      const b = Math.round((nz * 0.5 + 0.5) * 255)
      for (let y = 0; y < size; y += 1) {
        const i = (y * size + x) * 4
        image.data[i] = r
        image.data[i + 1] = 128
        image.data[i + 2] = b
        image.data[i + 3] = 255
      }
    }
    ctx.putImageData(image, 0, 0)
    hairNormalCache = new CanvasTexture(canvas)
    hairNormalCache.wrapS = RepeatWrapping
    hairNormalCache.wrapT = RepeatWrapping
    hairNormalCache.repeat.set(2, 1)
    return hairNormalCache
  } catch {
    return (hairNormalCache = null)
  }
}

/**
 * 头部塑形：位移都在单位球空间里做（缩放之前）。顺序是刻意的——
 * 先收下颌再外扩颧骨，反过来会把颧骨一起拉窄。
 */
function sculptHead(geometry) {
  const position = geometry.attributes.position
  for (let i = 0; i < position.count; i += 1) {
    let x = position.getX(i)
    let y = position.getY(i)
    let z = position.getZ(i)

    // 下颌：耳前开始收，越往下越窄；下巴一并内收并前突一点
    if (y < -0.02) {
      const t = Math.min(1, (-0.02 - y) / 0.95)
      // 0.47/1.25 这组数字是从「颧骨 100%、嘴角 78%、下巴 56%」反推的
      const narrow = 1 - 0.38 * Math.pow(t, 1.3)
      x *= narrow
      z *= 1 - 0.12 * Math.pow(t, 1.4)
      if (z > 0) z += 0.05 * t * t * Math.max(0, 1 - Math.abs(x) * 1.9)
    }

    // 颧骨：眼下横向外扩，是「有脸」而不是「有蛋」的关键
    if (y > -0.44 && y < 0.08 && Math.abs(x) > 0.26) {
      const band = Math.exp(-Math.pow((y + 0.2) / 0.3, 2))
      x *= 1 + 0.042 * band
    }

    // 太阳穴：眉尾上方略收，避免整个上半头是圆的
    if (y > 0.22 && y < 0.74) {
      const band = Math.exp(-Math.pow((y - 0.46) / 0.26, 2))
      x *= 1 - 0.032 * band
    }

    // 下巴收短：鼻底到下巴应占脸高约三分之一。不收的话整张脸被拉长成马脸
    if (y < -0.62) y = -0.62 + (y + 0.62) * 0.8

    // 后脑：略微削平，侧面看才不会是个球
    if (z < -0.55) z = -0.55 + (z + 0.55) * 0.82

    // 额头：正面上方压平一点，光才打得出额头的高度
    if (z > 0.4 && y > 0.3) z *= 1 - 0.026 * Math.min(1, (y - 0.3) / 0.6)

    // 眉骨：眉弓略微前凸，眼窝才有「凹进去」的对照
    if (y > 0.16 && y < 0.4 && Math.abs(x) < 0.62) {
      const band = Math.exp(-Math.pow((y - 0.27) / 0.1, 2))
      if (z > 0) z += 0.018 * band * Math.exp(-Math.pow(x / 0.44, 2))
    }

    // 眼窝：以眼中心为圆心挖浅窝，越靠中心越深。眼球随后摆在这个窝里
    if (z > 0.3) {
      const wx = (x * SKULL.x - EYE.x) / 0.3
      const wy = (y * SKULL.y - EYE.y) / 0.22
      const w = wx * wx + wy * wy
      if (w < 1) z -= EYE.socket * (1 - w) * (1 - w)
    }

    position.setXYZ(i, x, y, z)
  }
  position.needsUpdate = true
  geometry.computeVertexNormals()
  return geometry
}

/**
 * 顶点色：把「颧骨提亮、下颌压暗、眼窝与太阳穴微暗、颊上一点血色」画进顶点。
 *
 * 为什么不靠灯：只有一个方向主光时，球面永远是均匀的渐变，读不出骨点。
 * 也不能压太重——顶点色是乘法，压到 0.7 就成脏脸，上限给到 0.86。
 */
function paintHead(geometry) {
  const base = new Color(SKIN)
  const shade = new Color('#c98f74')
  const warm = new Color('#e79a86')
  const pos = geometry.attributes.position
  const colors = new Float32Array(pos.count * 3)
  const color = new Color()
  for (let i = 0; i < pos.count; i += 1) {
    const wx = pos.getX(i) * SKULL.x
    const wy = pos.getY(i) * SKULL.y
    const wz = pos.getZ(i) * SKULL.z
    const ax = Math.abs(wx)

    let dark = 0
    // 下颌底：不压暗，下巴和脖子会连成一片
    dark += 0.42 * smooth(-0.5, -0.9, wy) * smooth(0.6, -0.15, wz)
    // 眼窝一圈：眉骨下沿到上眼睑
    const ex = (ax - EYE.x) / 0.2
    const ey = (wy - EYE.y - 0.075) / 0.16
    dark += 0.26 * Math.exp(-(ex * ex + ey * ey) * 1.1) * smooth(0.35, 0.6, wz)
    // 太阳穴
    dark += 0.16 * smooth(0.44, 0.64, ax) * smooth(0.14, 0.5, wy) * smooth(0.25, 0.55, wz)
    // 鼻梁两侧：让鼻子从脸上「立」起来
    dark += 0.1 * smooth(0.1, 0.2, ax) * smooth(0.28, 0.14, ax) * smooth(0.1, -0.1, wy) * smooth(0.35, 0.6, wz)
    // 嘴角外侧
    dark += 0.12 * smooth(0.16, 0.3, ax) * smooth(-0.36, -0.5, wy) * smooth(-0.44, -0.6, wy) * smooth(0.3, 0.55, wz)

    let lift = 0
    // 额头与颧骨的高光
    lift += 0.6 * smooth(0.34, 0.72, wy) * smooth(0.4, 0.72, wz)
    lift += 0.5 * smooth(0.3, 0.5, ax) * smooth(-0.36, -0.16, wy) * smooth(-0.02, -0.24, wy) * smooth(0.45, 0.72, wz)
    // 下巴前突处的窄高光
    lift += 0.45 * smooth(0.18, 0.05, ax) * smooth(-0.62, -0.78, wy) * smooth(0.45, 0.7, wz)

    // 颊上血色：极淡，只在中颊
    const blush =
      Math.exp(-Math.pow((ax - 0.38) / 0.14, 2)) *
      Math.exp(-Math.pow((wy + 0.2) / 0.12, 2)) *
      smooth(0.4, 0.65, wz) *
      0.13

    color.copy(base)
    color.lerp(shade, clamp01(dark) * 0.5)
    color.lerp(warm, blush)
    const gain = 1.03 - 0.2 * clamp01(dark) + 0.05 * clamp01(lift)
    colors[i * 3] = color.r * gain
    colors[i * 3 + 1] = color.g * gain
    colors[i * 3 + 2] = color.b * gain
  }
  geometry.setAttribute('color', new BufferAttribute(colors, 3))
  return geometry
}

// ── 头发 ───────────────────────────────────────────────────────────────

/**
 * 发际线（球面仰角）：正前方 0.48、两鬓约 0、后颈 -0.62。
 * 头皮壳的下边界和每一束头发的落点都用这条曲线，两者对不上就会露出头皮或盖住眉毛。
 */
const HAIRLINE = [
  [0, 0.72], // 前额：眉到发际线约占脸高三分之一
  [0.7, 0.44],
  [1.2, 0.16], // 太阳穴
  [1.65, 0.1], // 耳上：低于这里，耳朵就被头发盖住了
  [2.3, -0.42],
  [Math.PI, -0.86] // 后颈：不到这里，后脑勺就是一片「秃」
]
function hairlineEl(az) {
  const wrapped = Math.abs(((az + Math.PI) % (Math.PI * 2) + Math.PI * 2) % (Math.PI * 2) - Math.PI)
  for (let i = 1; i < HAIRLINE.length; i += 1) {
    const [a1, e1] = HAIRLINE[i]
    if (wrapped <= a1) {
      const [a0, e0] = HAIRLINE[i - 1]
      const t = (wrapped - a0) / (a1 - a0)
      return e0 + (e1 - e0) * (t * t * (3 - 2 * t))
    }
  }
  return HAIRLINE[HAIRLINE.length - 1][1]
}

/** 球面方向：az=0 朝正前，el=π/2 在头顶 */
function hairDir(az, el) {
  const c = Math.cos(el)
  return new Vector3(c * Math.sin(az), Math.sin(el), c * Math.cos(az))
}

/** 头发不是贴着颅骨长的，整体抬 0.02 起步；lift 再往下加 */
function hairPoint(dir, lift = 0) {
  return new Vector3(
    dir.x * (SKULL.x + lift),
    dir.y * (SKULL.y + lift),
    dir.z * (SKULL.z + lift)
  )
}

/**
 * 头皮壳：从头顶一直铺到发际线，是头发的「底」，防止发束之间漏出皮肤。
 * 逐列按 hairlineEl 收边，所以发际线不是一条水平的硬边。
 */
function buildScalpShell() {
  // 30 道发绺意味着方位上要 260 列（每道沟 8 个采样点）。列少了会拍出摩尔纹，
  // 前两版就是在这里卡住：不是「几何做不出头发」，是采样率不够
  const AZ = 260
  const ROWS = 36
  const topEl = 1.56
  const positions = []
  const uvs = []
  const indices = []
  for (let i = 0; i <= AZ; i += 1) {
    const az = -Math.PI + (i / AZ) * Math.PI * 2
    const elEnd = hairlineEl(az) + 0.018 + 0.022 * Math.sin(az * 8.5) + 0.012 * Math.sin(az * 15.3)
    for (let j = 0; j <= ROWS; j += 1) {
      const t = j / ROWS
      const el = topEl + (elEnd - topEl) * t
      const dir = hairDir(az, el)
      // 微起伏：真头发不是镜面球壳，光扫过时要有明暗碎裂
      const wob = 0.011 * Math.sin(az * 6.5 + el * 7) + 0.006 * Math.sin(az * 11 - el * 4)
      // 发绺：一圈 30 道浅沟。越靠近发际线越深——束起来的人，发梢最分明
      const edge = smooth(hairlineEl(az) + 0.55, hairlineEl(az), el)
      // 几何只留 12 道大起伏做剪影（发绺的体积感），细毛流全交给贴图。
      // 两套沟槽频率接近时会互相拍出摩尔纹
      const ridge = -0.007 * Math.pow(0.5 + 0.5 * Math.cos(az * 12 + el * 2.2), 4) * (0.4 + 0.8 * edge)
      // 分缝：一侧压出一道浅沟，头发才有「从哪分开」的来处
      const part = -0.014 * Math.exp(-Math.pow((az + 0.22) / 0.055, 2)) * smooth(0.4, 0.8, el)
      // 发量不是一个常数：颅顶与后脑厚，鬓角薄，剪影才不是一个均匀的壳
      const crown = 0.02 * smooth(0.55, 1.4, el)
      const p = hairPoint(dir, 0.038 + 0.034 * smooth(-0.3, 1.2, el) + crown + wob + ridge + part)
      positions.push(p.x, p.y, p.z)
      uvs.push((i / AZ) * 3, t * 2.2)
    }
  }
  for (let i = 0; i < AZ; i += 1) {
    for (let j = 0; j < ROWS; j += 1) {
      const a = i * (ROWS + 1) + j
      const b = (i + 1) * (ROWS + 1) + j
      indices.push(a, a + 1, b, b, a + 1, b + 1)
    }
  }
  const geo = new BufferGeometry()
  geo.setAttribute('position', new BufferAttribute(new Float32Array(positions), 3))
  geo.setAttribute('uv', new BufferAttribute(new Float32Array(uvs), 2))
  geo.setIndex(indices)
  geo.computeVertexNormals()
  return geo
}

/**
 * 整头头发。造型思路：
 * 侧分，发束从分缝线出发，前段掠过额头落到太阳穴，后段绕过颅顶落到后颈与发髻。
 * 45 束（深浅两色各一半）合并成两个 Mesh，draw call 只加 2 个。
 */
function buildHair() {
  const hair = new Group()
  const strandMap = hairTexture()
  // 颜色贴图给毛色的深浅，法线贴图给发丝的高光。几何只负责剪影——
  // 想靠几何做出「一根根」，网格要密到 30 万面，不值得
  const normalMap = hairNormalTexture()
  const mapSlot = strandMap ? { map: strandMap } : {}
  if (normalMap) {
    mapSlot.normalMap = normalMap
    mapSlot.normalScale = new Vector2(1.2, 1.2)
  }
  const hairMat = mat(HAIR, { roughness: 0.52, metalness: 0.03, ...mapSlot })
  const hairDarkMat = mat(HAIR_DARK, { roughness: 0.56, metalness: 0.03, ...mapSlot })

  hair.add(new Mesh(buildScalpShell(), hairMat))


  // 低发髻：老人盘发，比披发更像「一位 72 岁的社区老人」，不像护士模特
  add(hair, new SphereGeometry(1, 34, 24), hairMat, [0, -0.2, -0.86], [0.36, 0.32, 0.28])
  // 盘发的几道收束：两道环 + 一道压在髻根，别只用一道（一道像发圈）
  add(hair, new TorusGeometry(0.29, 0.032, 8, 32), hairDarkMat, [0, -0.16, -0.68], [1, 0.84, 1])
  add(hair, new TorusGeometry(0.22, 0.028, 8, 28), hairMat, [0, -0.28, -0.98], [1, 0.9, 1])
  add(hair, new TorusGeometry(0.16, 0.024, 8, 24), hairDarkMat, [0, -0.1, -0.96], [1, 0.9, 1])
  // 髻上散出来的两缕碎发
  add(hair, new CapsuleGeometry(0.028, 0.2, 4, 8), hairMat, [0.19, -0.4, -0.76], [1, 1, 0.8], [0.3, 0, 0.4])
  add(hair, new CapsuleGeometry(0.024, 0.16, 4, 8), hairDarkMat, [-0.22, -0.38, -0.74], [1, 1, 0.8], [0.3, 0, -0.45])

  return hair
}

// ── 主体 ───────────────────────────────────────────────────────────────

export function buildAvatar(role = 'communicate') {
  const accent = PALETTES[role] || PALETTES.communicate
  const group = new Group()

  const skinMat = mat('#ffffff', { roughness: 0.58, vertexColors: true })
  const skinPlain = mat(SKIN, { roughness: 0.6 })
  const skinShade = mat(SKIN_SHADE, { roughness: 0.68 })

  const head = new Group()
  group.add(head)

  // ── 头骨 ───────────────────────────────────────────────────────────
  const skull = paintHead(sculptHead(new SphereGeometry(1, 96, 72)))
  add(head, skull, skinMat, null, [SKULL.x, SKULL.y, SKULL.z])

  // 耳：耳轮一圈、耳甲腔一块暗面、耳垂一颗球。缺了耳轮就是两片贴片
  ;[1, -1].forEach((side) => {
    const ear = new Group()
    // 耳朵探出太多，正面就成了两只「耳罩」；藏在发缘里、只露耳垂更自然
    ear.position.set(side * 0.79, -0.02, -0.05)
    ear.rotation.set(0, side * 0.3, side * 0.1)
    head.add(ear)
    add(ear, new SphereGeometry(0.145, 22, 18), skinShade, null, [0.24, 0.98, 0.72])
    add(ear, arcRing(0.1, 0.016, Math.PI * 1.5, Math.PI * 0.25), skinShade, [0, 0.012, 0.04], [0.3, 0.95, 0.6])
    add(ear, new SphereGeometry(0.062, 14, 12), mat('#c08a70', { roughness: 0.85 }), [0, -0.005, 0.045], [0.5, 1, 0.45])
    add(ear, new SphereGeometry(0.05, 12, 10), skinShade, [0, -0.1, 0.02], [0.62, 0.9, 0.55])
    // 耳孔：一个深色小点，侧脸才不至于是一块肉
    add(ear, new SphereGeometry(0.028, 10, 8), mat('#8d5f4d', { roughness: 0.9 }), [0, -0.012, 0.075], [0.55, 0.9, 0.35])
  })

  // ── 眼 ─────────────────────────────────────────────────────────────
  const eyeGeo = new SphereGeometry(0.143, 30, 24)
  const irisGeo = new SphereGeometry(0.082, 24, 18)
  const pupilGeo = new SphereGeometry(0.042, 16, 12)
  const sparkGeo = new SphereGeometry(0.026, 12, 10)
  // 眼皮脊：贴着眼球赤道的一圈细环，用来盖住眼白与脸的穿插线。
  // 试过「球冠当眼皮」，在压扁的眼球上会切出一条斜边，看起来像斜视，弃用
  const lidGeo = new TorusGeometry(0.14, 0.018, 8, 30)
  const lashGeo = new TorusGeometry(0.143, 0.008, 8, 30, Math.PI * 0.78)
  lashGeo.rotateZ(Math.PI * 0.5 - Math.PI * 0.43)

  const eyeZ = faceZ(EYE.x, EYE.y, EYE.socket + 0.035)
  const makeEye = (sign) => {
    const eye = new Group()
    const x = sign * EYE.x
    eye.position.set(x, EYE.y, eyeZ)
    // 脸是凸的，眼球不转的话两只瞳会朝鼻梁偏，看着像对眼
    eye.rotation.y = sign * 0.14
    // 眼裂压窄到 0.66：眼球露太多就成瞪眼，老人眼睑本来就松
    add(eye, eyeGeo, mat(EYE_WHITE, { roughness: 0.22 }), null, [1.0, 0.66, 0.44])
    add(eye, irisGeo, mat(IRIS, { roughness: 0.16 }), [0, 0, 0.052], [1, 1, 0.4])
    add(eye, pupilGeo, mat('#15161a', { roughness: 0.3 }), [0, 0, 0.076], [1, 1, 0.34])
    // 虹膜外圈的暗环：没有它，虹膜像贴上去的贴纸
    add(eye, new TorusGeometry(0.082, 0.005, 8, 28), mat('#392b25', { roughness: 0.45 }), [0, 0, 0.075], [1, 1, 0.7])
    add(eye, sparkGeo, mat('#ffffff', { roughness: 0.05 }), [-0.034, 0.03, 0.086])
    add(eye, sparkGeo, mat('#ffffff', { roughness: 0.12 }), [0.03, -0.026, 0.082], [0.5, 0.5, 0.5])
    // 上眼线：贴在眼皮前缘的一段弧，比一根横条像睫毛
    const lash = add(eye, lashGeo, mat(LASH, { roughness: 0.55 }), [0, -0.004, 0.074], [1, 0.9, 1])
    // 上眼皮压在眼球上缘：盖住虹膜顶部一点点，眼神才不「吊」
    add(eye, lidGeo, skinPlain, [0, 0.012, 0.016], [1, 0.86, 0.72], [0.16, 0, 0])
    // 下睑线：上了年纪下睑更明显，少了它眼睛像贴在脸上
    add(
      eye,
      arcRing(0.135, 0.006, Math.PI * 0.5, -Math.PI * 0.5),
      mat('#c68f7c', { transparent: true, opacity: 0.32, roughness: 0.9 }),
      [0, 0.006, 0.074],
      [1, 0.8, 1]
    )
    return { eye, lash }
  }
  const eyeL = makeEye(1)
  const eyeR = makeEye(-1)
  head.add(eyeL.eye, eyeR.eye)

  // ── 眉 ─────────────────────────────────────────────────────────────
  // 每边三段：主弧 + 眉尾 + 眉头，颜色略深；一整根圆环看着像画上去的
  const browY = 0.225
  const browZ = faceZ(0.285, browY, 0.03)
  // 眉峰略偏外，弧长 0.8π；两端收在同一个高度上，是「老年人的淡眉」而不是两道剑
  const browMain = arcRing(0.148, 0.035, Math.PI * 0.82, Math.PI * 0.5, 8, 24)
  const browRoots = [1, -1].map((sign) => {
    const brow = new Group()
    brow.position.set(sign * 0.285, browY, browZ)
    head.add(brow)
    // 一整片厚弧。三段拼起来会在接缝处翘起来，看着像对勾（踩过）
    add(brow, browMain, mat(BROW, { roughness: 0.66 }), null, [1.12, 0.5, 0.85], [0.14, 0, sign * 0.05])
    return brow
  })

  // ── 鼻 ─────────────────────────────────────────────────────────────
  // 鼻梁一根胶囊 + 鼻头一颗球 + 两枚鼻翼。锥体不行：锥尖朝前是个黑点
  const noseSkin = mat('#e9c2a6', { roughness: 0.62 })
  // 鼻梁：一段上窄下宽的楔子，压扁成「脊」而不是一根管
  add(head, new CapsuleGeometry(0.054, 0.22, 6, 16), noseSkin, [0, 0.03, faceZ(0, 0.03, 0.055)], [1.2, 1, 0.7], [-0.16, 0, 0])
  const noseTip = faceZ(0, -0.165, 0)
  // 鼻头：横向略宽、纵向压扁，正面看是个圆头而不是尖头
  add(head, new SphereGeometry(0.062, 24, 18), noseSkin, [0, -0.16, noseTip - 0.022], [1.32, 0.92, 0.86])
  // 鼻翼：贴着鼻头两侧，比鼻头低一点
  const alaGeo = new SphereGeometry(0.033, 16, 14)
  add(head, alaGeo, noseSkin, [0.05, -0.182, faceZ(0.05, -0.182, 0.024)], [1.1, 0.78, 0.95])
  add(head, alaGeo.clone(), noseSkin, [-0.05, -0.182, faceZ(-0.05, -0.182, 0.024)], [1.1, 0.78, 0.95])
  // 鼻底投影：没有它，鼻子在正面只读成一团肉
  add(
    head,
    new SphereGeometry(0.062, 18, 14),
    mat('#b8795f', { transparent: true, opacity: 0.22, roughness: 0.9 }),
    [0, -0.228, faceZ(0, -0.228, -0.004)],
    [1.15, 0.2, 0.3]
  )
  // 鼻孔：斜向的细缝，不用圆点——圆点在正面就是两颗痣
  const nostrilGeo = new SphereGeometry(0.011, 10, 8)
  add(head, nostrilGeo, mat('#8f6152', { roughness: 0.9 }), [0.028, -0.212, faceZ(0.028, -0.212, 0.004)], [1.5, 0.35, 0.5], [0, 0, 0.5])
  add(head, nostrilGeo.clone(), mat('#8f6152', { roughness: 0.9 }), [-0.028, -0.212, faceZ(0.028, -0.212, 0.004)], [1.5, 0.35, 0.5], [0, 0, -0.5])
  // 鼻侧不再画线：那两道会连着眼袋和法令纹在脸上围出一个「面具」。
  // 立体感交给顶点色（鼻梁两侧压暗）和鼻翼本身的体积

  // ── 嘴 ─────────────────────────────────────────────────────────────
  const mouth = new Group()
  const mouthY = -0.45
  mouth.position.set(0, mouthY, faceZ(0, mouthY, 0.006))
  head.add(mouth)

  const lipDark = mat('#ae857d', { roughness: 0.54 })
  const lipLight = mat('#b78f88', { roughness: 0.48 })
  // 口腔：闭嘴时被嘴唇完全挡住，说话时撑开
  const cavity = add(mouth, new SphereGeometry(0.09, 20, 16), mat(CAVITY, { roughness: 0.9 }), [0, -0.05, -0.062], [0.84, 0.13, 0.38])
  // 上唇：一颗压扁的球 + 中间两枚唇珠，合起来是丘比特弓
  // 上唇是一条压扁的带子。别在中间加两颗「唇珠」——在 300% 下会读成两个点
  const upperLip = add(mouth, new SphereGeometry(0.082, 22, 16), lipDark, [0, 0.014, -0.012], [1.32, 0.24, 0.3])
  // 唇线：一条极细的暗弧，比整块色带自然
  const smile = add(
    mouth,
    arcRing(0.107, 0.0038, Math.PI * 0.8, -Math.PI * 0.5),
    mat('#9d6f68', { roughness: 0.62 }),
    [0, 0.0, 0.024],
    [1, 1, 1]
  )
  const lowerLip = add(mouth, new SphereGeometry(0.062, 22, 16), lipLight, [0, -0.02, -0.012], [1.34, 0.44, 0.3])

  // ── 面部细节（皱纹 / 眼袋 / 老年斑）────────────────────────────────
  // 全部贴着脸面取点，合并成两个 Mesh：一深一褐
  const wrinkleGeos = []
  const spotGeos = []
  const push = (geo) => wrinkleGeos.push(geo)

  // 额纹：两道，中间略拱，两端收到太阳穴
  push(faceTube([[-0.3, 0.56], [-0.16, 0.585], [0, 0.59], [0.16, 0.585], [0.3, 0.56]], 0.0062))
  push(faceTube([[-0.26, 0.655], [-0.13, 0.675], [0, 0.68], [0.13, 0.675], [0.26, 0.655]], 0.0052))
  // 眉间竖纹：两道，越靠下越靠拢
  push(faceTube([[0.046, 0.34], [0.042, 0.29]], 0.0042))
  push(faceTube([[-0.046, 0.34], [-0.042, 0.29]], 0.0042))
  // 眼袋：下睑外一条弧，再补一小块极淡的暗面
  push(faceTube([[0.17, -0.09], [0.24, -0.115], [0.32, -0.11], [0.38, -0.08]], 0.0055))
  push(faceTube([[-0.17, -0.09], [-0.24, -0.115], [-0.32, -0.11], [-0.38, -0.08]], 0.0055))
  // 鱼尾纹：外眼角三道，长短不一
  push(faceTube([[0.42, 0.02], [0.47, 0.045], [0.51, 0.07]], 0.0045))
  push(faceTube([[0.43, -0.005], [0.49, -0.005], [0.54, 0.0]], 0.0042))
  push(faceTube([[0.42, -0.03], [0.47, -0.055], [0.5, -0.08]], 0.004))
  push(faceTube([[-0.42, 0.02], [-0.47, 0.045], [-0.51, 0.07]], 0.0045))
  push(faceTube([[-0.43, -0.005], [-0.49, -0.005], [-0.54, 0.0]], 0.0042))
  push(faceTube([[-0.42, -0.03], [-0.47, -0.055], [-0.5, -0.08]], 0.004))
  // 法令纹：从鼻翼绕到嘴角外侧，这条最显年龄，也最容易画歪
  push(faceTube([[0.075, -0.22], [0.115, -0.29], [0.14, -0.36], [0.15, -0.42]], 0.0075))
  push(faceTube([[-0.075, -0.22], [-0.115, -0.29], [-0.14, -0.36], [-0.15, -0.42]], 0.0075))

  // 老年斑：两三块，颜色极淡。多了像脏，少了像塑料
  spotGeos.push(place(new SphereGeometry(1, 12, 10), [0.34, -0.02, faceZ(0.34, -0.02, -0.002)], [0, 0, 0], [0.036, 0.026, 0.006]))
  spotGeos.push(place(new SphereGeometry(1, 12, 10), [-0.28, 0.36, faceZ(-0.28, 0.36, -0.002)], [0, 0, 0], [0.022, 0.018, 0.005]))
  spotGeos.push(place(new SphereGeometry(1, 12, 10), [0.12, -0.66, faceZ(0.12, -0.66, -0.002)], [0, 0, 0], [0.018, 0.014, 0.005]))

  const wrinkleMat = mat('#c68b72', { transparent: true, opacity: 0.34, roughness: 0.95 })
  const wrinkles = new Mesh(mergeGeos(wrinkleGeos), wrinkleMat)
  wrinkles.renderOrder = 2
  head.add(wrinkles)
  const spots = new Mesh(mergeGeos(spotGeos), mat('#c49a80', { transparent: true, opacity: 0.42, roughness: 0.95 }))
  spots.renderOrder = 2
  head.add(spots)

  // ── 头发 ───────────────────────────────────────────────────────────
  head.add(buildHair())

  // ── 颈与肩 ─────────────────────────────────────────────────────────
  const body = new Group()
  group.add(body)
  // 颈：从下颌下方一直到衣领。上细下粗，纯圆柱会像一根管子
  // 颈：上端一直伸进下颌内部，接口藏在颌下，正面就看不出那道平切的边
  // 颈：真人颈宽约头宽的一半（头宽 1.62 → 半径 0.4 上下）。0.23 是一根管子
  const neckProfile = [
    [0.27, -0.8],
    [0.31, -0.9],
    [0.35, -1.0],
    [0.38, -1.1],
    [0.41, -1.2],
    [0.43, -1.32]
  ].map(([r, y]) => new Vector2(r, y))
  add(body, new LatheGeometry(neckProfile, 30), skinShade, [0, 0, 0.02])
  // 颌下阴影已经由顶点色在下颌压暗，别再放一块半透明球——
  // 下颌本来就窄，球会从两侧伸出去，看起来像脖子上套了个圈（踩过）


  // 大褂胸廓：LatheGeometry 旋出斜肩。所有贴在胸前的零件都用 bustZ() 算深度
  const coatMat = mat(COAT, { roughness: 0.88, side: DoubleSide })
  add(body, new LatheGeometry(BUST_PROFILE.map(([r, y]) => new Vector2(r, y)), 56), coatMat)

  // 衣领：立起来的一圈布，比「一圈红项圈」像白大褂。领口镶一道细边
  add(body, new CylinderGeometry(0.38, 0.44, 0.17, 40, 1, true), coatMat, [0, -1.34, 0.02], [1, 1, 1])
  // 领口的滚边用角色色，但只留 0.008 粗：粗一档就是项圈，角色色只剩这一处暗示
  add(body, new TorusGeometry(0.444, 0.008, 8, 44), mat(accent, { roughness: 0.7 }), [0, -1.42, 0.02], [1, 0.94, 1], [Math.PI * 0.5, 0, 0])

  // 前襟：两片翻领 + 中间一道点缀色的 V。都用 coatRibbon 贴着胸廓铺，
  // 方盒会在圆锥面上端悬空，3/4 侧看像胸口挂了张卡片（踩过）
  const lapelPath = [
    [0.3, -1.36],
    [0.31, -1.48],
    [0.28, -1.62],
    [0.21, -1.8],
    [0.13, -1.98]
  ]
  const lapelPathL = lapelPath.map(([x, y]) => [x, y])
  const lapelPathR = lapelPath.map(([x, y]) => [-x, y])
  add(body, coatRibbon(lapelPathL, 0.1, 0.007), mat('#e8f0f7', { roughness: 0.85, side: DoubleSide }))
  add(body, coatRibbon(lapelPathR, 0.1, 0.007), mat('#e8f0f7', { roughness: 0.85, side: DoubleSide }))
  // 开襟只留一道很淡的阴影缝，不再用点缀色画一个 V：
  // 红白对比在 150px 下会读成一个「鸟形 logo」，完全不像白大褂（踩过）
  add(body, coatRibbon([[0.26, -1.34], [0.13, -1.52], [0.0, -1.7]], 0.018, 0.01), mat('#c9d6e2', { roughness: 0.9, side: DoubleSide }))
  add(body, coatRibbon([[-0.26, -1.34], [-0.13, -1.52], [0.0, -1.7]], 0.018, 0.01), mat('#c9d6e2', { roughness: 0.9, side: DoubleSide }))

  // 听诊器：从颈根两侧垂下、在胸骨处合流，再斜挂到左胸的听头。
  // 一根圆环当听诊器会被读成项链，必须有分叉和听头
  const tubeMat = mat('#42505f', { roughness: 0.55 })
  const stethPath = (sx) => [
    new Vector3(sx * 0.3, -1.34, bustZ(sx * 0.3, -1.34, -0.015)),
    new Vector3(sx * 0.3, -1.42, bustZ(sx * 0.3, -1.42, -0.025)),
    new Vector3(sx * 0.27, -1.58, bustZ(sx * 0.27, -1.58, -0.025)),
    new Vector3(sx * 0.1, -1.72, bustZ(sx * 0.1, -1.72, -0.025))
  ]
  add(body, tubeAlong(stethPath(1), 0.019, 18, 6), tubeMat)
  add(body, tubeAlong(stethPath(-1), 0.019, 18, 6), tubeMat)
  add(body, tubeAlong([
    new Vector3(0.07, -1.72, bustZ(0.07, -1.72, -0.025)),
    new Vector3(-0.06, -1.8, bustZ(-0.06, -1.8, -0.025)),
    new Vector3(-0.2, -1.86, bustZ(-0.2, -1.86, -0.025))
  ], 0.018, 16, 6), tubeMat)
  // 听头：金属片贴在胸壁上，朝向斜下
  const chestZ = bustZ(-0.3, -1.9, -0.02)
  add(body, new CylinderGeometry(0.07, 0.066, 0.024, 24), mat('#a8b4c0', { roughness: 0.32, metalness: 0.55 }), [-0.3, -1.9, chestZ], [1, 1, 1], [Math.PI * 0.5, 0.28, 0])
  add(body, new TorusGeometry(0.07, 0.009, 8, 26), mat('#7d8b99', { roughness: 0.4, metalness: 0.4 }), [-0.3, -1.9, chestZ + 0.014], [1, 1, 1], [0.2, 0, 0])

  return {
    group,
    head,
    body,
    eyes: [
      { group: eyeL.eye, lash: eyeL.lash },
      { group: eyeR.eye, lash: eyeR.lash }
    ],
    brows: browRoots,
    browY,
    mouth: { group: mouth, cavity, smile, upperLip, lowerLip }
  }
}

/**
 * 把「张嘴量 / 嘴角宽度 / 眨眼」落到模型上（纯函数，不碰渲染器）。
 *
 * 张嘴是四个部件同时动：口腔撑开、唇线抬起、上唇微提、下唇下沉。只缩放嘴皮不开口腔，
 * 说话时会像在咬嘴唇。`speak=false` 一律闭嘴——云端 TTS 停了 level 还在衰减，
 * 不强制闭嘴的话嘴会一直动。
 */
export function poseAvatar(model, { level = 0, wide = 0, blink = 0, speak = false, browLift = 0, lean = 0 } = {}) {
  if (!model?.mouth) return
  const open = speak ? Math.min(1, 0.1 + level * 1.7) : 0
  const { cavity, smile, upperLip, lowerLip } = model.mouth

  cavity.scale.set(0.84 + wide * 0.1, 0.13 + open * 1.2, 0.38)
  cavity.position.y = -0.05 - open * 0.012

  smile.position.y = open * 0.014
  smile.scale.set(1 + wide * 0.08, 1, 1)

  upperLip.position.y = 0.018 + open * 0.012
  lowerLip.position.y = -0.018 - open * 0.066
  lowerLip.scale.set(1.42 + wide * 0.1, 0.44 + open * 0.18, 0.55)

  const shut = 1 - Math.min(1, Math.max(0, blink)) * 0.92
  model.eyes.forEach(({ group }) => {
    group.scale.y = shut
  })

  // 抬眉与低头也放这里：调用方不该知道眉毛的基准高度是多少
  model.brows.forEach((brow) => {
    brow.position.y = model.browY + browLift + (speak ? level * 0.006 : 0)
  })
  model.head.rotation.x = 0.045 + lean - (speak ? level * 0.03 : 0)
}
