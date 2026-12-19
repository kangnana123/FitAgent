export type Source = { documentId: number, filename: string, ordinal: number, page: number | null, content: string }
export type RagResult = {
  status: 'hit' | 'empty' | 'miss' | 'unavailable'
  mode: 'hybrid' | 'keyword' | 'vector' | 'none'
  chunks: Source[]
}

/** 按 SSE 帧分发正文、引用和终止事件。 */
export async function readStream(body: ReadableStream<Uint8Array>, append: (text: string) => void,
                                 onRag: (result: RagResult) => void) {
  const reader = body.getReader()
  const decoder = new TextDecoder('utf-8', { fatal: true })
  let buffer = ''
  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) throw new Error()
      buffer += decoder.decode(value, { stream: true })
      const frames = buffer.split(/\r?\n\r?\n/)
      buffer = frames.pop()!
      for (const frame of frames) {
        const lines = frame.split(/\r?\n/)
        const event = lines.find(line => line.startsWith('event:'))?.slice(6).trim()
        if (!event) continue
        const data = JSON.parse(lines.filter(line => line.startsWith('data:'))
          .map(line => line.slice(5)).join('\n'))
        if (event === 'rag_result') {
          onRag(data)
          continue
        }
        if (event === 'done') return ''
        if (event === 'error') return data.message || '模型服务暂时不可用'
        if (event !== 'delta' || typeof data.content !== 'string') throw new Error()
        append(data.content)
      }
    }
  } finally {
    await reader.cancel().catch(() => {})
  }
}
