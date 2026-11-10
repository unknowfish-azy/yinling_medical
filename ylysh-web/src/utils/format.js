export function formatTime(value) {
  if (!value) return '-'
  if (typeof value === 'string' && /\d{4}-\d{2}-\d{2}/.test(value)) {
    return value.replace('T', ' ')
  }
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return String(value)
  const pad = (n) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(
    date.getHours()
  )}:${pad(date.getMinutes())}`
}
