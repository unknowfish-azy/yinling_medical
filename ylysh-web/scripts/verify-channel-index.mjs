/**
 * 通道索引模块验证脚本：同一组用例分别跑 ESM 与 CJS 两个入口，比对行为一致性。
 *
 * 覆盖：描述符校验、名称解析、固定下标解析、配置互斥、稀疏/连续、跨网格作用域、
 *       通道表写入、three.js 对象树构建、双入口导出集合与结果一致性。
 *
 * 运行：node scripts/verify-channel-index.mjs
 * 退出码：0 全部通过；1 存在失败。
 */

import { createRequire } from 'node:module'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { dirname, join } from 'node:path'

const HERE = dirname(fileURLToPath(import.meta.url))
const MODULE_DIR = join(HERE, '..', 'src', 'three', 'guardianTwin')

const esm = await import(pathToFileURL(join(MODULE_DIR, 'channelIndex.js')).href)
const require = createRequire(import.meta.url)
const cjs = require('../src/three/guardianTwin/channelIndex.cjs')

const REQUIRED = [
  'Mouth_Open',
  'Mouth_Wide',
  'Mouth_O',
  'Mouth_Close',
  'Jaw_Open',
  'Smile',
  'Cheek_Raise',
  'Blink_Both',
  'Blink_L',
  'Brow_Raise_L',
  'Brow_Raise_R',
  'Brow_Frown',
]
const OPTIONAL = ['Blink_R', 'Eye_Look_In', 'Eye_Look_Out']

const results = []
function case_(name, fn) {
  try {
    fn()
    results.push({ name, ok: true })
  } catch (error) {
    results.push({ name, ok: false, error: error?.message || String(error) })
  }
}
function assert(condition, message) {
  if (!condition) throw new Error(message)
}
function assertEqual(actual, expected, message) {
  if (actual !== expected) throw new Error(`${message}（期望 ${expected}，实际 ${actual}）`)
}
function assertThrows(fn, code, message) {
  try {
    fn()
  } catch (error) {
    assertEqual(error.code, code, message)
    return
  }
  throw new Error(`${message}（未抛出，期望错误码 ${code}）`)
}

const descriptorOf = (mod, order = REQUIRED, meshes) =>
  mod.createAssetDescriptor({
    name: 'guardian',
    meshes: meshes || [
      { name: 'Body', order: [...order], channelCount: order.length },
      { name: 'Face', order: [...order], channelCount: order.length },
    ],
  })

/* ---------- ESM 用例 ---------- */
case_('ESM 导出集合与 CJS 一致', () => {
  const a = Object.keys(esm).sort()
  const b = Object.keys(cjs).sort()
  assertEqual(JSON.stringify(a), JSON.stringify(b), '导出集合不一致')
})

case_('ESM 重复键被拒绝', () => {
  assertThrows(
    () => esm.createAssetDescriptor({ meshes: [{ name: 'Body', order: ['A', 'A'] }] }),
    'CHANNEL_DUPLICATE',
    '重复键应报 CHANNEL_DUPLICATE',
  )
})

case_('ESM 名称解析命中 12 个必需通道', () => {
  const report = esm.resolveByName(descriptorOf(esm), {
    requiredKeys: REQUIRED,
    optionalKeys: OPTIONAL,
  })
  assertEqual(report.ok, true, '应解析成功')
  assertEqual(report.channels.length, REQUIRED.length * 2, '通道数应为 12×2 网格')
  assertEqual(report.missing.length, 0, '不应有缺失')
})

case_('ESM 名称解析缺失必需通道进入 fatal', () => {
  const report = esm.resolveByName(descriptorOf(esm), { requiredKeys: [...REQUIRED, 'Nope'] })
  assertEqual(report.ok, false, '缺键应失败')
  assert(report.missing.some((item) => item.includes('Nope')), 'missing 应包含 Nope')
})

case_('ESM 固定下标解析通过（order）', () => {
  const report = esm.resolveByIndex(descriptorOf(esm), {
    order: REQUIRED,
    requiredKeys: REQUIRED,
    optionalKeys: OPTIONAL,
  })
  assertEqual(report.ok, true, '下标应全部对齐')
  assertEqual(report.channels.length, REQUIRED.length * 2, '通道数应为 12×2')
  assertEqual(report.mismatches.length, 0, '不应有下标不符')
})

