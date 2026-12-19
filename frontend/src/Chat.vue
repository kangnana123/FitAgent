<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref } from 'vue'
import RagLibrary from './RagLibrary.vue'
import { readStream, type RagResult } from './chatStream'
import { quotaNotice } from './aiQuota'

const emit = defineEmits(['back', 'expired'])
const rag = ref(false)
const managing = ref(false)
const notices = {
  empty: '知识库为空，本次按普通对话回答。',
  miss: '未找到相关资料，本次按普通对话回答。',
  unavailable: '知识库索引暂不可用，本次按普通对话回答。'
}
const modes = { hybrid: '混合检索', keyword: '关键词检索', vector: '语义检索', none: '' }
const draft = ref('')
const busy = ref(false)
const thread = ref<HTMLElement>()
const turns = ref<{ question: string, answer: string, error: string, useRag: boolean, result?: RagResult }[]>([])
const controller = new AbortController()

onBeforeUnmount(() => controller.abort())

/** 将最新回答滚动到可见区域。 */
function scrollDown() {
  nextTick(() => {
    if (thread.value) thread.value.scrollTop = thread.value.scrollHeight
  })
}

/** 区分输入法确认、换行和发送。 */
function handleEnter(event: KeyboardEvent) {
  if (event.shiftKey || event.isComposing || event.keyCode === 229) return
  event.preventDefault()
  if (!event.repeat) void send()
}

/** 固定本轮知识库开关，分别接收引用和正文。 */
async function send() {
  if (busy.value || !draft.value.trim()) return
  busy.value = true
  turns.value.push({ question: draft.value, answer: '', error: '', useRag: rag.value })
  const turn = turns.value[turns.value.length - 1]
  draft.value = ''
  scrollDown()
  try {
    const response = await fetch('/api/chat/stream', {
      method: 'POST',
      credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream, application/json' },
      body: JSON.stringify({ message: turn.question, use_rag: turn.useRag }),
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
    }, result => {
      turn.result = result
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
  <p>勾选 RAG 后仅检索你上传的文档，问答记录与普通对话分开保存。</p>
  <div ref="thread" class="thread" role="log" aria-label="对话记录">
    <article v-for="(turn, index) in turns" :key="index">
      <div class="question">{{ turn.question }}</div>
      <b>FitAgent</b>
      <small v-if="turn.useRag"> · 私人知识库 {{ turn.result ? modes[turn.result.mode] : '' }}</small>
      <p v-if="turn.result && turn.result.status !== 'hit'" role="status">{{ notices[turn.result.status] }}</p>
      <div class="answer">{{ turn.answer || (turn.error ? '' : '正在思考…') }}</div>
      <details v-if="turn.result?.chunks.length" class="sources">
        <summary>参考资料（{{ turn.result.chunks.length }}）</summary>
        <details v-for="(source, n) in turn.result.chunks" :key="n">
          <summary>[{{ n + 1 }}] {{ source.filename }} · {{ source.page ? '第 ' + source.page + ' 页' : '片段 ' + source.ordinal }}</summary>
          <div class="answer">{{ source.content }}</div>
        </details>
      </details>
      <p v-if="turn.error" role="alert">{{ turn.error }}</p>
    </article>
  </div>
  <form @submit.prevent="send">
    <textarea v-model="draft" rows="3" aria-label="本次问题" placeholder="输入问题，Enter 发送，Shift + Enter 换行"
              @keydown.enter="handleEnter"></textarea>
    <div class="actions">
      <label><input type="checkbox" v-model="rag" :disabled="busy"> RAG 知识库检索</label>
      <button type="button" :disabled="busy" @click="managing = true">管理知识库</button>
      <button :disabled="busy || !draft.trim()">{{ busy ? '回答中…' : '发送' }}</button>
    </div>
  </form>
  <RagLibrary v-if="managing" @close="managing = false" @expired="emit('expired')" />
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
.actions, .actions label { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.actions label { cursor: pointer; margin: 12px 0; gap: 5px; }
.actions input { width: 17px; height: 17px; accent-color: #087452; margin: 0; }
.actions button { width: auto; padding: 10px 14px; margin: 0; }
.actions button:last-child { margin-left: auto; min-width: 88px; }
small, .sources { color: #466459; font-size: 13px; }
.sources { margin-top: 10px; padding: 8px 12px; background: #f2f7f4; border-radius: 10px; }
.sources details { padding: 6px 0; }
summary { cursor: pointer; color: #126148; }
.sources .answer { padding: 6px 14px; }
</style>
