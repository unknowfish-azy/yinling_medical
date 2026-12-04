/**
 * 弱网判定：给「必须走网络才有结果」的语音能力一个自动降级依据。
 *
 * 只做保守判断：省流量模式、2G/3G、实测下行低于 0.5 Mbps 才算弱网。
 * 拿不到 Network Information API（Safari）时一律当作正常网络，
 * 不能因为测不到就把所有人的云端音色都关掉。
 */

const SLOW_TYPES = new Set(['slow-2g', '2g', '3g'])

/**
 * @param {any} connection navigator.connection；显式传入便于单测
 * @returns {boolean}
 */
export function isWeakNetwork(connection = globalThis.navigator?.connection) {
  if (!connection) return false
  if (connection.saveData) return true
  if (SLOW_TYPES.has(String(connection.effectiveType || ''))) return true
  const downlink = Number(connection.downlink)
  return Number.isFinite(downlink) && downlink > 0 && downlink < 0.5
}