case_('ESM 固定下标解析通过（map）', () => {
  const map = Object.fromEntries(REQUIRED.map((key, index) => [key, index]))
  const report = esm.resolveByIndex(descriptorOf(esm), { map, requiredKeys: REQUIRED })
  assertEqual(report.ok, true, 'map 形式应通过')
})

case_('ESM map 与 order 互斥', () => {
  const report = esm.resolveByIndex(descriptorOf(esm), {
    map: { Mouth_Open: 0 },
    order: REQUIRED,
  })
  assertEqual(report.ok, false, '互斥配置应失败')
  assert(report.fatal.some((item) => item.includes('互斥')), 'fatal 应说明互斥')
})

case_('ESM 下标不符记入 mismatches', () => {
  const shifted = [...REQUIRED.slice(1), REQUIRED[0]]
  const report = esm.resolveByIndex(descriptorOf(esm, shifted), { order: REQUIRED, requiredKeys: REQUIRED })
  assertEqual(report.ok, false, '错位应失败')
  assert(report.mismatches.length > 0, '应有 mismatch 记录')
})

case_('ESM 稀疏关闭时检测不连续', () => {
  const order = ['Mouth_Open', 'Mouth_Wide', 'Mouth_O', 'Mouth_Close']
  const descriptor = esm.createAssetDescriptor({
    meshes: [{ name: 'Body', order, channelCount: order.length }],
  })
  const report = esm.resolveByIndex(descriptor, {
    map: { Mouth_Open: 0, Mouth_Wide: 1, Mouth_Close: 3 },
    allowSparse: false,
  })
  assert(report.mismatches.some((item) => item.includes('不连续')), '应报告下标不连续')
})

case_('ESM global 作用域检测跨网格下标不一致', () => {
  const face = [REQUIRED[REQUIRED.length - 1], ...REQUIRED.slice(0, REQUIRED.length - 1)]
  const descriptor = esm.createAssetDescriptor({
    meshes: [
      { name: 'Body', order: [...REQUIRED], channelCount: REQUIRED.length },
      { name: 'Face', order: face, channelCount: REQUIRED.length },
    ],
  })
  const report = esm.resolveByIndex(descriptor, {
    order: REQUIRED,
    requiredKeys: REQUIRED,
    scope: esm.INDEX_SCOPE.GLOBAL,
  })
  assert(report.mismatches.some((item) => item.includes('跨网格')), '应报告跨网格不一致')
})

case_('ESM 通道表写入 influences', () => {
  const influences = { Body: new Array(REQUIRED.length).fill(0), Face: new Array(REQUIRED.length).fill(0) }
  const index = esm.createChannelIndex(descriptorOf(esm), {
    resolver: 'index',
    order: REQUIRED,
    slots: influences,
  })
  assertEqual(index.indexOf('Mouth_Open', 'Body'), 0, '下标应为 0')
  assertEqual(index.set('Mouth_Open', 0.75), 2, '应写入 2 个网格')
  assertEqual(influences.Body[0], 0.75, 'Body 权重应为 0.75')
  assertEqual(influences.Face[0], 0.75, 'Face 权重应为 0.75')
  const applied = index.apply({ Smile: 1, Missing: 1 })
  assertEqual(applied.written.length, 1, '只应写入已存在的键')
  assertEqual(applied.ignored[0], 'Missing', '不存在的键应被忽略')
})

case_('ESM 非法配置直接进 fatal', () => {
  const badScope = esm.resolveByIndex(descriptorOf(esm), { order: REQUIRED, scope: 'everywhere' })
  assertEqual(badScope.ok, false, '非法 scope 应失败')
  assert(badScope.fatal.some((item) => item.includes('scope')), 'fatal 应说明 scope')
  const badMax = esm.resolveByIndex(descriptorOf(esm), { order: REQUIRED, maxIndex: -1 })
  assertEqual(badMax.ok, false, '负 maxIndex 应失败')
  const badScopeName = esm.resolveByName(descriptorOf(esm), { scope: 'everywhere' })
  assertEqual(badScopeName.ok, false, '名称解析器非法 scope 应失败')
})

