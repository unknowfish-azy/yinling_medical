// @vitest-environment happy-dom
/**
 * P1 效果层单测。
 *
 * 覆盖：
 *   1. material-xray：材质替换 / 还原 / opacity 夹紧；
 *   2. particle：档位数量上限 / 粒子推进回卷 / 释放；
 *   3. annotation：HTML 叠加层定位 / 数据更新 / 拾取；
 *   4. section：单平面剖切 / 参数调整 / 释放恢复；
 *   5. timeline：时刻读写委托 / 键盘控制；
 *   6. roam：碰撞盒与可通行过滤 / orbit 目标平移。
 */
import { describe, it, expect, vi } from 'vitest'
import * as THREE from 'three'
import {
  ANNOTATION_TYPE,
  EffectRegistry,
  PARTICLE_TIER_COUNTS,
  ROAM_TYPE,
  SECTION_TYPE,
  TIMELINE_TYPE,
  createAnnotationEffect,
  createMaterialXrayEffect,
  createParticleEffect,
  createRoamEffect,
  createSectionEffect,
  createTimelineEffect,
  installDefaultEffects
} from '../src/three/guardianTwin/effects'

function makeMesh() {
  const mesh = new THREE.Mesh(
    new THREE.BufferGeometry(),
    new THREE.MeshBasicMaterial({ color: '#123456' })
  )
  return mesh
}

function makeContainer() {
  const container = document.createElement('div')
  Object.defineProperty(container, 'clientWidth', { value: 800, configurable: true })
  Object.defineProperty(container, 'clientHeight', { value: 600, configurable: true })
  document.body.appendChild(container)
  return container
}

function makeCamera() {
  const camera = new THREE.PerspectiveCamera(75, 800 / 600, 0.1, 100)
  camera.position.set(0, 0, 5)
  camera.updateProjectionMatrix()
  camera.updateMatrixWorld(true)
  return camera
}

describe('material-xray（P1 技术示意材质）', () => {
  it('替换目标网格材质并在 dispose 时还原', () => {
    const mesh = makeMesh()
    const original = mesh.material
    const effect = createMaterialXrayEffect({}, { targets: [mesh] })
    expect(mesh.material).toBe(effect.material)
    expect(mesh.material.transparent).toBe(true)
    expect(mesh.material.opacity).toBeCloseTo(0.35)
    effect.dispose()
    expect(mesh.material).toBe(original)
  })

  it('opacity 越界夹紧到 [0,1]', () => {
    const effect = createMaterialXrayEffect({}, { opacity: 4 })
    expect(effect.opacity).toBe(1)
    effect.dispose()
    const low = createMaterialXrayEffect({}, { opacity: -2 })
    expect(low.opacity).toBe(0)
    low.dispose()
  })

  it('targets 缺省时遍历 context.root 的全部网格', () => {
    const root = new THREE.Group()
    const a = makeMesh()
    const b = makeMesh()
    root.add(a, b)
    const effect = createMaterialXrayEffect({ root }, {})
    expect(effect.swapped).toHaveLength(2)
    effect.dispose()
    expect(a.material).not.toBe(effect.material)
  })
})

describe('particle（P1 粒子特效）', () => {
  it('粒子数量按档位夹紧，low 档为 0 且不创建 Points', () => {
    const low = createParticleEffect({ tier: 'low' }, { count: 500 })
    expect(low.count).toBe(PARTICLE_TIER_COUNTS.low)
    expect(low.points).toBeNull()
    low.dispose()

    const medium = createParticleEffect({ tier: 'medium' }, { count: 500 })
    expect(medium.count).toBe(PARTICLE_TIER_COUNTS.medium)
    medium.dispose()

    const high = createParticleEffect({ tier: 'high' }, { count: 5000 })
    expect(high.count).toBe(PARTICLE_TIER_COUNTS.high)
    high.dispose()
  })

  it('update 推进粒子上升，越顶回卷', () => {
    const effect = createParticleEffect({ tier: 'high' }, { count: 10 })
    const before = effect.positions[1]
    effect.update(0.016)
    // 上升或回卷到范围下限，均属合法结果
    expect(effect.positions[1]).not.toBeNaN()
    expect(effect.positions[1]).not.toBe(before)
    effect.dispose()
  })

  it('dispose 释放几何与材质并移出 holder', () => {
    const holder = new THREE.Group()
    const effect = createParticleEffect({ tier: 'high', root: holder }, { count: 5 })
    const geometry = effect.geometry
    const material = effect.material
    effect.dispose()
    expect(holder.children).toHaveLength(0)
    expect(geometry.attributes.position).toBeDefined()
    expect(material).toBeDefined()
  })
})

