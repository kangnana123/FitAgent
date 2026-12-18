import { computed, onUnmounted, ref, shallowRef } from 'vue'
import {
  abandonUpload, hasUploadProgress, uploadVideoInChunks, validateVideoFile,
  type MediaFile, type Progress,
} from './chunkUpload'

/** 管理当前视频的选择、上传、暂停和放弃操作。 */
export function useVideoUpload(userId: number, expired: () => void) {
  const file = shallowRef<File>()
  const progress = ref<Progress>()
  const result = ref<MediaFile>()
  const error = ref('')
  const busy = ref(false)
  const resumable = ref(false)
  const paused = ref(false)
  const merging = computed(() => progress.value?.phase === 'merging')
  let controller: AbortController | undefined

  window.addEventListener('upload-expired', expired)
  onUnmounted(() => {
    controller?.abort()
    window.removeEventListener('upload-expired', expired)
  })

  /** 选择新文件时重置页面，保留其他文件的服务端进度。 */
  function select(next?: File) {
    if (busy.value || !next) return
    error.value = validateVideoFile(next)
    file.value = error.value ? undefined : next
    progress.value = result.value = undefined
    paused.value = false
    resumable.value = !!file.value && hasUploadProgress(next, userId)
  }

  /** 启动上传或从上次已确认的分片继续。 */
  async function start() {
    if (busy.value || !file.value) return
    busy.value = true
    paused.value = false
    progress.value = undefined
    error.value = ''
    controller = new AbortController()
    try {
      result.value = await uploadVideoInChunks(file.value, p => progress.value = p, controller.signal, userId)
    } catch (e) {
      if (controller.signal.aborted) paused.value = true
      else error.value = e instanceof Error ? e.message : '网络异常，请重试'
    } finally {
      resumable.value = hasUploadProgress(file.value, userId)
      busy.value = false
      controller = undefined
    }
  }

  /** 中断在途请求，保留续传凭据。 */
  function pause() {
    controller?.abort()
  }

  /** 服务端确认放弃后清空选择。 */
  async function abandon() {
    if (busy.value || !file.value) return
    busy.value = true
    try {
      await abandonUpload(file.value, userId)
      file.value = progress.value = undefined
      error.value = ''
      resumable.value = paused.value = false
    } catch (e) {
      error.value = e instanceof Error ? e.message : '放弃上传失败，请重试'
    } finally {
      busy.value = false
    }
  }

  return { file, progress, result, error, busy, resumable, paused, merging, select, start, pause, abandon }
}
