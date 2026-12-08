<template>
  <el-dialog :model-value="true" title="设计预览" width="min(940px, 94vw)" append-to-body @close="emit('close')">
    <p>以下为合成凭证，用于检查纸张、组件和分页。</p>
    <div class="preview-controls">
      <label for="print-design-sample">样例</label>
      <el-select id="print-design-sample" v-model="sample" :disabled="loading" @change="showSample">
        <el-option label="普通分录" value="short" />
        <el-option label="多页分录" value="multiple" />
        <el-option label="单条超长分录" value="long" />
      </el-select>
      <template v-if="pages.length">
        <el-button :disabled="pageIndex === 0" @click="pageIndex--">上一页</el-button>
        <span aria-live="polite">第 {{ pageIndex + 1 }} / {{ pages.length }} 页</span>
        <el-button :disabled="pageIndex + 1 === pages.length" @click="pageIndex++">下一页</el-button>
      </template>
    </div>
    <p v-if="loading" role="status">正在加载标准打印字体</p>
    <el-button v-if="errorIndex !== null" @click="emit('locate', errorIndex)">定位组件</el-button>
    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon />
    <div v-if="page" class="preview-sheet">
      <svg :viewBox="'0 0 ' + page.widthMm + ' ' + page.heightMm" :width="page.widthMm + 'mm'"
        :height="page.heightMm + 'mm'" role="img" :aria-label="'合成凭证第 ' + page.pageNumber + ' 页'">
        <rect :width="page.widthMm" :height="page.heightMm" :fill="page.backgroundColor" />
        <template v-for="(block, index) in page.blocks" :key="index">
          <text v-if="block.kind === 'text'" :x="block.xMm" :y="block.yMm"
            :font-family="printDesignFontFamily" :font-size="block.style.fontSizePt * 25.4 / 72"
            :font-weight="block.style.fontWeight" :fill="block.style.textColor"
            dominant-baseline="text-before-edge" xml:space="preserve">{{ block.text }}</text>
          <rect v-else-if="block.kind === 'rect'" :x="block.xMm" :y="block.yMm" :width="block.widthMm"
            :height="block.heightMm" :fill="block.fillColor ?? 'none'" :stroke="block.strokeColor"
            :stroke-width="block.strokeWidthMm" />
          <line v-else-if="block.kind === 'line'" :x1="block.xMm" :y1="block.yMm" :x2="block.xMm + block.widthMm"
            :y2="block.yMm + block.heightMm" :stroke="block.strokeColor" :stroke-width="block.strokeWidthMm" />
          <image v-else :x="block.xMm" :y="block.yMm" :width="block.widthMm" :height="block.heightMm"
            :href="images[block.resourceId]?.url" />
        </template>
      </svg>
    </div>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, shallowRef } from 'vue'
import { loadPrintDesignFont, printDesignFontFamily } from '../utils/print-design-font'
import { isPrintImageReference, loadPrintDesignImage, type PrintDesignImage } from '../utils/print-design-images'
import { paginatePrintLayout, PrintLayoutComponentError, type PrintLayoutData, type PrintPage } from '../utils/print-layout-pagination'

type Sample = 'short' | 'multiple' | 'long'
const props = defineProps<{
  tenantCode: string
  templateId: string
  voucherType: string
  layout: { nodes: { type: string; resourceId?: string; resourceSha256?: string }[] }
  savedImages: Readonly<Record<string, { resourceSha256: string; versionId: string }>>
}>()
const emit = defineEmits<{ close: []; locate: [componentIndex: number] }>()
const pages = shallowRef<PrintPage[]>([])
const pageIndex = ref(0)
const page = computed(() => pages.value[pageIndex.value])
const error = ref('')
const errorIndex = ref<number | null>(null)
const loading = ref(true)
const sample = ref<Sample>('short')
const request = new AbortController()
let font: Awaited<ReturnType<typeof loadPrintDesignFont>> | undefined
const images = shallowRef<Record<string, PrintDesignImage>>({})

