<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'

interface Task {
  taskId: number
  status: 'PENDING' | 'RUNNING' | 'SUCCESS' | 'FAILED'
  stageName: string
  progress: number
  errorMessage?: string
}

const props = defineProps<{ userId: number; mediaId?: number }>()
const endpoint = '/api/fitness/analysis'
const storageKey = 'fitness:last:' + props.userId
const media = ref<number>()
const task = ref<Task>()
const pending = ref(false)
const error = ref('')
const active = computed(() => task.value?.status === 'PENDING' || task.value?.status === 'RUNNING')
let timer: number | undefined
let controller: AbortController | undefined

/** 切换视频时取消旧任务的页面轮询，不影响服务端运行。 */
function stop() {
  window.clearTimeout(timer)
  controller?.abort()
}

onUnmounted(stop)
watch(() => props.mediaId, id => {
  stop()
  task.value = undefined
  error.value = ''
  media.value = id ?? Number(localStorage.getItem(storageKey))
  if (id) localStorage.setItem(storageKey, String(id))
  if (media.value) void request('latest')
}, { immediate: true })

/** 仅在手动启动时发送 POST，页面恢复和轮询均只查询状态。 */
async function request(mode: 'latest' | 'start' | 'poll') {
  stop()
  const current = new AbortController()
  controller = current
  pending.value = true
  error.value = ''
  const path = mode === 'latest' ? '/latest?mediaId=' + media.value : mode === 'poll' ? '/' + task.value?.taskId : ''
  try {
    const response = await fetch(endpoint + path, {
      signal: current.signal,
      ...(mode === 'start' ? {
        method: 'POST', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ mediaId: media.value }),
      } : {}),
    })
    if (response.status === 401) window.dispatchEvent(new Event('upload-expired'))
    if (!response.ok) throw new Error()
    const body = await response.text()
    if (current.signal.aborted) return
    task.value = body ? JSON.parse(body) : undefined
    if (active.value) timer = window.setTimeout(() => request('poll'), 2000)
  } catch {
    if (!current.signal.aborted) error.value = '无法获取分析状态，请刷新后重试。'
  } finally {
    if (!current.signal.aborted) pending.value = false
  }
}
</script>

<template>
  <section v-if="media" aria-label="健身分析">
    <strong>{{ mediaId ? '健身分析' : '最近上传的视频 #' + media }}</strong>
    <p v-if="error" role="alert">{{ error }}</p>
    <button v-if="error" @click="request('latest')">刷新状态</button>
    <template v-else-if="active && task">
      <p role="status">{{ task.stageName }} · {{ task.progress }}%</p>
      <progress :value="task.progress" max="100" />
    </template>
    <template v-else-if="task?.status === 'SUCCESS'">
      <p role="status">分析完成</p>
      <a :href="endpoint + '/' + task.taskId + '/report'" download>下载分析报告 .md</a>
    </template>
    <template v-else>
      <p v-if="task?.errorMessage" role="alert">{{ task.errorMessage }}</p>
      <small>开始分析后，将向已配置的视觉模型发送训练视频抽帧。</small>
      <button :disabled="pending" @click="request('start')">{{ task ? '重新分析' : '开始分析' }}</button>
    </template>
  </section>
</template>

<style scoped>
section { display: grid; gap: 12px; padding: 18px; border-radius: 14px; background: #f5faf7; }
progress { width: 100%; accent-color: #087452; }
p { margin: 0; }
small { color: #46665c; }
a { color: #087452; font-weight: 600; }
</style>
