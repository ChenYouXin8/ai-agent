<script setup lang='ts'>
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import {
  NButton,
  NInput,
  NSlider,
  NTag,
  useMessage,
} from 'naive-ui'
import MarkdownIt from 'markdown-it'
import {
  DEFECT_CLASSES,
  QualityApi,
  classMeta,
  normalizeClassName,
  type DefectBox,
  type DetectResult,
  type UploadView,
} from '@/api/quality'
import { TaskApi, type ChenTask } from '@/api/tasks'
import { SvgIcon } from '@/components/common'
import { useWorkspaceStore } from '@/store'

const message = useMessage()
const workspaceStore = useWorkspaceStore()
const scope = workspaceStore.scope

const md = new MarkdownIt({ html: false, linkify: false, breaks: true })
// markdown-it 用 Node 内置 punycode 处理国际化域名，浏览器构建里该模块被外部化为空对象。
// 报告里出现的图片/链接路径（含 Windows 反斜杠）不需要 IDN 转换，直接把归一化改成恒等，
// 否则 normalizeLink 一被调用就会在空对象上取方法而抛错。
md.normalizeLink = (url: string) => url
md.normalizeLinkText = (url: string) => url

function escapeHtml(text: string) {
  return text.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
}

function renderMarkdown(text?: string) {
  if (!text)
    return ''
  // 卡片标题已经写了「质检报告」，报告正文再顶一个同名标题会重复，去掉首行的报告标题
  // （模型可能写成 "# 质检报告" 或 "## 工业铝型材表面质检报告"，两者都命中）
  const cleaned = text
    .replace(/^\s*#{1,3}\s*[^\n]*质检报告[^\n]*\n/, '')
    // 报告里的图片引用指向服务器本地路径，浏览器加载不了；原图已在上方展示，直接去掉
    .replace(/!\[[^\]]*\]\([^)]*\)/g, '')
    // 去掉因此变空的「图片:」条目，避免留下一个只有冒号的项目符号
    .replace(/^[-*]\s*\*{0,2}图片\*{0,2}\s*[:：]\s*$/gm, '')
  try {
    return md.render(cleaned)
  }
  catch {
    // 渲染失败时退回纯文本，宁可样式丢失也不能让整页白屏
    return `<pre style="white-space:pre-wrap">${escapeHtml(cleaned)}</pre>`
  }
}

const fileInput = ref<HTMLInputElement | null>(null)
const uploaded = ref<UploadView | null>(null)
const imageSrc = ref('')
const naturalSize = ref({ w: 0, h: 0 })
const batchNo = ref(defaultBatchNo())
const threshold = ref(0.6)
const dragging = ref(false)

const uploading = ref(false)
const detecting = ref(false)
const submitting = ref(false)
const approving = ref(false)

const detectResult = ref<DetectResult | null>(null)
const task = ref<ChenTask | null>(null)
const activeClass = ref('')
const taskCardRef = ref<HTMLElement | null>(null)

let pollTimer: ReturnType<typeof setInterval> | null = null

function defaultBatchNo() {
  const d = new Date()
  const pad = (n: number) => String(n).padStart(2, '0')
  return `BATCH-${d.getFullYear()}${pad(d.getMonth() + 1)}${pad(d.getDate())}-${pad(d.getHours())}${pad(d.getMinutes())}`
}

const detectingFailed = computed(() => detectResult.value?.status === 'error')

const boxes = computed(() => {
  const list = detectResult.value?.defects || []
  return list.map((box, index) => ({
    ...box,
    index: index + 1,
    meta: classMeta(box.class),
  }))
})

const total = computed(() => detectResult.value?.total ?? boxes.value.length)

const maxConfidence = computed(() => {
  if (!boxes.value.length)
    return 0
  return Math.max(...boxes.value.map(box => box.conf))
})

const classRows = computed(() => {
  const summary = detectResult.value?.summary || {}
  return DEFECT_CLASSES.map((meta) => {
    const entry = summary[meta.key]
      || summary[Object.keys(summary).find(key => normalizeClassName(key) === meta.key) || '']
    return {
      ...meta,
      count: entry?.count ?? 0,
      maxConf: entry?.max_conf ?? 0,
    }
  })
})

