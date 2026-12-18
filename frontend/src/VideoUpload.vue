<script setup lang="ts">
import FitnessAnalysis from './FitnessAnalysis.vue'
import { formatBytes, formatDurationText } from './chunkUpload'
import { useVideoUpload } from './useVideoUpload'

const props = defineProps<{ userId: number }>()
const emit = defineEmits<{ back: [], expired: [] }>()
const { file, progress, result, error, busy, resumable, paused, merging, select, start, pause, abandon }
  = useVideoUpload(props.userId, () => emit('expired'))

/** 清空选择器以支持重新选择同一文件。 */
function pick(event: Event) {
  const input = event.target as HTMLInputElement
  select(input.files?.[0])
  input.value = ''
}
</script>

<template>
  <div @dragover.prevent @drop.prevent="select($event.dataTransfer?.files[0])">
    <h1>上传训练视频</h1>
    <label :class="{ busy }">
      <input type="file" accept=".mp4,.mov,.mkv,.avi,.webm,.m4v" :disabled="busy" @change="pick">
      <b>{{ file?.name || '选择视频或拖到这里' }}</b>
      <small>{{ file ? formatBytes(file.size) : 'MP4 · MOV · MKV · AVI · WEBM · M4V' }}</small>
      <small>{{ file ? '点击重新选择' : '单个文件最大 2 GB' }}</small>
    </label>
    <p v-if="result" role="status">上传成功 · 视频 #{{ result.id }} · {{ formatBytes(result.sizeBytes) }}</p>
    <template v-else>
      <div v-if="progress">
        <div class="row">
          <b>{{ paused ? '已暂停' : error ? '上传中断' : merging ? '合并并校验中' : '正在上传' }}</b>
          <span>{{ progress.percent }}%</span>
        </div>
        <progress :value="progress.uploadedBytes" :max="progress.totalBytes" />
        <div class="row">
          <small>{{ formatBytes(progress.uploadedBytes) }} / {{ formatBytes(progress.totalBytes) }}</small>
          <small>{{ progress.completedChunks }} / {{ progress.totalChunks }} 片</small>
        </div>
        <p v-if="busy && !merging">
          {{ progress.bytesPerSecond ? formatBytes(progress.bytesPerSecond) + '/s' : '测速中…' }}
          {{ progress.etaSeconds ? ' · 剩余约 ' + formatDurationText(progress.etaSeconds) : '' }}
          <small v-if="progress.retryingCount">正在重试 {{ progress.retryingCount }} 个分片</small>
        </p>
      </div>
      <p v-else-if="busy" role="status">正在处理上传任务…</p>
      <p v-else-if="resumable">检测到上传记录，将校验文件并续传。</p>
      <p v-else>刷新或断网后，重新选择同一文件即可续传。</p>
      <p v-if="error" role="alert">{{ error }}</p>
      <button v-if="busy" :disabled="merging" @click="pause">{{ merging ? '正在保存视频…' : '暂停上传' }}</button>
      <template v-else-if="file">
        <button @click="start">{{ error ? '重试上传' : resumable || paused ? '继续上传' : '开始上传' }}</button>
        <button v-if="resumable" type="button" @click="abandon">放弃上传</button>
      </template>
    </template>
    <FitnessAnalysis v-if="result || !file" :user-id="userId" :media-id="result?.id" />
    <button type="button" :disabled="busy" @click="emit('back')">返回首页</button>
  </div>
</template>

<style scoped>
label { display: grid; position: relative; gap: 8px; text-align: center; padding: 32px 12px;
  background: #f5faf7; border: 2px dashed #9abfad; border-radius: 16px; }
label:focus-within, label:hover { border-color: #087452; }
input { position: absolute; inset: 0; height: 100%; opacity: 0; cursor: pointer; margin: 0; }
.busy { opacity: .65; }
.row { display: flex; justify-content: space-between; }
small { color: #46665c; }
progress { width: 100%; accent-color: #087452; margin: 8px 0; }
p { font-size: 14px; line-height: 1.6; }
</style>
