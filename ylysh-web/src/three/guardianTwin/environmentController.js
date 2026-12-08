import {
  AmbientLight,
  CircleGeometry,
  Color,
  DirectionalLight,
  Group,
  HemisphereLight,
  Mesh,
  MeshStandardMaterial,
  PointLight,
  Scene
} from 'three'

const HOME_BG = new Color(0xf3ece2)
const SHOWCASE_BG = new Color(0x1d232a)

/**
 * 场景环境：home（家庭陪伴）/ showcase（独立展示）。
 *
 * 两者是不同的 Scene 配置（灯光、地面、背景、轮廓光），不是换背景色。
 * 家庭场景走暖光低饱和，避免老年用户视觉疲劳；展示场景走暗底 + 轮廓光，
 * 方便验收时看模型边缘与比例。
 */
export class EnvironmentController {
  constructor() {
    this.scene = new Scene()
    this.group = new Group()
    this.scene.add(this.group)
    this.mode = null
    this.t = 0
  }

  setMode(mode) {
    if (this.mode === mode) return
    this.mode = mode
    this.clear()
    if (mode === 'home') this.buildHome()
    else this.buildShowcase()
  }

  clear() {
    this.group.clear()
    this.scene.children
      .filter((child) => child.isLight)
      .forEach((light) => this.scene.remove(light))
    this.scene.background = null
    this.scene.fog = null
  }

  buildHome() {
    // 家庭场景：暖色底 + 暖光，避免老年用户视觉疲劳
    this.scene.background = HOME_BG
    this.scene.add(new HemisphereLight(0xfff4e6, 0x9fb3a8, 0.75))
    this.scene.add(new AmbientLight(0xffffff, 0.18))

    const key = new DirectionalLight(0xffe8c8, 2.2)
    key.position.set(2.4, 3.2, 2.6)
    this.scene.add(key)

    const window = new PointLight(0xfff0d8, 12, 6)
    window.position.set(-1.8, 1.6, -0.6)
    this.scene.add(window)

    this.addFloor(0xe8ddd0)
    this.addBackdrop(0xf6efe6)
    this.addPlant()
    this.addStool()
  }

  buildShowcase() {
    // 展示场景：暗底 + 轮廓光，验收时能看清角色边缘与比例
    this.scene.background = SHOWCASE_BG
    this.scene.add(new HemisphereLight(0xdfe9ff, 0x2a2f36, 0.45))
    this.scene.add(new AmbientLight(0xffffff, 0.1))

    const key = new DirectionalLight(0xffffff, 2.6)
    key.position.set(1.8, 3.0, 2.4)
    this.scene.add(key)

    // 轮廓光：从后上方打，验收时能看清肩膀与头部边缘
    const rim = new DirectionalLight(0x9fd8ff, 1.6)
    rim.position.set(-1.6, 2.6, -2.2)
    this.scene.add(rim)

    this.addFloor(0x2b3138)
    this.addPedestal()
  }

  addFloor(color) {
    const floor = new Mesh(
      new CircleGeometry(3.2, 48),
      new MeshStandardMaterial({ color, roughness: 0.95, metalness: 0 })
    )
    floor.rotation.x = -Math.PI / 2
    floor.position.y = 0
    this.group.add(floor)
  }

  /** 家庭场景的沙发背墙：一块大面积柔色板，给角色一个「家」的参照 */
  addBackdrop(color) {
    const wall = new Mesh(
      new CircleGeometry(2.6, 40),
      new MeshStandardMaterial({ color, roughness: 1, metalness: 0, side: 2 })
    )
    wall.position.set(0, 1.1, -1.9)
    this.group.add(wall)
  }

  addPedestal() {
    const base = new Mesh(
      new CircleGeometry(0.62, 40),
      new MeshStandardMaterial({ color: 0x3a424b, roughness: 0.6, metalness: 0.2 })
    )
    base.rotation.x = -Math.PI / 2
    base.position.y = 0.005
    this.group.add(base)
  }

  addPlant() {
    const pot = new Mesh(
      new CircleGeometry(0.12, 20),
      new MeshStandardMaterial({ color: 0xb07a52, roughness: 0.9 })
    )
    pot.position.set(-1.15, 0.001, -0.9)
    const crown = new Mesh(
      new CircleGeometry(0.22, 20),
      new MeshStandardMaterial({ color: 0x5f8f6a, roughness: 0.95 })
    )
    crown.position.set(-1.15, 0.42, -0.9)
    this.group.add(pot, crown)
  }

  addStool() {
    const seat = new Mesh(
      new CircleGeometry(0.2, 24),
      new MeshStandardMaterial({ color: 0xc8a074, roughness: 0.85 })
    )
    seat.position.set(1.0, 0.34, -0.7)
    this.group.add(seat)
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
  }
}
