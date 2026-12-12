/**
 * 通道索引调用示例（ESM 入口）。
 *
 * 场景：发布产物里的 guardian 模型带 12 个必需形态键 + 3 个可选形态键，
 * 这里用与 `mesh.extras.targetNames` 同构的数据模拟 manifest，演示
 * 「固定下标解析器」如何把契约键名落到真实下标并写入权重。
 *
 * 运行：node examples/channel-index/demo.mjs
 */

import {
  INDEX_SCOPE,
  RESOLVER_KIND,
  createAssetDescriptor,
  createChannelIndex,
  defaultRegistry,
  fromThreeObject,
  loadIndexConfig,
  resolveAuto,
  resolveByIndex,
  resolveByName,
  suggestIndexOrder,
} from '../../src/three/guardianTwin/channelIndex.js'

/** 数字人契约：必需 12 项（与 P2 冻结口径一致） */
export const REQUIRED_KEYS = [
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

/** 可选 3 项（缺失只告警，不拦截） */
export const OPTIONAL_KEYS = ['Blink_R', 'Eye_Look_In', 'Eye_Look_Out']

/** 模拟导出产物里某个网格的 targetNames 顺序（数组位置即固定下标） */
const BODY_ORDER = [...REQUIRED_KEYS]
const FACE_ORDER = [...REQUIRED_KEYS]

function line(title) {
  console.log(`\n=== ${title} ===`)
}

/* ---------- 1. 从 manifest / glTF JSON 构造描述符 ---------- */
line('1. createAssetDescriptor（来自 targetNames）')
const descriptor = createAssetDescriptor({
  name: 'guardian',
  meshes: [
    { name: 'Body', order: BODY_ORDER, channelCount: BODY_ORDER.length },
    { name: 'Face', order: FACE_ORDER, channelCount: FACE_ORDER.length },
  ],
})
console.log(`asset=${descriptor.name} meshes=${descriptor.meshes.map((m) => `${m.name}[${m.order.length}]`).join(', ')}`)

/* ---------- 2. 固定下标解析器 ---------- */
line('2. resolveByIndex（order 声明 + perMesh 作用域）')
const indexReport = resolveByIndex(descriptor, {
  resolver: RESOLVER_KIND.INDEX,
  order: BODY_ORDER,
  scope: INDEX_SCOPE.PER_MESH,
  requiredKeys: REQUIRED_KEYS,
  optionalKeys: OPTIONAL_KEYS,
  allowSparse: true,
  maxIndex: 255,
})
console.log(`ok=${indexReport.ok} channels=${indexReport.channels.length}`)
console.log(`下标表=${JSON.stringify(indexReport.channels.slice(0, 4))} ...`)
console.log(`missing=${JSON.stringify(indexReport.missing)}`)
console.log(`mismatches=${JSON.stringify(indexReport.mismatches)}`)
console.log(`warnings=${JSON.stringify(indexReport.warnings)}`)

/* ---------- 3. 绑定 three.js influences 并写入 ---------- */
line('3. createChannelIndex + 写入权重')
const influences = {
  Body: new Array(BODY_ORDER.length).fill(0),
  Face: new Array(FACE_ORDER.length).fill(0),
}
const index = createChannelIndex(descriptor, {
  resolver: RESOLVER_KIND.INDEX,
  order: BODY_ORDER,
  requiredKeys: REQUIRED_KEYS,
  slots: influences,
})
console.log(`indexOf('Mouth_Open','Body')=${index.indexOf('Mouth_Open', 'Body')}`)
console.log(`indexOf('Mouth_Open','Face')=${index.indexOf('Mouth_Open', 'Face')}`)
console.log(`set('Mouth_Open', 0.75) 写入槽位数=${index.set('Mouth_Open', 0.75)}`)
console.log(`Body[0]=${influences.Body[0]} Face[0]=${influences.Face[0]}`)
const applied = index.apply({ Smile: 1, Blink_Both: 0.5, Not_A_Channel: 1 })
console.log(`apply written=${JSON.stringify(applied.written)} ignored=${JSON.stringify(applied.ignored)}`)

/* ---------- 4. 名称解析器（对照） ---------- */
line('4. resolveByName（默认解析器，对照）')
const nameReport = resolveByName(descriptor, {
  requiredKeys: REQUIRED_KEYS,
  optionalKeys: OPTIONAL_KEYS,
})
console.log(`ok=${nameReport.ok} channels=${nameReport.channels.length}`)
console.log(`missing=${JSON.stringify(nameReport.missing)}`)

/* ---------- 5. 从 three.js 对象树构建描述符 ---------- */
line('5. fromThreeObject（遍历 morphTargetDictionary）')
class MockMesh {
  constructor(name, dict, influences) {
    this.name = name
    this.uuid = `uuid-${name}`
    this.morphTargetDictionary = dict
    this.morphTargetInfluences = influences
  }
}
class MockRoot {
  constructor(children) {
    this.name = 'guardian'
    this.children = children
  }
  traverse(callback) {
    const walk = (node) => {
      callback(node)
      for (const child of node.children || []) walk(child)
    }
    walk(this)
  }
}
// 故意乱序插入字典，验证描述符会按真实下标重排
const dict = {}
BODY_ORDER.forEach((key, i) => {
  dict[key] = i
})
const root = new MockRoot([new MockMesh('Body', dict, new Array(BODY_ORDER.length).fill(0))])
const fromThree = fromThreeObject(root)
console.log(`meshes=${fromThree.meshes.length} order[0..3]=${JSON.stringify(fromThree.meshes[0].order.slice(0, 4))}`)
console.log(`与 targetNames 一致=${JSON.stringify(fromThree.meshes[0].order) === JSON.stringify(BODY_ORDER)}`)

/* ---------- 6. 边界：下标不符时报错 ---------- */
line('6. 边界：实际排布与声明不符')
const shifted = createAssetDescriptor({
  name: 'guardian-bad',
  meshes: [
    { name: 'Body', order: [...BODY_ORDER.slice(1), BODY_ORDER[0]], channelCount: BODY_ORDER.length },
  ],
})
const badReport = resolveByIndex(shifted, { order: BODY_ORDER, requiredKeys: REQUIRED_KEYS, strict: false })
console.log(`ok=${badReport.ok} mismatches=${badReport.mismatches.length}`)
console.log(`首条 mismatch=${badReport.mismatches[0] || ''}`)

/* ---------- 7. 自动分配解析器（无需手工维护顺序） ---------- */
line('7. resolveAuto（按资产现状自动登记）+ suggestIndexOrder（反推契约顺序）')
const autoReport = resolveAuto(descriptor, { requiredKeys: REQUIRED_KEYS, optionalKeys: OPTIONAL_KEYS })
console.log(`auto ok=${autoReport.ok} channels=${autoReport.channels.length}`)
const suggested = suggestIndexOrder(descriptor, REQUIRED_KEYS, OPTIONAL_KEYS)
console.log(`建议 order 长度=${suggested.order.length} 缺失=${JSON.stringify(suggested.missing)}`)
console.log(`可直接回填 release.config.json：${JSON.stringify(suggested.order.slice(0, 3))} ...`)

/* ---------- 8. 固定下标解析器生效状态验证 ---------- */
line('8. 生效状态验证：严格模式抛错码 + 注册表选择')
try {
  defaultRegistry.resolve(RESOLVER_KIND.INDEX, shifted, { order: BODY_ORDER, requiredKeys: REQUIRED_KEYS })
  console.log('异常：错位却未抛错')
} catch (error) {
  console.log(`抛错码=${error.code} resolver=${error.resolver} message=${error.message}`)
}
console.log(`已注册解析器=${JSON.stringify(defaultRegistry.kinds)}`)

/* ---------- 9. 环境变量配置 ---------- */
line('9. loadIndexConfig（浏览器传 import.meta.env，Node 传 process.env）')
const envConfig = loadIndexConfig({
  GUARDIAN_CHANNEL_INDEX_RESOLVER: 'index',
  GUARDIAN_CHANNEL_INDEX_ORDER: REQUIRED_KEYS.join(','),
  GUARDIAN_CHANNEL_INDEX_REQUIRED: REQUIRED_KEYS.slice(0, 2).join(','),
  GUARDIAN_CHANNEL_INDEX_MAX_INDEX: '63',
  GUARDIAN_CHANNEL_INDEX_STRICT: 'true',
})
console.log(`resolver=${envConfig.resolver} order=${envConfig.order.length} maxIndex=${envConfig.maxIndex}`)
const envIndex = createChannelIndex(descriptor, { ...envConfig, slots: influences })
console.log(`环境变量装配后 indexOf('Mouth_Open','Body')=${envIndex.indexOf('Mouth_Open', 'Body')} ok=${envIndex.report.ok}`)