describe('annotation（P1 HTML 标注层）', () => {
  it('缺少 camera / container 时抛错，由注册表降级为 failed', () => {
    const registry = new EffectRegistry({ tier: 'high' })
    installDefaultEffects(registry)
    expect(() => createAnnotationEffect({}, {})).toThrow(/camera/)
    expect(registry.mount(ANNOTATION_TYPE, { annotations: [] })).toBe('failed')
  })

  it('标注投影到屏幕坐标并可点击拾取', () => {
    const container = makeContainer()
    const camera = makeCamera()
    const effect = createAnnotationEffect(
      { camera, container },
      { annotations: [{ id: 'a1', position: [0, 0, 0], text: '温度 36.5' }] }
    )
    effect.update()
    const el = effect.items[0].el
    expect(el.style.left).toMatch(/px$/)
    expect(el.style.top).toMatch(/px$/)

    const hit = effect.pick(null, new THREE.Vector3(0, 0, 0))
    expect(hit?.id).toBe('a1')
    expect(hit?.text).toBe('温度 36.5')
    expect(effect.pick(null, new THREE.Vector3(9, 9, 9))).toBeNull()

    effect.dispose()
    container.remove()
  })

  it('setData 接受 { annotations } 全量更新', () => {
    const container = makeContainer()
    const camera = makeCamera()
    const effect = createAnnotationEffect({ camera, container }, { annotations: [] })
    expect(effect.setData({ annotations: [{ id: 'x', position: [1, 2, 3], text: '热点' }] })).toBe(true)
    expect(effect.items).toHaveLength(1)
    expect(effect.setData({})).toBe(false)
    effect.dispose()
    container.remove()
  })
})

describe('section（P1 单平面剖切）', () => {
  it('缺少 renderer 时抛错', () => {
    expect(() => createSectionEffect({}, {})).toThrow(/renderer/)
  })

  it('启用局部裁剪并可通过 setPlane 调整，dispose 恢复原配置', () => {
    const renderer = {
      localClippingEnabled: false,
      clippingPlanes: null
    }
    const effect = createSectionEffect({ renderer }, {})
    expect(renderer.localClippingEnabled).toBe(true)
    expect(renderer.clippingPlanes).toHaveLength(1)
    expect(effect.getPlane().normal).toEqual([0, -1, 0])

    effect.setPlane([1, 0, 0], 0.5)
    expect(effect.getPlane()).toEqual({ normal: [1, 0, 0], constant: 0.5 })

    effect.dispose()
    expect(renderer.clippingPlanes).toBeNull()
    expect(renderer.localClippingEnabled).toBe(false)
  })
})

describe('timeline（P1 统一时序回放）', () => {
  function makeController(duration = 10) {
    return {
      clock: 0,
      playing: false,
      duration,
      getTime() { return this.clock },
      setTime(t) { this.clock = Math.min(Math.max(t, 0), duration); return { t: this.clock } },
      play() { this.playing = true; return true },
      pause() { this.playing = false; return false },
      status() { return { channel: { duration } } }
    }
  }

  it('缺少带 getTime/setTime 的控制器时抛错', () => {
    expect(() => createTimelineEffect({ runtime: {} }, {})).toThrow(/getTime/)
  })

  it('时刻读写委托给控制器', () => {
    const controller = makeController()
    const effect = createTimelineEffect({ runtime: controller }, {})
    expect(effect.getTime()).toBe(0)
    effect.setTime(4)
    expect(controller.clock).toBe(4)
    effect.dispose()
  })

  it('键盘控制：空格切换播放、方向键步进', () => {
    const handlers = {}
    const dom = {
      addEventListener: vi.fn((type, fn) => { handlers[type] = fn }),
      removeEventListener: vi.fn()
    }
    const controller = makeController()
    const effect = createTimelineEffect({ runtime: controller, dom }, {})
    expect(handlers.keydown).toBeTruthy()

    handlers.keydown({ key: ' ', target: {}, preventDefault: vi.fn() })
    expect(controller.playing).toBe(true)
    handlers.keydown({ key: ' ', target: {}, preventDefault: vi.fn() })
    expect(controller.playing).toBe(false)

    // 步长缺省为 duration 的 5%（0.5s）
    handlers.keydown({ key: 'ArrowRight', target: {}, preventDefault: vi.fn() })
    expect(controller.clock).toBeCloseTo(0.5)
    handlers.keydown({ key: 'Home', target: {}, preventDefault: vi.fn() })
    expect(controller.clock).toBe(0)

    effect.dispose()
    expect(dom.removeEventListener).toHaveBeenCalled()
  })
})

