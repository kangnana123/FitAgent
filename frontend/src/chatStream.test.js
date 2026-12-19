import test from 'node:test'
import assert from 'node:assert/strict'
import { readStream } from './chatStream.ts'

/** 在任意字节边界拆分中文和 SSE 事件。 */
function stream(text) {
  const bytes = new TextEncoder().encode(text)
  return new ReadableStream({ start(controller) {
    for (let i = 0; i < bytes.length; i += 5) controller.enqueue(bytes.slice(i, i + 5))
    controller.close()
  } })
}

test('RAG 来源独立于回答正文并按顺序展示', async () => {
  const events = []
  const result = { status: 'hit', mode: 'keyword', chunks: [{ filename: '训练.md', content: '深蹲' }] }
  const body = stream('event: rag_result\r\ndata: ' + JSON.stringify(result) +
    '\r\n\r\nevent: delta\ndata: {"content":"答复"}\n\nevent: done\ndata: {}\n\n')
  assert.equal(await readStream(body, text => events.push(text), data => events.push(data)), '')
  assert.deepEqual(events, [result, '答复'])
})

test('普通聊天保留中断前的回答，不生成引用', async () => {
  const body = stream('event: delta\ndata: {"content":"开头"}\n\nevent: error\ndata: {"message":"超时"}\n\n')
  let answer = ''
  assert.equal(await readStream(body, text => { answer += text }, assert.fail), '超时')
  assert.equal(answer, '开头')
})