const activeSteps = computed(() => task.value?.steps ?? [])
// 与后端 QualityReportValidator 保持同一口径：取最终执行步的报告，而不是固定第 1 步。
// 执行步提前收尾时，运行时会追加「补救与修正」，报告落在序号更高的步骤上。
const reportStep = computed(() => {
  const candidates = activeSteps.value.filter(step =>
    (step.approvalStatus === 'NONE' || !step.approvalStatus)
    && !!step.output
    && (step.sequence === 1 || (step.output || '').includes('检出总数')))
  return candidates.sort((a, b) => (b.sequence || 0) - (a.sequence || 0))[0]
})
const report = computed(() => reportStep.value?.output || '')
const reviewNote = computed(() => activeSteps.value.find(step => step.sequence === 2)?.output || '')
const reportHtml = computed(() => renderMarkdown(report.value))
const reviewHtml = computed(() => renderMarkdown(reviewNote.value))
const pendingApproval = computed(() => !!task.value
  && task.value.status === 'WAITING_USER'
  && !!task.value.steps?.some(step => step.approvalStatus === 'PENDING'))
const taskRunning = computed(() => ['QUEUED', 'PLANNING', 'RUNNING', 'REVIEWING'].includes(task.value?.status || ''))

function statusLabel(status?: string) {
  const map: Record<string, string> = {
    CREATED: '已创建',
    QUEUED: '排队中',
    PLANNING: '规划中',
    RUNNING: '执行中',
    PAUSED: '已暂停',
    WAITING_USER: '等待人工复核',
    REVIEWING: '验收中',
    COMPLETED: '已完成',
    FAILED: '失败',
    CANCELLED: '已取消',
  }
  return map[status || ''] || status || ''
}

function statusTagType(status?: string) {
  switch (status) {
    case 'COMPLETED':
      return 'success'
    case 'FAILED':
      return 'error'
    case 'WAITING_USER':
      return 'warning'
    case 'RUNNING':
    case 'PLANNING':
    case 'QUEUED':
    case 'REVIEWING':
      return 'info'
    default:
      return 'default'
  }
}

function stepStatusLabel(status?: string, approvalStatus?: string, approvalNote?: string) {
  if (status === 'SKIPPED' && approvalNote?.includes('自动放行'))
    return '自动放行'
  if (approvalStatus === 'PENDING')
    return '等待人工确认'
  if (approvalStatus === 'APPROVED')
    return '已批准'
  const map: Record<string, string> = {
    RUNNING: '正在执行',
    COMPLETED: '已完成',
    FAILED: '失败',
    PENDING: '待执行',
    SKIPPED: '已跳过',
  }
  return map[status || ''] || status || '待执行'
}

