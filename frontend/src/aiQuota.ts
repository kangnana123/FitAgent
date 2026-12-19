/** 识别限流响应，其他错误保留原响应体交由业务页面处理。 */
export async function quotaNotice(response: Response): Promise<string> {
  if (response.status !== 429 && response.status !== 503) return ''
  const body = await response.clone().json().catch(() => null)
  if (response.status === 503 && body?.code !== 'RATE_LIMIT_UNAVAILABLE') return ''
  if (typeof body?.message === 'string' && body.message) return body.message
  if (response.status === 503) return 'AI 请求暂不可用，请稍后重试'
  const seconds = Number(response.headers.get('Retry-After'))
  return seconds > 0 ? `AI 请求过于频繁，请在 ${seconds} 秒后重试` : 'AI 请求过于频繁，请稍后重试'
}
