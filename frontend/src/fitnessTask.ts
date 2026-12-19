export interface Task {
  taskId: number
  status: 'PENDING' | 'RUNNING' | 'PAUSED' | 'SUCCESS' | 'FAILED'
  canRetry: boolean
  currentStage: string
  stageName: string
  progress: number
  errorMessage?: string
}

export const endpoint = '/api/fitness/analysis'

/** 操作冲突只回查原任务一次，和普通轮询共用响应处理，不重复提交。 */
export async function readTask(response: Response, taskId: number | undefined, signal: AbortSignal) {
  if (response.status === 409 && taskId && !signal.aborted) {
    response = await fetch(endpoint + '/' + taskId, { signal })
  }
  if (response.status === 401) window.dispatchEvent(new Event('upload-expired'))
  if (!response.ok) throw new Error()
  const body = await response.text()
  return body ? JSON.parse(body) as Task : undefined
}

/** 最后一步暂停时报告仍可能提交成功，继续观察该次收尾。 */
export function shouldPoll(task?: Task) {
  return task?.status === 'PENDING' || task?.status === 'RUNNING'
    || (task?.status === 'PAUSED' && task.currentStage === 'REPORT')
}