function formatSize(bytes: number) {
  if (!bytes)
    return '—'
  if (bytes < 1024 * 1024)
    return `${(bytes / 1024).toFixed(0)} KB`
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`
}

function boxStyle(box: DefectBox & { meta: { color: string } }) {
  const width = naturalSize.value.w || 1
  const height = naturalSize.value.h || 1
  const [x1, y1, x2, y2] = box.bbox
  return {
    left: `${(x1 / width) * 100}%`,
    top: `${(y1 / height) * 100}%`,
    width: `${((x2 - x1) / width) * 100}%`,
    height: `${((y2 - y1) / height) * 100}%`,
    borderColor: box.meta.color,
  }
}

function onImageLoad(event: Event) {
  const img = event.target as HTMLImageElement
  naturalSize.value = { w: img.naturalWidth, h: img.naturalHeight }
}

function pickFile() {
  fileInput.value?.click()
}

async function handleFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (file)
    await uploadFile(file)
}

async function handleDrop(event: DragEvent) {
  dragging.value = false
  const file = event.dataTransfer?.files?.[0]
  if (file)
    await uploadFile(file)
}

async function uploadFile(file: File) {
  if (!file.type.startsWith('image/')) {
    message.error('请选择图片文件（jpg / png / bmp / webp）')
    return
  }
  uploading.value = true
  stopPolling()
  detectResult.value = null
  task.value = null
  naturalSize.value = { w: 0, h: 0 }
  try {
    const view = await QualityApi.upload(file)
    uploaded.value = view
    imageSrc.value = QualityApi.imageUrl(view.imageId)
    // 上传即检测：让「模型看到什么」先于「Agent 说什么」呈现，避免等待 LLM 时没有反馈
    await runDetect()
  }
  catch (error: any) {
    message.error(error?.message || '上传失败')
  }
  finally {
    uploading.value = false
  }
}

async function runDetect() {
  if (!uploaded.value || detecting.value)
    return
  detecting.value = true
  try {
    const result = await QualityApi.detect(uploaded.value.imageId, batchNo.value)
    detectResult.value = result
    if (result.status === 'error')
      message.warning(result.detail || '检测服务返回错误，请确认 8010 已启动')
  }
  catch (error: any) {
    detectResult.value = { status: 'error', detail: error?.message || '检测请求失败' }
    message.error(error?.message || '检测失败')
  }
  finally {
    detecting.value = false
  }
}

async function submitInspection() {
  if (!uploaded.value || submitting.value)
    return
  submitting.value = true
  try {
    const created = await QualityApi.inspect(scope, {
      imageId: uploaded.value.imageId,
      batchNo: batchNo.value,
      reviewThreshold: threshold.value,
    })
    task.value = created
    startPolling(created.taskId)
    workspaceStore.loadTasks()
    message.success('已提交质检任务')
  }
  catch (error: any) {
    message.error(error?.message || '提交失败')
  }
  finally {
    submitting.value = false
  }
}

async function refreshTask(id: string) {
  try {
    task.value = await TaskApi.get(scope, id)
    if (['COMPLETED', 'FAILED', 'CANCELLED'].includes(task.value.status))
      stopPolling()
  }
  catch {
    // 轮询失败不打断界面，下一轮继续
  }
}

function startPolling(id: string) {
  stopPolling()
  pollTimer = setInterval(() => refreshTask(id), 2500)
}

function stopPolling() {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

async function approve() {
  if (!task.value || approving.value)
    return
  approving.value = true
  try {
    await TaskApi.approve(scope, task.value.taskId, '质检工作台人工复核批准')
    await refreshTask(task.value.taskId)
    message.success('已批准，任务继续执行')
  }
  catch (error: any) {
    message.error(error?.message || '批准失败')
  }
  finally {
    approving.value = false
  }
}

async function reject() {
  if (!task.value)
    return
  try {
    await TaskApi.reject(scope, task.value.taskId, '质检工作台人工驳回')
    await refreshTask(task.value.taskId)
    message.warning('已驳回')
  }
  catch (error: any) {
    message.error(error?.message || '驳回失败')
  }
}

function reset() {
  stopPolling()
  uploaded.value = null
  imageSrc.value = ''
  detectResult.value = null
  task.value = null
  naturalSize.value = { w: 0, h: 0 }
  batchNo.value = defaultBatchNo()
}

// 任务卡片在长页面底部，等到需要人工确认时自动滚过去，避免用户以为卡住了
watch(pendingApproval, (value) => {
  if (value)
    nextTick(() => taskCardRef.value?.scrollIntoView({ behavior: 'smooth', block: 'center' }))
})

onBeforeUnmount(stopPolling)
</script>

<template>
  <div class="flex flex-col h-full min-w-0 bg-white text-neutral-900 dark:bg-[#101014] dark:text-neutral-100">
    <header class="flex items-center justify-between flex-none h-14 px-4 border-b border-neutral-200/80 dark:border-neutral-800">
      <div class="flex items-center gap-2.5 min-w-0">
        <span class="flex items-center justify-center w-8 h-8 rounded-xl bg-neutral-900 text-white dark:bg-white dark:text-neutral-900">
          <SvgIcon icon="ri:scan-2-line" class="text-base" />
        </span>
        <div class="min-w-0">
          <div class="text-[15px] font-semibold leading-tight truncate">质检工作台</div>
          <div class="text-[11px] text-neutral-400 truncate">铝型材表面缺陷 · YOLOv11n 六类</div>
        </div>
      </div>
      <div class="flex items-center gap-2">
        <span class="flex items-center gap-1.5 text-[11px] text-neutral-400">
          <span
            class="w-1.5 h-1.5 rounded-full"
            :class="detectingFailed ? 'bg-red-500' : detectResult ? 'bg-emerald-500' : 'bg-neutral-300 dark:bg-neutral-600'"
          />
          {{ detectingFailed ? '检测服务异常' : detectResult ? '检测服务正常' : '未检测' }}
        </span>
        <NButton v-if="uploaded" size="small" secondary @click="reset">清空</NButton>
      </div>
    </header>

    <main class="flex-1 min-h-0 overflow-y-auto">
      <div class="grid gap-5 px-4 py-5 mx-auto max-w-[1280px] lg:grid-cols-[340px_1fr] sm:px-6">
        <!-- 左：控制面板 -->
        <aside class="space-y-4">
          <input ref="fileInput" type="file" accept="image/*" class="hidden" @change="handleFileChange">

          <div
            class="relative flex flex-col items-center justify-center px-4 py-6 text-center transition border-2 border-dashed cursor-pointer rounded-2xl"
            :class="dragging
              ? 'border-neutral-900 bg-neutral-50 dark:border-white dark:bg-white/5'
              : 'border-neutral-200 hover:border-neutral-300 dark:border-neutral-700 dark:hover:border-neutral-600'"
            @click="pickFile"
            @dragover.prevent="dragging = true"
            @dragleave.prevent="dragging = false"
            @drop.prevent="handleDrop"
          >
            <template v-if="!uploaded">
              <span class="flex items-center justify-center w-11 h-11 rounded-xl bg-neutral-100 text-neutral-400 dark:bg-neutral-800 dark:text-neutral-500">
                <SvgIcon :icon="uploading ? 'ri:loader-4-line' : 'ri:upload-cloud-2-line'" class="text-xl" :class="uploading ? 'animate-spin' : ''" />
              </span>
              <div class="mt-3 text-sm font-medium">{{ uploading ? '正在上传…' : '上传待检图片' }}</div>
              <div class="mt-1 text-[11px] leading-5 text-neutral-400">点击选择或拖拽到此处<br>支持 jpg / png / bmp / webp，最大 20MB</div>
            </template>
            <template v-else>
              <img :src="imageSrc" alt="待检图片" class="object-cover w-full h-32 rounded-xl">
              <div class="w-full mt-3 text-left">
                <div class="text-xs font-medium truncate">{{ uploaded.imageName || '未命名图片' }}</div>
                <div class="mt-0.5 text-[11px] text-neutral-400">{{ formatSize(uploaded.size) }} · 点击可重新选择</div>
              </div>
            </template>
          </div>

          <div class="p-4 border rounded-2xl border-neutral-200/80 dark:border-neutral-800">
            <div class="space-y-3">
              <div>
                <label class="block mb-1.5 text-[11px] font-medium text-neutral-500">批次号</label>
                <NInput v-model:value="batchNo" size="small" placeholder="BATCH-20261130-0845" />
              </div>
              <div>
                <div class="flex items-center justify-between mb-1.5">
                  <label class="text-[11px] font-medium text-neutral-500">低置信度复核阈值</label>
                  <span class="text-[11px] font-semibold tabular-nums">{{ threshold.toFixed(2) }}</span>
                </div>
                <NSlider v-model:value="threshold" :min="0.3" :max="0.9" :step="0.05" />
                <div class="mt-1 text-[10px] leading-4 text-neutral-400">任一类最高置信度低于该值，或检出裂纹时，必须人工复核</div>
              </div>
            </div>
          </div>

          <div class="space-y-2">
            <NButton
              type="primary"
              block
              :loading="submitting"
              :disabled="!uploaded || uploading || detecting"
              @click="submitInspection"
            >
              {{ submitting ? '提交中…' : '提交质检任务' }}
            </NButton>
            <NButton block secondary :loading="detecting" :disabled="!uploaded || uploading" @click="runDetect">
              {{ detecting ? '检测中…' : '重新检测' }}
            </NButton>
          </div>

          <div class="p-3.5 rounded-2xl bg-neutral-50 dark:bg-[#17171c]">
            <div class="text-[11px] font-medium text-neutral-500">三步流程</div>
            <ol class="mt-2 space-y-1.5 text-[11px] leading-5 text-neutral-400">
              <li>1. 上传图片 → 后端落盘，换回 imageId</li>
              <li>2. 直连检测 → 毫秒级出框，先看模型结论</li>
              <li>3. 提交任务 → Agent 出报告，人工复核后验收</li>
            </ol>
          </div>
        </aside>

        <!-- 右：结果 -->
        <section class="min-w-0 space-y-4">
          <div v-if="!uploaded" class="flex flex-col items-center justify-center py-24 text-center border rounded-2xl border-neutral-200/80 dark:border-neutral-800">
            <span class="flex items-center justify-center w-12 h-12 rounded-2xl bg-neutral-100 text-neutral-300 dark:bg-neutral-800 dark:text-neutral-600">
              <SvgIcon icon="ri:image-line" class="text-2xl" />
            </span>
            <div class="mt-4 text-sm font-medium">还没有待检图片</div>
            <p class="max-w-sm mt-1.5 text-xs leading-6 text-neutral-400">
              上传一张铝型材表面图片，系统会先跑一次模型检测，再由 Agent 生成带处置结论的质检报告。
            </p>
          </div>

          <template v-else>
            <!-- 图像 + 检测框 -->
            <div class="p-3 border rounded-2xl border-neutral-200/80 dark:border-neutral-800">
              <div class="relative w-full overflow-hidden rounded-xl bg-neutral-100 dark:bg-neutral-900">
                <img :src="imageSrc" alt="检测结果" class="block w-full h-auto" @load="onImageLoad">
                <div
                  v-for="box in boxes"
                  :key="box.index"
                  class="absolute border-2 rounded-sm transition-opacity"
                  :class="activeClass && activeClass !== box.meta.key ? 'opacity-25' : 'opacity-100'"
                  :style="boxStyle(box)"
                >
                  <span
                    class="absolute left-0 px-1 text-[10px] font-medium leading-4 text-white rounded-sm -top-5 whitespace-nowrap"
                    :style="{ backgroundColor: box.meta.color }"
                  >
                    {{ box.meta.label }} {{ box.conf.toFixed(3) }}
                  </span>
                </div>
                <div v-if="detecting" class="absolute inset-0 flex items-center justify-center bg-white/60 dark:bg-black/40">
                  <SvgIcon icon="ri:loader-4-line" class="text-2xl text-neutral-500 animate-spin" />
                </div>
              </div>

              <div class="flex flex-wrap items-center gap-x-4 gap-y-1 mt-3 px-1 text-[11px] text-neutral-400">
                <span v-if="detectResult?.status === 'ok'">
                  检出 <b class="font-semibold text-neutral-700 dark:text-neutral-200">{{ total }}</b> 处 ·
                  全局最高置信度 <b class="font-semibold text-neutral-700 dark:text-neutral-200">{{ maxConfidence.toFixed(4) }}</b>
                </span>
                <span v-if="detectResult?.elapsed_ms">推理 {{ detectResult.elapsed_ms }} ms</span>
                <span v-if="detectResult?.model">{{ detectResult.model }}</span>
                <span v-if="detectResult?.device">{{ detectResult.device }}</span>
              </div>

              <div v-if="detectingFailed" class="flex items-start gap-2 p-3 mt-3 text-xs border rounded-xl border-red-200 bg-red-50 text-red-700 dark:border-red-500/20 dark:bg-red-500/10 dark:text-red-300">
                <SvgIcon icon="ri:error-warning-line" class="flex-none mt-0.5" />
                <div>
                  <div class="font-medium">检测服务不可用</div>
                  <div class="mt-0.5 leading-5 opacity-80">{{ detectResult?.detail || detectResult?.reason }}</div>
                  <div class="mt-1 leading-5 opacity-60">{{ detectResult?.hint || '请确认 127.0.0.1:8010 已启动' }}</div>
                </div>
              </div>
            </div>

            <!-- 六类统计 -->
            <div v-if="detectResult?.status === 'ok'" class="p-4 border rounded-2xl border-neutral-200/80 dark:border-neutral-800">
              <div class="flex items-center justify-between">
                <div class="text-sm font-medium">六类缺陷统计</div>
                <span class="text-[11px] text-neutral-400">悬停查看对应检测框</span>
              </div>
              <div class="mt-3 overflow-hidden border rounded-xl border-neutral-200/80 dark:border-neutral-800">
                <table class="w-full text-sm">
                  <thead>
                    <tr class="text-[11px] text-left text-neutral-400 bg-neutral-50 dark:bg-[#17171c]">
                      <th class="px-3 py-2 font-medium">类别</th>
                      <th class="px-3 py-2 font-medium text-right">数量</th>
                      <th class="px-3 py-2 font-medium text-right">最高置信度</th>
                      <th class="px-3 py-2 font-medium">状态</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr
                      v-for="row in classRows"
                      :key="row.key"
                      class="border-t border-neutral-100 dark:border-neutral-800/80"
                      :class="row.count > 0 ? 'cursor-pointer hover:bg-neutral-50 dark:hover:bg-white/5' : ''"
                      @mouseenter="activeClass = row.count > 0 ? row.key : ''"
                      @mouseleave="activeClass = ''"
                    >
                      <td class="px-3 py-2">
                        <span class="inline-flex items-center gap-2">
                          <span class="w-2 h-2 rounded-full" :style="{ backgroundColor: row.color }" />
                          <span class="text-[13px]">{{ row.label }}</span>
                          <span class="text-[10px] text-neutral-400">{{ row.key }}</span>
                        </span>
                      </td>
                      <td class="px-3 py-2 text-right tabular-nums">{{ row.count }}</td>
                      <td class="px-3 py-2 text-right tabular-nums">{{ row.maxConf.toFixed(4) }}</td>
                      <td class="px-3 py-2">
                        <NTag v-if="row.count > 0" size="small" type="warning" round :bordered="false">检出</NTag>
                        <span v-else class="text-[11px] text-neutral-400">未检出</span>
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
              <p v-if="total === 0" class="mt-3 text-[11px] leading-5 text-amber-600 dark:text-amber-400">
                未检出缺陷 ≠ 合格。模型没看到只代表漏检概率，仍需人工抽样确认。
              </p>
            </div>

            <!-- 任务进度 -->
            <div v-if="task" ref="taskCardRef" class="p-4 border rounded-2xl border-neutral-200/80 dark:border-neutral-800">
              <div class="flex flex-wrap items-center gap-2">
                <div class="text-sm font-medium">质检任务</div>
                <NTag size="small" :type="statusTagType(task.status)" round :bordered="false">{{ statusLabel(task.status) }}</NTag>
                <span class="text-[11px] text-neutral-400">{{ task.taskId }}</span>
                <span class="flex-1" />
                <span v-if="taskRunning" class="flex items-center gap-1 text-[11px] text-neutral-400">
                  <SvgIcon icon="ri:loader-4-line" class="text-sm animate-spin" /> 处理中
                </span>
              </div>

              <div class="mt-3 space-y-1.5">
                <div
                  v-for="step in activeSteps"
                  :key="step.stepId"
                  class="flex items-center gap-2.5 px-2.5 py-2 rounded-xl"
                  :class="step.approvalStatus === 'PENDING' ? 'bg-amber-50 dark:bg-amber-500/10' : ''"
                >
                  <SvgIcon
                    :icon="step.status === 'COMPLETED' ? 'ri:check-line' : step.status === 'SKIPPED' ? 'ri:shield-check-line' : step.status === 'FAILED' ? 'ri:close-line' : step.approvalStatus === 'PENDING' ? 'ri:shield-check-line' : step.status === 'RUNNING' ? 'ri:loader-4-line' : 'ri:checkbox-blank-circle-line'"
                    class="flex-none text-sm"
                    :class="[
                      step.status === 'COMPLETED' || step.status === 'SKIPPED' ? 'text-emerald-500' : step.status === 'FAILED' ? 'text-red-500' : step.approvalStatus === 'PENDING' ? 'text-amber-500' : 'text-neutral-400',
                      step.status === 'RUNNING' ? 'animate-spin' : '',
                    ]"
                  />
                  <span class="flex-1 min-w-0 text-[13px] truncate">{{ step.title }}</span>
                  <span class="flex-none text-[10px] text-neutral-400">{{ stepStatusLabel(step.status, step.approvalStatus, step.approvalNote) }}</span>
                </div>
              </div>

              <div v-if="pendingApproval" class="flex flex-wrap items-center gap-3 p-3 mt-3 border rounded-xl border-amber-200 bg-amber-50 dark:border-amber-500/20 dark:bg-amber-500/10">
                <SvgIcon icon="ri:shield-check-line" class="text-amber-600 dark:text-amber-400" />
                <div class="flex-1 min-w-0">
                  <div class="text-xs font-medium text-amber-800 dark:text-amber-300">等待人工复核</div>
                  <div class="mt-0.5 text-[11px] leading-5 text-amber-700/80 dark:text-amber-200/70">
                    Agent 已出具检测报告。批准后才会写入复核结论并完成验收。
                  </div>
                </div>
                <div class="flex gap-2">
                  <NButton size="small" type="warning" :loading="approving" @click="approve">批准</NButton>
                  <NButton size="small" secondary @click="reject">驳回</NButton>
                </div>
              </div>
            </div>

            <!-- 报告 -->
            <div v-if="report" class="p-4 border rounded-2xl border-neutral-200/80 dark:border-neutral-800">
              <div class="flex items-center justify-between">
                <div class="text-sm font-medium">质检报告</div>
                <span class="text-[11px] text-neutral-400">由 Agent 基于检测结果生成</span>
              </div>
              <div class="mt-3 text-[13px] leading-6 report" v-html="reportHtml" />
            </div>

            <!-- 复核记录：内容通常是报告的复述，默认折叠，避免与上方报告重复占屏 -->
            <details v-if="reviewHtml" class="p-4 border rounded-2xl border-neutral-200/80 dark:border-neutral-800">
              <summary class="text-sm font-medium cursor-pointer select-none">人工复核记录</summary>
              <div class="mt-3 text-[13px] leading-6 report" v-html="reviewHtml" />
            </details>

            <!-- 验收 -->
            <div v-if="task?.review" class="p-4 border rounded-2xl border-neutral-200/80 dark:border-neutral-800">
              <div class="flex items-center justify-between gap-3">
                <div class="text-sm font-medium">规则验收</div>
                <NTag size="small" :type="task.review.passed ? 'success' : 'warning'" round :bordered="false">
                  {{ task.review.passed ? 'PASS' : 'NEEDS REPAIR' }}
                </NTag>
              </div>
              <p class="mt-2 text-xs leading-5 text-neutral-600 dark:text-neutral-300">{{ task.review.feedback }}</p>
              <p v-if="task.review.missingItems" class="mt-1 text-[11px] text-amber-600 dark:text-amber-400">缺失项：{{ task.review.missingItems }}</p>
            </div>
          </template>
        </section>
      </div>
    </main>
  </div>
</template>

<style scoped>
:deep(.report h1) {
  font-size: 15px;
  font-weight: 600;
  margin: 4px 0 10px;
}
:deep(.report h2) {
  font-size: 14px;
  font-weight: 600;
  margin: 14px 0 8px;
}
:deep(.report h3) {
  font-size: 13px;
  font-weight: 600;
  margin: 12px 0 6px;
}
:deep(.report p) {
  margin: 6px 0;
}
:deep(.report ul),
:deep(.report ol) {
  margin: 6px 0;
  padding-left: 18px;
  list-style: disc;
}
:deep(.report li) {
  margin: 2px 0;
}
:deep(.report strong) {
  font-weight: 600;
}
:deep(.report table) {
  width: 100%;
  border-collapse: collapse;
  margin: 8px 0;
  font-size: 12px;
}
:deep(.report th),
:deep(.report td) {
  border: 1px solid rgba(0, 0, 0, 0.08);
  padding: 4px 8px;
  text-align: left;
}
:deep(.report code) {
  background: rgba(0, 0, 0, 0.05);
  padding: 1px 4px;
  border-radius: 4px;
  font-size: 12px;
}
</style>
