/**
 * 工业质检 API
 *
 * 三个入口职责不同，不要混用：
 * - upload   ：图片落盘，换回 imageId（检测服务只吃本机绝对路径，浏览器给不了）
 * - detect   ：直连 YOLOv11n，毫秒级拿结构化结果，用于画框与快速看模型
 * - inspect  ：走 Agent 全流程，出报告 + 人工复核 + 规则验收，秒级到分钟级
 */
import { type ChenTask, type TaskScope } from './tasks'

const BASE = import.meta.env.VITE_GLOB_API_URL || ''

export interface UploadView {
  imageId: string
  imageName: string
  size: number
  imageUrl: string
}

export interface DefectBox {
  class_id?: number
  class?: string
  conf: number
  bbox: [number, number, number, number]
}

export interface DefectSummaryEntry {
  count: number
  max_conf: number
}

export interface DetectResult {
  status: string
  total?: number
  defects?: DefectBox[]
  summary?: Record<string, DefectSummaryEntry>
  elapsed_ms?: number
  model?: string
  device?: string
  reason?: string
  detail?: string
  hint?: string
  note?: string
}

export interface InspectPayload {
  imageId?: string
  imagePath?: string
  batchNo?: string
  reviewThreshold?: number
}

interface ApiResponse<T> {
  code: number
  message?: string
  data: T
}

async function readBody<T>(response: Response): Promise<T> {
  const body = (await response.json().catch(() => null)) as ApiResponse<T> | null
  if (!body)
    throw new Error(`HTTP ${response.status}`)
  if (body.code !== 0)
    throw new Error(body.message || '请求失败')
  return body.data
}

export const QualityApi = {
  async upload(file: File): Promise<UploadView> {
    const form = new FormData()
    form.append('file', file)
    const response = await fetch(`${BASE}/quality/upload`, { method: 'POST', body: form })
    if (response.status === 413)
      throw new Error('图片超过 20MB 限制')
    if (!response.ok)
      throw new Error(`上传失败 HTTP ${response.status}`)
    return readBody<UploadView>(response)
  },

  async detect(imageId: string, batchNo = ''): Promise<DetectResult> {
    const response = await fetch(`${BASE}/quality/detect`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ imageId, batchNo }),
    })
    if (!response.ok)
      throw new Error(`检测失败 HTTP ${response.status}`)
    return readBody<DetectResult>(response)
  },

  async inspect(scope: TaskScope, payload: InspectPayload): Promise<ChenTask> {
    const response = await fetch(`${BASE}/quality/inspect`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        ...payload,
        tenantId: scope.tenantId,
        userId: scope.userId,
        sessionId: scope.sessionId,
      }),
    })
    if (!response.ok)
      throw new Error(`提交失败 HTTP ${response.status}`)
    return readBody<ChenTask>(response)
  },

  imageUrl(imageId: string) {
    return `${BASE}/quality/image/${imageId}`
  },
}

/** 六类缺陷的展示元数据：顺序固定，颜色与检测框一致，避免前后端各写一份。 */
export interface DefectClassMeta {
  key: string
  label: string
  color: string
}

export const DEFECT_CLASSES: DefectClassMeta[] = [
  { key: 'Scratches', label: '擦花', color: '#D4537E' },
  { key: 'Dents', label: '碰凹', color: '#EF9F27' },
  { key: 'Peeling', label: '起皮', color: '#7F77DD' },
  { key: 'Bare_Metal', label: '漏底', color: '#378ADD' },
  { key: 'Dirty_Marks', label: '脏点', color: '#639922' },
  { key: 'Cracks', label: '裂纹', color: '#E24B4A' },
]

/** 检测服务可能返回英文类名或中文类名，统一归一化到 DEFECT_CLASSES 的 key。 */
export function normalizeClassName(raw?: string): string {
  if (!raw)
    return ''
  const hit = DEFECT_CLASSES.find(item => item.key === raw || item.label === raw)
  return hit ? hit.key : raw
}

export function classMeta(raw?: string): DefectClassMeta {
  const key = normalizeClassName(raw)
  return DEFECT_CLASSES.find(item => item.key === key) || { key, label: key || '未知', color: '#888780' }
}
