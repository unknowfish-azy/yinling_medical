/**
 * 通道索引调用示例（CommonJS 入口）。
 *
 * 与 demo.mjs 等价，仅入口不同：`require('.../channelIndex.cjs')`。
 * 运行：node examples/channel-index/demo.cjs
 */

const {
  RESOLVER_KIND,
  createAssetDescriptor,
  createChannelIndex,
  resolveByIndex,
} = require('../../src/three/guardianTwin/channelIndex.cjs')

const REQUIRED_KEYS = [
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

const descriptor = createAssetDescriptor({
  name: 'guardian',
  meshes: [
    { name: 'Body', order: [...REQUIRED_KEYS], channelCount: REQUIRED_KEYS.length },
    { name: 'Face', order: [...REQUIRED_KEYS], channelCount: REQUIRED_KEYS.length },
  ],
})

const influences = {
  Body: new Array(REQUIRED_KEYS.length).fill(0),
  Face: new Array(REQUIRED_KEYS.length).fill(0),
}

const index = createChannelIndex(descriptor, {
  resolver: RESOLVER_KIND.INDEX,
  order: REQUIRED_KEYS,
  requiredKeys: REQUIRED_KEYS,
  slots: influences,
})

const report = index.report
console.log(`kind=${index.kind} ok=${report.ok} size=${index.size}`)
console.log(`indexOf('Mouth_Open','Body')=${index.indexOf('Mouth_Open', 'Body')}`)
index.set('Mouth_Open', 0.75)
console.log(`Body[0]=${influences.Body[0]} Face[0]=${influences.Face[0]}`)
console.log(`channels=${JSON.stringify(report.channels.slice(0, 3))}`)
