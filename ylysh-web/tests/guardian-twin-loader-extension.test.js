/**
 * modelLoader 扩展骨架 · 结构与生命周期验证。
 *
 * 只验证「骨架能加载、能初始化、能卸载、扩展点契约生效」，
 * 不验证具体加载逻辑（骨架按约定为空实现）。
 */
import { describe, expect, it, vi } from 'vitest'
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { dirname, resolve } from 'node:path'

import {
  createLoaderExtension,
  LoaderExtension,
  LoaderEventBus,
  LifecycleManager,
  ParserRegistry,
  ResourceRegistry,
  createVrmParser,
  createGlbParser,
  mergeLoaderConfig,
  defaultLoaderConfig,
  LOADER_EVENTS,
  NOT_IMPLEMENTED
} from '../src/three/guardianTwin/loader/index.js'

const here = dirname(fileURLToPath(import.meta.url))
const manifestPath = resolve(here, '../src/three/guardianTwin/loader/manifest/loader.manifest.json')

describe('LoaderExtension 装配', () => {
  it('可加载并初始化，默认扩展登记到位', async () => {
    const ext = createLoaderExtension({ url: '/models/guardian/guardian-companion.vrm' })
    await ext.init()

    expect(ext.lifecycle.isReady()).toBe(true)
    expect(ext.parsers.get('vrm')).toBeTruthy()
    expect(ext.parsers.get('glb')).toBeTruthy()
    expect(ext.getContext().config.enableVrm).toBe(true)
    await ext.dispose()
  })

  it('初始化与卸载按顺序派发事件', async () => {
    const ext = createLoaderExtension()
    const seen = []
    Object.values(LOADER_EVENTS).forEach((e) => ext.bus.on(e, (p) => seen.push([e, p.phase])))
    await ext.init()
    await ext.dispose()

    expect(seen.map(([e]) => e)).toEqual(
      expect.arrayContaining([
        LOADER_EVENTS.BEFORE_INIT,
        LOADER_EVENTS.AFTER_INIT,
        LOADER_EVENTS.BEFORE_DISPOSE,
        LOADER_EVENTS.AFTER_DISPOSE
      ])
    )
  })

  it('卸载后再次初始化被拒绝', async () => {
    const ext = createLoaderExtension()
    await ext.init()
    await ext.dispose()
    await expect(ext.init()).rejects.toMatchObject({ code: 'TWIN_LOADER_DISPOSED' })
  })
})

describe('扩展 register / unregister 契约', () => {
  it('同名扩展重复注册被拒绝', () => {
    const bus = new LoaderEventBus()
    const lc = new LifecycleManager(bus)
    const hook = { kind: 'hook', name: 'demo' }
    lc.register(hook)
    expect(() => lc.register({ ...hook })).toThrowError(/已注册/)
  })

  it('非法扩展类型被拒绝', () => {
    const lc = new LifecycleManager(new LoaderEventBus())
    expect(() => lc.register({ kind: 'nope', name: 'x' })).toThrowError(/非法/)
  })

  it('生命周期钩子按注册顺序执行，卸载逆序', async () => {
    const lc = new LifecycleManager(new LoaderEventBus())
    const order = []
    lc.register({ kind: 'hook', name: 'a', afterInit: () => order.push('a'), afterDispose: () => order.push('a!') })
    lc.register({ kind: 'hook', name: 'b', afterInit: () => order.push('b'), afterDispose: () => order.push('b!') })
    await lc.init()
    await lc.dispose()
    expect(order).toEqual(['a', 'b', 'b!', 'a!'])
  })
})

describe('格式解析扩展点', () => {
  it('未实现格式抛统一未实现码', async () => {
    const registry = new ParserRegistry(new LoaderEventBus())
    registry.register(createVrmParser())
    await expect(registry.parse('vrm', new ArrayBuffer(4))).rejects.toMatchObject({
      code: NOT_IMPLEMENTED
    })
  })

  it('未登记格式抛未实现', async () => {
    const registry = new ParserRegistry(new LoaderEventBus())
    registry.register(createGlbParser())
    await expect(registry.parse('vrm', new ArrayBuffer(4))).rejects.toMatchObject({
      code: NOT_IMPLEMENTED
    })
  })

  it('重复登记同格式解析器被拒绝', () => {
    const registry = new ParserRegistry(new LoaderEventBus())
    registry.register(createGlbParser())
    expect(() => registry.register(createGlbParser())).toThrowError(/已存在/)
  })

  it(' LoaderExtension.parse 透传到解析器', async () => {
    const ext = createLoaderExtension()
    await ext.init()
    await expect(ext.parse('vrm', new ArrayBuffer(2))).rejects.toMatchObject({ code: NOT_IMPLEMENTED })
    await ext.dispose()
  })
})

describe('资源加载扩展点', () => {
  it('无提供者时抛未实现', async () => {
    const registry = new ResourceRegistry(new LoaderEventBus())
    await expect(registry.load('/x.vrm')).rejects.toMatchObject({ code: NOT_IMPLEMENTED })
  })

  it('提供者按优先级排序并逐层释放', () => {
    const bus = new LoaderEventBus()
    const registry = new ResourceRegistry(bus)
    const released = []
    registry.register({ kind: 'resource', name: 'b', load: vi.fn(), release: () => released.push('b') }, 20)
    registry.register({ kind: 'resource', name: 'a', load: vi.fn(), release: () => released.push('a') }, 10)
    expect(registry.ordered().map((p) => p.name)).toEqual(['a', 'b'])
    registry.release({})
    expect(released).toEqual(['a', 'b'])
  })
})

describe('事件总线契约', () => {
  it('未登记事件名被拒绝', () => {
    const bus = new LoaderEventBus()
    expect(() => bus.on('loader:nope', () => {})).toThrowError(/未登记/)
  })

  it('单个监听异常被隔离，不影响其他监听', () => {
    const bus = new LoaderEventBus()
    const ok = vi.fn()
    bus.on(LOADER_EVENTS.ERROR, () => {
      throw new Error('boom')
    })
    bus.on(LOADER_EVENTS.ERROR, ok)
    expect(() => bus.emit(LOADER_EVENTS.ERROR)).not.toThrow()
    expect(ok).toHaveBeenCalled()
  })
})

describe('配置与 manifest', () => {
  it('合并配置忽略未知字段', () => {
    const merged = mergeLoaderConfig({ enableVrm: false, unknownKey: 1 })
    expect(merged.enableVrm).toBe(false)
    expect('unknownKey' in merged).toBe(false)
  })

  it('默认配置包含扩展所需字段', () => {
    expect(defaultLoaderConfig.formats).toEqual(['vrm', 'glb'])
    expect(defaultLoaderConfig.allowFallback).toBe(true)
  })

  it('manifest 声明结构完整', () => {
    const manifest = JSON.parse(readFileSync(manifestPath, 'utf8'))
    expect(manifest.schema).toBe('lingxi.loaderExtension.v1')
    expect(manifest.formats).toEqual(['vrm', 'glb'])
    expect(manifest.lifecycle.contract).toBe('register/unregister')
    expect(manifest.extensions.map((e) => e.kind)).toEqual(
      expect.arrayContaining(['parser', 'resource', 'hook'])
    )
  })

  it('LoaderExtension 类可被外部继承扩展', () => {
    class Custom extends LoaderExtension {
      hello() {
        return 'ok'
      }
    }
    expect(new Custom().hello()).toBe('ok')
  })
})
