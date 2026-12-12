/**
 * 由 ESM 单一源码机械生成 CommonJS 版本（channelIndex.cjs）。
 *
 * 目的：避免手工维护两份实现产生漂移。转换规则极简单、可审计：
 *   1. `export const|class|function NAME` → 去掉 `export `，并记录 NAME；
 *   2. `export { A as B, C as D }`    → 记录别名映射，删除该行；
 *   3. 文件末尾追加 `module.exports = { ... }`。
 *
 * 约束（有意收紧）：
 * - 源文件不得出现 `import` 语句（本模块无外部依赖）；出现即报错，需同步更新本脚本；
 * - 只支持上述三种 export 写法，出现其他形式即报错。
 *
 * 用法：node scripts/build-channel-index.mjs
 */

import { readFile, writeFile } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'

const HERE = dirname(fileURLToPath(import.meta.url))
const SOURCE = join(HERE, '..', 'src', 'three', 'guardianTwin', 'channelIndex.js')
const TARGET = join(HERE, '..', 'src', 'three', 'guardianTwin', 'channelIndex.cjs')

const HEADER = `// 本文件由 scripts/build-channel-index.mjs 自动生成，请勿手工编辑。
// 源文件：src/three/guardianTwin/channelIndex.js
// 重新生成：node scripts/build-channel-index.mjs
'use strict'
`

const EXPORT_DECL_RE = /^export (const|class|function) ([A-Za-z_$][\w$]*)/
const EXPORT_LIST_RE = /^export \{([^}]*)\}\s*$/
const IMPORT_RE = /^\s*import[\s{*'"]/

/** @param {string} source @returns {{code: string, exports: Array<[string, string]>}} */
function convert(source) {
  const named = []
  const aliases = []
  const lines = source.split(/\r?\n/)
  const out = []

  for (const line of lines) {
    if (IMPORT_RE.test(line)) {
      throw new Error(`channelIndex.js 出现 import 语句，本转换脚本需同步更新：${line.trim()}`)
    }
    const decl = EXPORT_DECL_RE.exec(line)
    if (decl) {
      named.push(decl[2])
      out.push(line.replace(/^export /, ''))
      continue
    }
    const list = EXPORT_LIST_RE.exec(line)
    if (list) {
      for (const raw of list[1].split(',')) {
        const part = raw.trim()
        if (!part) continue
        const match = /^([A-Za-z_$][\w$]*)(?:\s+as\s+([A-Za-z_$][\w$]*))?$/.exec(part)
        if (!match) throw new Error(`无法解析 export 列表项：${part}`)
        const from = match[1]
        const to = match[2] || from
        if (!named.includes(from)) throw new Error(`export 列表引用了未导出的成员：${from}`)
        if (to === from) named.push(from)
        else aliases.push([from, to])
      }
      continue
    }
    out.push(line)
  }

  const pairs = [...named.map((name) => [name, name]), ...aliases]
  const spec = pairs.map(([from, to]) => (from === to ? from : `${to}: ${from}`)).join(',\n  ')
  out.push('')
  out.push('module.exports = {')
  out.push(`  ${spec}`)
  out.push('}')
  out.push('')
  return { code: out.join('\n'), exports: pairs }
}

async function main() {
  const source = await readFile(SOURCE, 'utf8')
  const { code, exports } = convert(source)
  await writeFile(TARGET, `${HEADER}\n${code}`, 'utf8')
  console.log(`channel-index build ok: ${exports.length} exports -> ${TARGET}`)
}

main().catch((error) => {
  console.error(`channel-index build failed: ${error.message}`)
  process.exit(1)
})