case_('ESM fromThreeObject 按真实下标重排', () => {
  class MockMesh {
    constructor(name, dict, influences) {
      this.name = name
      this.morphTargetDictionary = dict
      this.morphTargetInfluences = influences
    }
  }
  class MockRoot {
    constructor(child) {
      this.child = child
    }
    traverse(callback) {
      callback(this.child)
    }
  }
  const dict = {}
  REQUIRED.forEach((key, index) => {
    dict[key] = index
  })
  const descriptor = esm.fromThreeObject(new MockRoot(new MockMesh('Body', dict, new Array(REQUIRED.length).fill(0))))
  assertEqual(descriptor.meshes.length, 1, '应识别 1 个网格')
  assertEqual(JSON.stringify(descriptor.meshes[0].order), JSON.stringify(REQUIRED), 'order 应与 targetNames 一致')
})

case_('ESM 未注册解析器抛错', () => {
  assertThrows(
    () => esm.defaultRegistry.resolve('nope', descriptorOf(esm), {}),
    'RESOLVER_NOT_REGISTERED',
    '未注册解析器应报错',
  )
})

/* ---------- CJS 与 ESM 行为一致性 ---------- */
case_('CJS 固定下标解析结果与 ESM 一致', () => {
  const descriptorEsm = descriptorOf(esm)
  const descriptorCjs = descriptorOf(cjs)
  const a = esm.resolveByIndex(descriptorEsm, { order: REQUIRED, requiredKeys: REQUIRED })
  const c = cjs.resolveByIndex(descriptorCjs, { order: REQUIRED, requiredKeys: REQUIRED })
  assertEqual(JSON.stringify(a), JSON.stringify(c), '两份实现的报告应完全一致')
})

case_('CJS 通道表写入 influences', () => {
  const influences = { Body: new Array(REQUIRED.length).fill(0) }
  const index = cjs.createChannelIndex(descriptorOf(cjs, REQUIRED, [
    { name: 'Body', order: [...REQUIRED], channelCount: REQUIRED.length },
  ]), { resolver: 'index', order: REQUIRED, slots: influences })
  index.set('Smile', 1)
  assertEqual(influences.Body[5], 1, 'Smile 应写在 5 号位')
})

case_('ESM 自动分配解析器按资产排布登记', () => {
  const descriptor = descriptorOf(esm, REQUIRED)
  const report = esm.resolveAuto(descriptor, { requiredKeys: REQUIRED })
  assertEqual(report.resolver, 'auto', 'resolver 应为 auto')
  assertEqual(report.ok, true, '应成功')
  assertEqual(report.channels.length, REQUIRED.length * 2, '通道数应为 12×2')
})

case_('ESM 自动分配检测下标越界', () => {
  const descriptor = esm.createAssetDescriptor({
    meshes: [{ name: 'Body', order: REQUIRED.slice(0, 3), channelCount: 3 }],
  })
  const report = esm.resolveAuto(descriptor, { maxIndex: 1 })
  assertEqual(report.ok, false, '超出 maxIndex 应失败')
  assert(report.mismatches.some((item) => item.includes('maxIndex')), 'mismatches 应说明 maxIndex')
  assertEqual(report.channels.length, 2, '越界通道不应进入通道表')
})

case_('ESM suggestIndexOrder 反推契约顺序', () => {
  const descriptor = descriptorOf(esm, [...REQUIRED, 'Extra_Key'])
  const suggested = esm.suggestIndexOrder(descriptor, REQUIRED, [])
  assertEqual(JSON.stringify(suggested.order), JSON.stringify(REQUIRED), '应过滤契约外键并保持资产顺序')
  assertEqual(suggested.missing.length, 0, '不应有缺失')
  const missing = esm.suggestIndexOrder(descriptorOf(esm), [...REQUIRED, 'Nope'], [])
  assertEqual(missing.missing[0], 'Nope', '应报告资产里确实没有的键')
})

