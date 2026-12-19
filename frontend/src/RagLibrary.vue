<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'

const emit = defineEmits(['close', 'expired'])
const states = { PENDING: '索引中', READY: '就绪', FAILED: '失败', DISABLED: '未配置' }
type Entry = {
  id: number, filename: string, createdAt: string, chunkCount: number,
  esStatus: keyof typeof states, vectorStatus: keyof typeof states, content: string | null
}
const dialog = ref<HTMLDialogElement>()
const docs = ref<Entry[]>([])
const preview = ref<Entry>()
const busy = ref(false)
const loaded = ref(false)
const error = ref('')
const controller = new AbortController()
let timer: number | undefined

/** 使用当前会话发起请求，服务端按会话限定文档归属。 */
async function request(path = '', method = 'GET', body?: FormData) {
  const response = await fetch('/api/rag/documents' + path, { method, body, signal: controller.signal })
  if (response.status === 401) emit('expired')
  if (response.status === 413) throw new Error('文件超过 5 MB，请拆分后上传')
  if (!response.ok) {
    const failure = await response.json().catch(() => ({}))
    throw new Error(failure.message || '知识库操作失败，请稍后重试')
  }
  return response
}

/** 列表只在有索引任务时轮询，避免与用户操作并发覆盖。 */
async function refresh() {
  docs.value = await (await request()).json()
  loaded.value = true
}

/** 串行执行操作并在退出页面时停止轮询。 */
async function run(action: () => Promise<void>, polling = false) {
  if (busy.value) return
  window.clearTimeout(timer)
  busy.value = true
  if (!polling) error.value = ''
  try {
    await action()
  } catch (failure) {
    if (!controller.signal.aborted) error.value = failure instanceof Error ? failure.message : '无法连接知识库'
  } finally {
    busy.value = false
    if (!controller.signal.aborted && docs.value.some(d => d.esStatus === 'PENDING' || d.vectorStatus === 'PENDING')) {
      timer = window.setTimeout(() => run(refresh, true), 2500)
    }
  }
}

/** 单文件上传，每次清空选择以便修正后重新上传。 */
function upload(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  void run(async () => {
    if (file.size > 5 * 1024 * 1024) throw new Error('文件超过 5 MB，请拆分后上传')
    const form = new FormData()
    form.append('file', file)
    await request('', 'POST', form)
    await refresh()
  })
}

/** 按需预览正文，重复点击收起。 */
async function view(doc: Entry) {
  preview.value = preview.value?.id === doc.id ? undefined : await (await request('/' + doc.id)).json()
}

/** 删除前确认，索引失败可单独重试。 */
async function change(doc: Entry, remove: boolean) {
  if (remove && !window.confirm('确定删除「' + doc.filename + '」？已生成的历史回答会保留。')) return
  await request('/' + doc.id + (remove ? '' : '/retry'), remove ? 'DELETE' : 'POST')
  if (remove && preview.value?.id === doc.id) preview.value = undefined
  await refresh()
}

onMounted(() => {
  dialog.value?.showModal()
  void run(refresh)
})
onBeforeUnmount(() => {
  window.clearTimeout(timer)
  controller.abort()
})
</script>

<template>
  <dialog ref="dialog" aria-labelledby="library-title" @close="emit('close')">
    <header>
      <h2 id="library-title">我的知识库</h2>
      <button type="button" @click="dialog?.close()">关闭</button>
    </header>
    <p>仅当前账号可见。支持 UTF-8 的 Markdown、TXT 和文字型 PDF，每份最多 5 MB。</p>
    <label class="upload">
      <input type="file" accept=".md,.txt,.pdf" :disabled="busy" @change="upload">
      {{ busy ? '处理中…' : '＋ 上传文档' }}
    </label>
    <p v-if="error" role="alert">{{ error }}</p>
    <header>
      <b>全部文档（{{ docs.length }}）</b>
      <button type="button" :disabled="busy" @click="run(refresh)">刷新</button>
    </header>
    <p v-if="loaded && !docs.length" class="empty">还没有文档。上传后，勾选 RAG 即可在对话中检索。</p>
    <article v-for="doc in docs" :key="doc.id">
      <b>{{ doc.filename }}</b>
      <small>{{ new Date(doc.createdAt).toLocaleString() }} · {{ doc.chunkCount }} 个片段</small>
      <small>关键词{{ states[doc.esStatus] }} · 向量{{ states[doc.vectorStatus] }}</small>
      <button type="button" :disabled="busy" @click="run(() => view(doc))">{{ preview?.id === doc.id ? '收起' : '预览' }}</button>
      <button v-if="doc.esStatus === 'FAILED' || doc.vectorStatus === 'FAILED'" type="button"
              :disabled="busy" @click="run(() => change(doc, false))">重试索引</button>
      <button class="delete" type="button" :disabled="busy" @click="run(() => change(doc, true))">删除</button>
      <div v-if="preview?.id === doc.id" class="preview">{{ preview.content }}</div>
    </article>
  </dialog>
</template>

<style scoped>
dialog { width: min(560px, 94vw); max-height: 85dvh; border: 0; border-radius: 20px; padding: 24px;
         color: #142f27; overflow-wrap: anywhere; }
dialog::backdrop { background: #092b2090; }
header { display: flex; justify-content: space-between; align-items: center; }
h2 { font-size: 20px; margin: 0; }
p, article { font-size: 14px; line-height: 1.65; }
button { width: auto; padding: 6px 10px; margin: 0; }
.upload { position: relative; border: 1px dashed #65a88c; background: #edf6f0; color: #126148; text-align: center;
          padding: 18px; border-radius: 12px; font-weight: 600; }
.upload:focus-within { outline: 2px solid #087452; }
.upload input { position: absolute; inset: 0; height: 100%; opacity: 0; cursor: pointer; margin: 0; }
article { border-top: 1px solid #e0eae4; padding: 12px 0; }
small { display: block; color: #516b60; font-size: 13px; }
article button { padding-left: 0; margin-right: 8px; }
.delete { color: #ae2e25; }
.empty { text-align: center; padding: 18px; }
.preview { max-height: 28dvh; overflow: auto; white-space: pre-wrap; background: #f3f7f5; padding: 12px; }
</style>
