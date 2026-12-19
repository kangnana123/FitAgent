import assert from 'node:assert/strict'
import test from 'node:test'
import { quotaNotice } from './aiQuota.ts'

test('聊天和视频展示限流等待时间，不自动发起请求', async (t) => {
  const fetch = t.mock.method(globalThis, 'fetch', () => assert.fail('不能自动重试'))
  const message = 'AI 请求过于频繁，请在 12 秒后重试'
  const response = Response.json({ code: 'RATE_LIMITED', message, retryAfterSeconds: 12 }, { status: 429 })
  assert.equal(await quotaNotice(response), message)
  assert.equal(await quotaNotice(new Response('', { status: 429, headers: { 'Retry-After': '12' } })), message)
  assert.equal(fetch.mock.callCount(), 0)
})

test('只处理限流器不可用的 503，保留其他错误和成功响应', async () => {
  const unavailable = Response.json({ code: 'RATE_LIMIT_UNAVAILABLE', message: '稍后重试' }, { status: 503 })
  assert.equal(await quotaNotice(unavailable), '稍后重试')
  for (const status of [200, 409, 503]) {
    const response = Response.json({ message: '业务响应' }, { status })
    assert.equal(await quotaNotice(response), '')
    assert.equal((await response.json()).message, '业务响应')
  }
})
