/**
 * 数字伙伴加载埋点。
 *
 * 只依赖 console 与可选的 window 事件，不接入任何第三方上报：
 * 页面把 `window.__twinDiag` 指向自己的埋点函数即可收集，未注入时退化为 console。
 */

const PREFIX = '[guardian-twin]'

function emit(phase, level, message, detail) {
  const payload = { phase, level, message, detail, at: Date.now() }
  if (level === 'error') {
    console.error(`${PREFIX} ${phase}：${message}`, detail ?? '')
  } else {
    console.info(`${PREFIX} ${phase}：${message}`, detail ?? '')
  }
  try {
    if (typeof window !== 'undefined') {
      window.dispatchEvent(new CustomEvent('twin-diag', { detail: payload }))
      const reporter = window.__twinDiag
      if (typeof reporter === 'function') reporter(payload)
    }
  } catch {
    // 埋点自身不能影响主流程
  }
}

export function twinLog(phase, message, detail) {
  emit(phase, 'info', message, detail)
}

export function twinError(phase, message, detail) {
  emit(phase, 'error', message, detail)
}

/**
 * 加载链路埋点：统一字段，便于排查「资源路径 / 网络 / 解析 / 渲染」哪一段失败。
 * @param {string} stage download|parse|render|runtime
 * @param {string} event start|ok|fail|retry|timeout
 */
export function twinStage(stage, event, detail = {}) {
  emit('stage', event === 'fail' ? 'error' : 'info', `${stage}.${event}`, { stage, event, ...detail })
}
