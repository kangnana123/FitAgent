import assert from 'node:assert/strict'
import test from 'node:test'
import { readTask, shouldPoll } from './fitnessTask.ts'

test('继续冲突后仅回查原任务，报告收尾期间继续轮询，成功后停止', async (t) => {
  const { signal } = new AbortController()
  const read = t.mock.method(globalThis, 'fetch', async (url, options) => {
    assert.equal(url, '/api/fitness/analysis/7')
    assert.equal(options.signal, signal)
    assert.equal(options.method ?? 'GET', 'GET')
    return Response.json({ taskId: 7, status: 'PAUSED', currentStage: 'REPORT' })
  })
  const paused = await readTask(new Response(null, { status: 409 }), 7, signal)
  assert.equal(shouldPoll(paused), true)
  const done = await readTask(Response.json({ taskId: 7, status: 'SUCCESS' }), 7, signal)
  assert.equal(shouldPoll(done), false)
  assert.equal(read.mock.callCount(), 1)
})

test('冲突回查以最新状态为准，切换视频后不再回查', async (t) => {
  const controller = new AbortController()
  const read = t.mock.method(globalThis, 'fetch', async () => Response.json({ taskId: 7, status: 'SUCCESS' }))
  const conflict = new Response(null, { status: 409 })
  assert.equal(shouldPoll(await readTask(conflict, 7, controller.signal)), false)
  assert.equal(shouldPoll({ status: 'RUNNING' }), true)
  assert.equal(shouldPoll({ status: 'PAUSED', currentStage: 'COUNT' }), false)
  controller.abort()
  await assert.rejects(readTask(conflict, 7, controller.signal))
  assert.equal(read.mock.callCount(), 1)
})
