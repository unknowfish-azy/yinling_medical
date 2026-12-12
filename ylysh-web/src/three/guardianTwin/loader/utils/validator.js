/** 结构校验工具。 */
import { notImplemented } from '../lifecycle.js'
import { twinError } from '../../twinLogger.js'

/**
 * 可渲染性校验：没有 mesh 或没有任何顶点，视为损坏资产。
 * 与既有 modelLoader 的判定口径一致。
 * @param {import('three').Object3D} model
 * @param {string} url
 */
export function assertRenderable(model, url) {
  let meshCount = 0
  let vertexCount = 0
  model.traverse((item) => {
    if (!item.isMesh) return
    meshCount += 1
    const position = item.geometry?.attributes?.position
    if (position?.count) vertexCount += position.count
  })
  if (!meshCount || !vertexCount) {
    twinError('loader', '模型无可渲染网格', { url, meshCount, vertexCount })
    throw Object.assign(new Error('模型文件损坏：没有可渲染的网格'), { code: 'TWIN_MODEL_EMPTY' })
  }
}

/** manifest 结构校验占位（后续按资产规范补齐） */
export function validateManifest(manifest) {
  void manifest
  throw notImplemented('validateManifest')
}
