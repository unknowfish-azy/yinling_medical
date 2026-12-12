// @vitest-environment happy-dom
/**
 * 光照 / 阴影 / PBR 配置测试。
 *
 * 覆盖：
 *   1. lighting 扩展块的默认值与逐层合并；
 *   2. 结构校验能拦住类型不对的 shadow / fills，同时不误伤现有的 lights / stage；
 *   3. EnvironmentController 按配置创建多方向补光、开启投影并设置阴影贴图参数；
 *   4. 关闭阴影时主灯不投影。
 */
import { describe, it, expect } from 'vitest'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { EnvironmentController, normalizeLighting } from '../src/three/guardianTwin/environmentController'
import {
  DEFAULT_SCENE_CONFIG,
  normalizeSceneConfig,
  validateSceneConfig
} from '../src/three/guardianTwin/sceneConfig'

describe('lighting 配置归一化', () => {
  it('缺省时补齐阴影 / 环境贴图 / 曝光默认值', () => {
    const lighting = normalizeLighting(null)
    expect(lighting.exposure).toBe(1)
    expect(lighting.environment).toMatchObject({ enabled: true, intensity: 0.6, anisotropy: 4 })
    expect(lighting.shadow).toMatchObject({ enabled: true, mapSize: 2048 })
    expect(lighting.shadow.camera).toMatchObject({ left: -3, right: 3, near: 0.5, far: 12 })
    expect(lighting.fills).toEqual([])
  })

  it('只写部分字段时保留其余默认值', () => {
    const lighting = normalizeLighting({
      exposure: 1.2,
      shadow: { mapSize: 1024, camera: { top: 5 } },
      fills: [{ type: 'directional', intensity: 0.4 }]
    })
    expect(lighting.exposure).toBe(1.2)
    expect(lighting.shadow.mapSize).toBe(1024)
    expect(lighting.shadow.camera.top).toBe(5)
    expect(lighting.shadow.camera.bottom).toBe(-1)
    expect(lighting.environment.intensity).toBe(0.6)
    expect(lighting.fills).toHaveLength(1)
  })

  it('场景配置合并时 lighting 逐层覆盖，不整体替换', () => {
    const merged = normalizeSceneConfig({
      version: 1,
      scenes: { home: { lighting: { shadow: { mapSize: 1024 } } } }
    })
    const lighting = merged.scenes.home.lighting
    expect(lighting.shadow.mapSize).toBe(1024)
    // 未写的字段来自内置默认，而不是被整体丢弃
    expect(lighting.shadow.bias).toBe(DEFAULT_SCENE_CONFIG.scenes.home.lighting.shadow.bias)
    expect(lighting.environment.intensity).toBe(
      DEFAULT_SCENE_CONFIG.scenes.home.lighting.environment.intensity
    )
    expect(lighting.fills.length).toBe(DEFAULT_SCENE_CONFIG.scenes.home.lighting.fills.length)
  })
})

describe('lighting 结构校验', () => {
  const raw = JSON.parse(
    readFileSync(resolve(process.cwd(), 'public/digital-human/scene-config.json'), 'utf-8')
  )

  it('public 配置里的 lighting 通过校验，原有 lights / stage 断言不受影响', () => {
    const result = validateSceneConfig(raw)
    expect(result.ok).toBe(true)
    expect(raw.scenes.home.lights).toHaveLength(4)
    expect(raw.scenes.home.lighting.shadow.mapSize).toBe(2048)
    expect(raw.scenes.showcase.lighting.fills.length).toBeGreaterThan(0)
  })

  it('shadow 字段类型不对时给出结构化错误', () => {
    const bad = {
      version: 1,
      scenes: {
        home: {
          background: '#fff',
          lights: [],
          stage: [],
          lighting: { shadow: { mapSize: 'big' }, fills: [{ type: 'spot', intensity: 1 }] }
        }
      }
    }
    const result = validateSceneConfig(bad)
    expect(result.ok).toBe(false)
    expect(result.errors.map((item) => item.path)).toEqual(
      expect.arrayContaining(['$.scenes.home.lighting.shadow.mapSize', '$.scenes.home.lighting.fills[0].type'])
    )
  })
})

describe('EnvironmentController 光照与阴影', () => {
  it('home 场景：4 盏主灯 + 2 盏补光，主灯投影且贴图 2048', () => {
    const env = new EnvironmentController()
    env.setMode('home', null)

    const lights = env.scene.children.filter((child) => child.isLight)
    expect(lights).toHaveLength(6)

    const key = lights.find((light) => light.name === 'key')
    expect(key.isDirectionalLight).toBe(true)
    expect(key.castShadow).toBe(true)
    expect(key.shadow.mapSize.x).toBe(2048)
    expect(key.shadow.radius).toBe(3)
    expect(key.shadow.normalBias).toBeCloseTo(0.02, 5)
    expect(key.shadow.camera.top).toBe(4)

    // 补光只补亮暗部，不投影，避免阴影贴图翻倍
    const fills = lights.filter((light) => light.name.startsWith('fill-'))
    expect(fills).toHaveLength(2)
    fills.forEach((light) => expect(light.castShadow).toBe(false))

    // 地面接收阴影，人物阴影才有落点
    const floor = env.group.children.find((item) => item.isMesh)
    expect(floor.receiveShadow).toBe(true)
    env.dispose()
  })

  it('showcase 场景：暗底加 3 盏补光，曝光由配置决定', () => {
    const env = new EnvironmentController()
    env.setMode('showcase', null)

    const lights = env.scene.children.filter((child) => child.isLight)
    expect(lights).toHaveLength(6)
    expect(env.lighting.exposure).toBeCloseTo(DEFAULT_SCENE_CONFIG.scenes.showcase.lighting.exposure, 5)
    expect(env.lighting.environment.intensity).toBeCloseTo(
      DEFAULT_SCENE_CONFIG.scenes.showcase.lighting.environment.intensity,
      5
    )
    env.dispose()
  })

  it('配置关闭阴影后主灯不投影', () => {
    const env = new EnvironmentController()
    env.setMode('home', {
      background: '#f3ece2',
      lights: [{ type: 'directional', name: 'key', color: '#ffffff', intensity: 1, castShadow: true }],
      stage: [],
      lighting: { shadow: { enabled: false } }
    })

    const key = env.scene.children.find((child) => child.isLight && child.name === 'key')
    expect(key.castShadow).toBe(false)
    env.dispose()
  })

  it('没有 renderer 时环境贴图安全跳过', () => {
    const env = new EnvironmentController()
    env.setMode('home', null)
    expect(env.applyEnvironment(null)).toBeNull()
    expect(env.scene.environment).toBeNull()
    env.dispose()
  })
})