/**
 * 计算某个时间点距「现在」多少天。
 *
 * 后端有两种时间格式：
 *  - ISO 全时间：2026-11-13T09:08:00
 *  - 短格式：11-13 09:08（老人报平安等轻量记录）
 *
 * 短格式必须自己补年份：直接交给 new Date("11-13 09:08") 会被解析成两千年前，
 * 算出九千多天的荒谬结果（线上出现过）。
 *
 * @param {string|number|Date} text 时间
 * @param {number} now 参考时刻（毫秒时间戳），便于测试
 * @returns {number|null} 距今天数；无法解析时返回 null
 */
export function daysSince(text, now = Date.now()) {
  if (text == null || text === '') return null

  const raw = String(text)
  const short = raw.match(/^(\d{1,2})-(\d{1,2})\s+(\d{1,2}):(\d{2})/)
  let date

  if (short) {
    const year = new Date(now).getFullYear()
    date = new Date(year, Number(short[1]) - 1, Number(short[2]), Number(short[3]), Number(short[4]))
  } else {
    date = new Date(raw)
  }

  if (Number.isNaN(date.getTime())) return null
  // 跨年时短格式会被补成未来日期，钳到 0，不显示负数
  return Math.max(0, Math.floor((now - date.getTime()) / 86400000))
}