describe('roam（P1 键盘自由漫游）', () => {
  it('缺少 camera 时抛错', () => {
    expect(() => createRoamEffect({}, {})).toThrow(/camera/)
  })

  it('包围盒外候选点被拦截，位置不变', () => {
    const camera = makeCamera()
    const bounds = new THREE.Box3(new THREE.Vector3(-0.1, -0.1, -0.1), new THREE.Vector3(0.1, 0.1, 0.1))
    const effect = createRoamEffect({ camera }, { bounds })
    const before = camera.position.clone()
    effect.keys.add('KeyW')
    effect.update(0.5)
    expect(camera.position.toArray()).toEqual(before.toArray())
  })

  it('isWalkable 返回 false 时丢弃位移', () => {
    const camera = makeCamera()
    const effect = createRoamEffect({ camera }, { isWalkable: () => false })
    const before = camera.position.clone()
    effect.keys.add('KeyW')
    effect.update(0.5)
    expect(camera.position.toArray()).toEqual(before.toArray())
  })

  it('可通行时移动相机；注入 orbit 时平移其 target', () => {
    const camera = makeCamera()
    const effect = createRoamEffect({ camera }, { speed: 2 })
    const before = camera.position.clone()
    effect.keys.add('KeyW')
    effect.update(0.5)
    expect(camera.position.distanceTo(before)).toBeGreaterThan(0)
    effect.dispose()

    const camera2 = makeCamera()
    const orbit = { target: new THREE.Vector3(0, 0, 0) }
    const withOrbit = createRoamEffect({ camera: camera2, orbit }, { speed: 2 })
    withOrbit.keys.add('KeyW')
    withOrbit.update(0.5)
    expect(orbit.target.length()).toBeGreaterThan(0)
    expect(camera2.position.equals(makeCamera().position)).toBe(true)
    withOrbit.dispose()
  })
})

describe('注册表集成（P1 登记与档位裁决）', () => {
  it('内置六个 P1 效果；roam 在 low 档被跳过', () => {
    const registry = new EffectRegistry({ tier: 'low' })
    installDefaultEffects(registry)
    for (const type of ['material-xray', 'particle', 'annotation', 'section', TIMELINE_TYPE, ROAM_TYPE]) {
      expect(registry.has(type)).toBe(true)
    }
    expect(registry.mount(ROAM_TYPE, {})).toBe('skipped')
  })

  it('timeline 挂载成功且可用', () => {
    const controller = {
      clock: 0,
      playing: false,
      getTime() { return this.clock },
      setTime(t) { this.clock = t; return { t } },
      play() { this.playing = true },
      pause() { this.playing = false }
    }
    const registry = new EffectRegistry({ tier: 'high' })
    installDefaultEffects(registry)
    registry.setContext({ runtime: controller })
    const state = registry.mount(TIMELINE_TYPE, { keyboard: false, step: 1 })
    expect(state).toBe('active')
    // 关闭后回到 registered，不再出现在 status 汇总中（可单独开关）
    registry.unmount(TIMELINE_TYPE)
    expect(registry.status().find((item) => item.type === TIMELINE_TYPE)).toBeUndefined()
  })
})
