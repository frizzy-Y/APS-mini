export async function api(path, method = 'GET', body) {
  const response = await fetch('/api' + path, {
    method,
    headers: body === undefined ? {} : { 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  const text = await response.text()
  let value
  try {
    value = text ? JSON.parse(text) : null
  } catch {
    throw Error('服务返回的数据无法读取（HTTP ' + response.status + '）。')
  }
  if (!response.ok) {
    const issues = value?.issues?.filter(Boolean) || []
    const messages = [value?.message, ...issues].filter(Boolean)
    throw Error([...new Set(messages)].join('；') || '请求失败（HTTP ' + response.status + '）')
  }
  return value
}

export const copy = (value) => JSON.parse(JSON.stringify(value))
export const num = (n) => (n == null ? '—' : Number(n).toLocaleString('zh-CN', { maximumFractionDigits: 3 }))
export const planState = (status) => ({ DRAFT: '待采用', PUBLISHED: '已发布', ARCHIVED: '历史版本' })[status] || status
export const weekdays = ['一', '二', '三', '四', '五', '六', '日']
export function workday(date, calendar) {
  const day = new Date(date + 'T00:00:00Z').getUTCDay() || 7
  return calendar?.exceptions?.[date] ?? calendar?.weekdays?.includes(day)
}
export const dayNumber = (iso) => Date.parse(iso + 'T00:00:00Z') / 86400000
export const isoDay = (day) => new Date(day * 86400000).toISOString().slice(0, 10)
