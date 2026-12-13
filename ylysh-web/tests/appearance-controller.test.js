import { describe, expect, it } from 'vitest'
import { Group, Mesh, MeshStandardMaterial } from 'three'
import {
  APPEARANCE_PRESETS,
  AppearanceController,
  DEFAULT_APPEARANCE,
  HAIR_STYLES
} from '../src/three/guardianTwin/appearanceController'

/** 按 guardian-b 的真实网格名构造一个最小模型：头 / 身 / 两层头发 / 服装 / 鞋 */
function createModel() {
  const root = new Group()
  const names = ['Head_Mesh', 'Body_Mesh', 'avaturn_hair_0', 'avaturn_hair_1', 'avaturn_look_0', 'avaturn_shoes_0']
  names.forEach((name) => {
    const mesh = new Mesh(undefined, new MeshStandardMaterial({ color: 0xffffff }))
    mesh.name = name
    root.add(mesh)
  })
  return root
}

describe('外观控制器', () => {
  it('按真实网格名收集外观槽位', () => {
    const ctl = new AppearanceController(createModel())
    expect(ctl.availableGroups).toEqual(['skin', 'hair', 'outfit', 'shoes'])
    expect(ctl.getState().skin).toBe(DEFAULT_APPEARANCE.skin)
  })

  it('肤色 / 发色 / 服装以材质乘子方式生效，互不串色', () => {
    const model = createModel()
    const ctl = new AppearanceController(model)
    ctl.apply({ skin: '#ff0000', hair: '#00ff00', outfit: '#0000ff' })
    const colorOf = (name) => model.getObjectByName(name).material.color
    expect(colorOf('Head_Mesh').r).toBeCloseTo(1)
    expect(colorOf('Head_Mesh').g).toBeCloseTo(0)
    expect(colorOf('avaturn_hair_0').g).toBeCloseTo(1)
    expect(colorOf('avaturn_look_0').b).toBeCloseTo(1)
  })

  it('发型切换只改 visible，不动其它分组的显隐', () => {
    const model = createModel()
    const ctl = new AppearanceController(model)
    ctl.apply({ hairStyle: 'none' })
    expect(model.getObjectByName('avaturn_hair_0').visible).toBe(false)
    expect(model.getObjectByName('avaturn_hair_1').visible).toBe(false)
    expect(model.getObjectByName('Head_Mesh').visible).toBe(true)
    ctl.apply({ hairStyle: 'light' })
    expect(model.getObjectByName('avaturn_hair_0').visible).toBe(true)
    expect(model.getObjectByName('avaturn_hair_1').visible).toBe(false)
  })

  it('身高体重整体缩放，并拒绝越界与非法值', () => {
    const model = createModel()
    const ctl = new AppearanceController(model)
    ctl.apply({ height: 1.05, build: 1.02 })
    expect(model.scale.y).toBeCloseTo(1.05)
    expect(model.scale.x).toBeCloseTo(1.05 * 1.02)
    ctl.apply({ height: 3, build: Number.NaN })
    // 越界值被夹到 1.1，非法值保持上一次结果
    expect(model.scale.y).toBeCloseTo(1.1)
    expect(model.scale.x).toBeCloseTo(1.1 * 1.02)
  })

  it('reset 回到默认外观', () => {
    const model = createModel()
    const ctl = new AppearanceController(model)
    ctl.apply({ skin: '#ffe6d5', hairStyle: 'none', height: 1.08 })
    ctl.reset()
    expect(ctl.getState()).toMatchObject(DEFAULT_APPEARANCE)
    expect(model.getObjectByName('avaturn_hair_0').visible).toBe(true)
  })

  it('预设与发型清单包含原色兜底项', () => {
    ;['skin', 'hair', 'outfit'].forEach((key) => {
      expect(APPEARANCE_PRESETS[key][0].color).toBe('#ffffff')
    })
    expect(HAIR_STYLES[0].key).toBe('full')
  })
})