async function loadImages() {
  const resolved: Record<string, PrintDesignImage> = {}
  try {
    for (const [index, node] of props.layout.nodes.entries()) {
      if (node.type !== 'image' && node.type !== 'logo') continue
      if (!isPrintImageReference(node)) throw new PrintLayoutComponentError(index, '请先为图片选择已上传的原件')
      const existing = resolved[node.resourceId]
      if (existing) {
        if (existing.resourceSha256 !== node.resourceSha256) throw new PrintLayoutComponentError(index, '打印图片引用不一致')
        continue
      }
      const saved = props.savedImages[node.resourceId]
      const versionId = saved?.resourceSha256 === node.resourceSha256 ? saved.versionId : undefined
      try {
        resolved[node.resourceId] = await loadPrintDesignImage(props.tenantCode, props.templateId, node, versionId, request.signal)
      } catch (cause) {
        if (request.signal.aborted) throw cause
        throw new PrintLayoutComponentError(index, '无法读取或验证图片，请核对模板和图片权限')
      }
    }
    request.signal.throwIfAborted()
    images.value = resolved
  } catch (cause) {
    Object.values(resolved).forEach(image => URL.revokeObjectURL(image.url))
    throw cause
  }
}

function sampleVoucher(kind: Sample): PrintLayoutData {
  const count = kind === 'multiple' ? 48 : 1
  const total = kind === 'multiple' ? '48,000.00' : '1,000.00'
  const word = ({ REC: '收', PAY: '付', TRF: '转', 收款凭证: '收', 付款凭证: '付', 转账凭证: '转' } as Record<string, string>)[props.voucherType] ?? '记'
  const fieldValues = {
    companyName: '样例企业', voucherDate: '2026-05-18', voucherWord: word,
    voucherDisplayNo: word + '-202605-0003', voucherInternalNo: 'SAMPLE-0003',
    attachmentCount: '1', debitSubject: '1002 银行存款', creditSubject: '1002 银行存款',
    debitTotal: total, creditTotal: total, creatorName: '样例制单员', reviewerName: '样例复核员',
    posterName: '样例记账员', printDate: '2026-05-19'
  }
  const entries = Array.from({ length: count }, (_, index) => {
    const memo = kind === 'long'
      ? '该笔分录用于查看中文摘要换行及跨页续片效果。'.repeat(80) : '样例款项 ' + (index + 1)
    return [
      { entrySummary: memo, entrySubject: '1002 银行存款', entrySubjectCode: '1002',
        entrySubjectName: '银行存款', debitAmount: '1,000.00', creditAmount: '' },
      { entrySummary: '样例款项对应科目', entrySubject: '2202 应付账款', entrySubjectCode: '2202',
        entrySubjectName: '应付账款', debitAmount: '', creditAmount: '1,000.00' }
    ]
  }).flat()
  return { fields: fieldValues, entries, images: images.value }
}

function showSample() {
  if (!font || request.signal.aborted) return
  pages.value = []
  pageIndex.value = 0
  error.value = ''
  errorIndex.value = null
  try {
    pages.value = paginatePrintLayout(props.layout, sampleVoucher(sample.value), font.measure)
  } catch (cause) {
    errorIndex.value = cause instanceof PrintLayoutComponentError ? cause.componentIndex : null
    error.value = cause instanceof Error ? cause.message : '当前布局无法预览'
  }
}

onMounted(async () => {
  try {
    const loaded = await loadPrintDesignFont(props.tenantCode, request.signal)
    if (request.signal.aborted) {
      loaded.release()
      return
    }
    font = loaded
    await loadImages()
    showSample()
  } catch (cause) {
    if (!request.signal.aborted) {
      error.value = font ? '无法读取或验证布局中的图片，请核对模板和图片权限'
        : '无法读取或验证标准打印字体，请确认当前模板权限后重试'
      if (cause instanceof PrintLayoutComponentError) {
        errorIndex.value = cause.componentIndex
        error.value = cause.message
      }
    }
  } finally {
    if (!request.signal.aborted) loading.value = false
  }
})

onUnmounted(() => {
  request.abort()
  font?.release()
  Object.values(images.value).forEach(image => URL.revokeObjectURL(image.url))
})
</script>

<style scoped>
.preview-controls { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; margin-bottom: 14px; }
.preview-controls :deep(.el-select) { width: 160px; }
.preview-controls :deep(.el-button) { margin-left: 0; }
.preview-sheet { overflow: auto; padding: 14px; background: var(--el-fill-color-light); }
.preview-sheet svg { display: block; height: auto; max-width: 100%; margin-inline: auto; box-shadow: 0 2px 8px #0002; }
</style>