case_('ESM 环境变量加载配置', () => {
  const env = {
    GUARDIAN_CHANNEL_INDEX_RESOLVER: 'index',
    GUARDIAN_CHANNEL_INDEX_ORDER: `${REQUIRED.slice(0, 3).join(', ')}, ${REQUIRED[3]}`,
    GUARDIAN_CHANNEL_INDEX_SCOPE: 'global',
    GUARDIAN_CHANNEL_INDEX_STRICT: 'false',
    GUARDIAN_CHANNEL_INDEX_ALLOW_SPARSE: 'yes',
    GUARDIAN_CHANNEL_INDEX_MAX_INDEX: '63',
    GUARDIAN_CHANNEL_INDEX_REQUIRED: `${REQUIRED[0]},${REQUIRED[1]}`,
  }
  const config = esm.loadIndexConfig(env)
  assertEqual(config.resolver, 'index', 'RESOLVER 应生效')
  assertEqual(config.order.length, 4, 'ORDER 应按逗号拆分去空格')
  assertEqual(config.scope, 'global', 'SCOPE 应生效')
  assertEqual(config.strict, false, 'STRICT=false 应生效')
  assertEqual(config.allowSparse, true, 'ALLOW_SPARSE=yes 应视为 true')
  assertEqual(config.maxIndex, 63, 'MAX_INDEX 应解析为数字')
  assertEqual(config.requiredKeys.length, 2, 'REQUIRED 应生效')

  assertThrows(
    () => esm.loadIndexConfig({ GUARDIAN_CHANNEL_INDEX_MAP: 'Mouth_Open:abc' }),
    'CHANNEL_CONFIG_INVALID',
    '非法 MAP 应抛错',
  )
  const mapConfig = esm.loadIndexConfig({ GUARDIAN_CHANNEL_INDEX_MAP: 'Mouth_Open:0,Jaw_Open:4' })
  assertEqual(mapConfig.map.Jaw_Open, 4, 'MAP 应解析为 键→下标')
})

case_('ESM 严格模式抛 CHANNEL_INDEX_FAILED', () => {
  const shifted = [...REQUIRED.slice(1), REQUIRED[0]]
  assertThrows(
    () => esm.defaultRegistry.resolve('index', descriptorOf(esm, shifted), { order: REQUIRED }),
    'CHANNEL_INDEX_FAILED',
    '严格模式下错位应抛 ChannelIndexError',
  )
  const report = esm.defaultRegistry.resolve('index', descriptorOf(esm, shifted), { order: REQUIRED }, { strict: false })
  assertEqual(report.ok, false, '非严格模式应返回失败报告而不抛错')
})

case_('ESM 动态注册自定义解析器', () => {
  const registry = new esm.ChannelIndexRegistry()
  let called = 0
  registry.register('custom', () => {
    called += 1
    return { resolver: 'custom', ok: true, channels: [], missing: [], mismatches: [], duplicates: [], warnings: [], fatal: [], stats: { meshes: 0, channels: 0 } }
  })
  assertEqual(registry.has('custom'), true, '自定义解析器应注册成功')
  const report = registry.resolve('custom', descriptorOf(esm))
  assertEqual(report.resolver, 'custom', '应命中自定义解析器')
  assertEqual(called, 1, '自定义实现应被调用一次')
  const overridden = registry.register('custom', () => ({ ok: true }))
  assertEqual(overridden, true, '重复注册应返回覆盖标记')
})

case_('CJS 自动分配与环境变量加载可用', () => {
  const report = cjs.resolveAuto(descriptorOf(cjs), { requiredKeys: REQUIRED })
  assertEqual(report.ok, true, 'CJS auto 应成功')
  const config = cjs.loadIndexConfig({ GUARDIAN_CHANNEL_INDEX_RESOLVER: 'auto' })
  assertEqual(config.resolver, 'auto', 'CJS loadIndexConfig 应生效')
})

/* ---------- 汇总 ---------- */
const failed = results.filter((item) => !item.ok)
for (const item of results) {
  console.log(`${item.ok ? 'PASS' : 'FAIL'}  ${item.name}${item.ok ? '' : ` :: ${item.error}`}`)
}
console.log(`CHANNEL_INDEX_VERIFY total=${results.length} passed=${results.length - failed.length} failed=${failed.length}`)
process.exit(failed.length === 0 ? 0 : 1)
