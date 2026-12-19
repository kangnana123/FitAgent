<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref } from 'vue'
import { quotaNotice } from './aiQuota'

const emit = defineEmits(['back', 'expired'])
const draft = ref('')
const busy = ref(false)
const thread = ref<HTMLElement>()
const turns = ref<{ question: string, answer: string, error: string }[]>([])
const controller = new AbortController()

onBeforeUnmount(() => controller.abort())

function scrollDown() {
  nextTick(() => {
    if (thread.value) thread.value.scrollTop = thread.value.scrollHeight
  })
}

async function readStream(body: ReadableStream<Uint8Array>, append: (text: string) => void) {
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

function handleEnter(event: KeyboardEvent) {
  if (event.shiftKey || event.isComposing || event.keyCode === 229) return
  event.preventDefault()
  if (!event.repeat) void send()
}

async function send() {
  if (busy.value || !draft.value.trim()) return
  busy.value = true
  turns.value.push({ question: draft.value, answer: '', error: '' })
  const turn = turns.value[turns.value.length - 1]
  draft.value = ''
  scrollDown()
  try {
    const response = await fetch('/api/chat/stream', {
      method: 'POST',
      credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream, application/json' },
      body: JSON.stringify({ message: turn.question }),
      signal: controller.signal
    })
    if (response.status === 401) return emit('expired')
    if (!response.ok) {
      const notice = await quotaNotice(response)
      if (notice) {
        turn.error = notice
        if (!draft.value) draft.value = turn.question
        scrollDown()
        return
      }
      turn.error = (await response.json()).message || '发送失败，请稍后重试'
      return
    }
    if (!response.body) throw new Error()
    const failure = await readStream(response.body, text => {
      turn.answer += text
      scrollDown()
    })
    if (failure) turn.error = '回答中断，' + failure
  } catch {
    if (!controller.signal.aborted) turn.error = '回答中断，请检查网络后重试'
  } finally {
    busy.value = false
    scrollDown()
  }
}
</script>

<template>
  <button class="back" type="button" @click="emit('back')">← 返回首页</button>
  <h1>正常对话</h1>
  <p>每次只发送当前问题，离开页面后清空记录。</p>
  <div ref="thread" class="thread" role="log" aria-label="对话记录">
    <article v-for="(turn, index) in turns" :key="index">
      <div class="question">{{ turn.question }}</div>
      <b>FitAgent</b>
      <div class="answer">{{ turn.answer || (turn.error ? '' : '正在思考…') }}</div>
      <p v-if="turn.error" role="alert">{{ turn.error }}</p>
    </article>
  </div>
  <form @submit.prevent="send">
    <textarea v-model="draft" rows="3" aria-label="本次问题" placeholder="输入问题，Enter 发送，Shift + Enter 换行"
              @keydown.enter="handleEnter"></textarea>
    <button :disabled="busy || !draft.trim()">{{ busy ? '回答中…' : '发送' }}</button>
  </form>
</template>

<style scoped>
.back { float: right; width: auto; margin: 0; padding: 6px; }
h1 { margin: 24px 0 8px; font-size: 24px; }
p { font-size: 14px; }
.thread { height: clamp(200px, 48dvh, 600px); overflow-y: auto; padding: 8px; }
article { margin-bottom: 24px; line-height: 1.7; }
.question, .answer { white-space: pre-wrap; }
.question { width: fit-content; max-width: 85%; margin: 0 0 16px auto; background: #edf4ef;
            padding: 10px 16px; border-radius: 16px 16px 2px; }
b { color: #087452; font-size: 14px; }
textarea { width: 100%; resize: vertical; border: 1px solid #cad8d1; border-radius: 12px;
           padding: 14px; font: inherit; outline-color: #087452; }
</style>
