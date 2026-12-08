<template>
  <el-dialog :model-value="true" title="编辑打印布局" width="min(1240px, 95vw)"
    :before-close="closeDialog" @close="emit('close')">
    <p v-if="loading" role="status">正在读取当前布局</p>
    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon />
    <el-button v-if="canDefineLayout && !loading" @click="defineLayout">填写新布局</el-button>
    <div v-if="layout" class="layout-designer">
    <aside aria-label="组件">
      <h3>组件</h3>
      <div class="palette">
        <el-button v-for="item in palette" :key="item.type" :disabled="editingBlocked || (item.type === 'entryTable' && hasEntries)"
          :draggable="!editingBlocked" @dragstart="startAddDrag($event, item.type)" @click="addNode(item.type)">
          {{ item.label }}
        </el-button>
      </div>
    </aside>
    <section class="paper-section" aria-label="布局画布" :inert="editingBlocked">
      <PrintLayoutCanvas :paper="layout.paper" :nodes="layout.nodes" :active-id="selectedId" :image-sources="imageSources"
        @select="selectedId = $event" @change="changeGeometry" @add="addNode" />
    </section>
    <aside class="layout-properties" aria-label="布局属性">
    <el-form label-width="110px" :disabled="editingBlocked">
      <el-form-item label="模板名称" required>
        <el-input v-model="name" />
      </el-form-item>
      <el-form-item label="纸张类型">
        <el-select :model-value="layout.paper.paperKind" @change="setPaperKind">
          <el-option label="A4" value="A4" />
          <el-option label="自定义" value="CUSTOM" />
          <el-option v-if="otherKind" :label="otherKind" :value="otherKind" />
        </el-select>
      </el-form-item>
      <el-form-item label="纸张方向">
        <el-select :model-value="layout.paper.orientation" @change="setOrientation">
          <el-option label="纵向" value="PORTRAIT" />
          <el-option label="横向" value="LANDSCAPE" />
        </el-select>
      </el-form-item>
      <el-form-item v-for="field in measurements" :key="field.key" :label="field.label">
        <el-input-number v-model="layout.paper[field.key]" :min="field.minimum"
          :step="1" :disabled="(field.key === 'widthMm' || field.key === 'heightMm') && layout.paper.paperKind === 'A4'" />
        <span class="measurement-unit">毫米</span>
      </el-form-item>
      <template v-if="selected">
        <h3>第{{ selectedIndex + 1 }}个组件的属性</h3>
        <div class="node-actions">
          <el-button size="small" :disabled="!canMoveLayer(-1)" @click="moveLayer(-1)">下移一层</el-button>
          <el-button size="small" :disabled="!canMoveLayer(1)" @click="moveLayer(1)">上移一层</el-button>
          <el-button size="small" :disabled="selected.type === 'entryTable'" @click="copyNode">复制</el-button>
          <el-button size="small" type="danger" plain @click="removeNode">删除</el-button>
        </div>
        <el-form-item v-for="field in geometryFields" :key="field.key" :label="field.label">
          <el-input-number :model-value="selected[field.key]" :min="0" :step="1"
            @change="changeSelectedDimension(field.key, $event)" />
          <span class="measurement-unit">毫米</span>
        </el-form-item>
        <el-form-item label="显示页">
          <el-select v-model="selected.repeatScope">
            <el-option label="首页" value="FIRST" />
            <el-option label="每页" value="EVERY" />
            <el-option label="末页" value="LAST" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="selected.type === 'text'" label="固定文本">
          <el-input v-model="selected.text" type="textarea" />
        </el-form-item>
        <el-form-item v-if="selected.type === 'field'" label="绑定字段">
          <el-select v-model="selected.fieldKey" filterable>
            <el-option v-for="field in visibleFields" :key="field[0]" :value="field[0]" :label="field[1]" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="selected.type === 'field' || selected.type === 'entryTable'" label="显示名称">
          <el-input v-model="selected.label" />
        </el-form-item>
        <el-form-item v-if="selected.type === 'image' || selected.type === 'logo'" label="图片原件">
          <input type="file" accept="image/png,image/jpeg" :disabled="editingBlocked || !canUseImages"
            aria-label="上传 PNG 或 JPEG 图片" @change="chooseImage" />
          <span v-if="uploading" role="status">正在上传并核验图片</span>
          <span v-else-if="selected.resourceId && imageSources[selected.resourceId]">图片已就绪</span>
          <span v-else>请选择图片</span>
        </el-form-item>
        <el-form-item label="字号">
          <el-input-number :model-value="selected.style?.fontSizePt" :min="1" @change="setNodeStyle('fontSizePt', $event)" />
          <span class="measurement-unit">磅</span>
        </el-form-item>
        <el-form-item label="加粗">
          <el-switch :model-value="selected.style?.bold ?? selected.style?.fontWeight === 700"
            @change="setNodeWeight($event === true)" />
        </el-form-item>
        <el-form-item label="对齐">
          <el-select :model-value="selected.style?.alignment" @change="setNodeStyle('alignment', $event)">
            <el-option v-for="item in alignments" :key="item.value" :value="item.value" :label="item.label" />
          </el-select>
        </el-form-item>
        <el-form-item label="自动换行">
          <el-switch :model-value="selected.style?.wrap ?? false" @change="setNodeStyle('wrap', $event)" />
        </el-form-item>
        <el-form-item label="行高">
          <el-input-number :model-value="selected.style?.lineHeight" :min="0.01" :step="0.1"
            @change="setNodeStyle('lineHeight', $event)" />
        </el-form-item>
        <el-form-item label="线条宽度">
          <el-input-number :model-value="selected.style?.strokeWidthMm" :min="0" :step="0.1"
            @change="setNodeStyle('strokeWidthMm', $event)" />
          <span class="measurement-unit">毫米</span>
        </el-form-item>
        <el-form-item label="边线颜色">
          <el-color-picker :model-value="selected.style?.borderColor" @change="setNodeStyle('borderColor', $event ?? undefined)" />
        </el-form-item>
        <template v-if="selected.type === 'entryTable' && selected.columns">
          <h3>分录表格</h3>
          <el-form-item label="表头高度">
            <el-input-number v-model="selected.headerHeightMm" :min="0.01" :step="1" /><span class="measurement-unit">毫米</span>
          </el-form-item>
          <el-form-item label="分录最小行高">
            <el-input-number v-model="selected.minRowHeightMm" :min="0.01" :step="1" /><span class="measurement-unit">毫米</span>
          </el-form-item>
          <el-form-item label="跨页重复表头"><el-switch v-model="selected.repeatHeader" /></el-form-item>
          <section v-for="(column, index) in selected.columns" :key="column.fieldKey" class="entry-column" :aria-label="'第' + (index + 1) + '列'">
            <el-form-item label="分录字段">
              <el-select v-model="column.fieldKey">
                <el-option v-for="field in entryFields" :key="field[0]" :value="field[0]" :label="field[1]"
                  :disabled="entryFieldUsed(field[0], column)" />
              </el-select>
            </el-form-item>
            <el-form-item label="表头名称"><el-input v-model="column.label" /></el-form-item>
            <el-form-item label="列宽">
              <el-input-number :model-value="column.widthMm" :min="0.01" :step="1" @change="changeColumnWidth(index, $event)" />
              <span class="measurement-unit">毫米</span>
            </el-form-item>
            <el-form-item label="列对齐">
              <el-select v-model="column.alignment">
                <el-option v-for="item in alignments" :key="item.value" :value="item.value" :label="item.label" />
              </el-select>
            </el-form-item>
            <el-form-item label="分录可换行"><el-switch v-model="column.wrap" /></el-form-item>
            <div class="node-actions">
              <el-button size="small" :disabled="index === 0" @click="moveColumn(index, -1)">左移</el-button>
              <el-button size="small" :disabled="index + 1 === selected.columns.length" @click="moveColumn(index, 1)">右移</el-button>
              <el-button size="small" plain type="danger" :disabled="selected.columns.length <= 1"
                @click="removeColumn(index)">删除列</el-button>
            </div>
          </section>
          <el-button :disabled="selected.columns.length >= entryFields.length" @click="addColumn">新增列</el-button>
        </template>
      </template>
    </el-form>
    </aside>
    </div>
    <template #footer>
      <el-button :disabled="saving || uploading" @click="requestClose">关闭</el-button>
      <el-button v-if="recheckNeeded" :loading="loading" @click="loadCurrent">重读当前版本</el-button>
      <el-button v-else-if="retainedDraft && !loading" @click="restoreDraft">恢复本次编辑</el-button>
      <el-button :disabled="!layout || loading || saving || uploading || recheckNeeded" @click="openPreview">设计预览</el-button>
      <el-button type="primary" :loading="saving" :disabled="!layout || loading || uploading || recheckNeeded" @click="save">保存布局</el-button>
    </template>
  </el-dialog>
  <PrintDesignPreview v-if="previewLayout" :layout="previewLayout" :tenant-code="tenantCode" :template-id="templateId"
    :voucher-type="voucherType" :saved-images="savedImages" @close="previewLayout = null" @locate="locateComponent" />
  <el-dialog v-model="leavePrompt" title="未保存的打印布局" width="min(420px, 90vw)" append-to-body
    @close="settleLeave(false)">
    <p v-if="recheckNeeded">请先重读当前版本。离开会丢弃本次编辑记录。</p>
    <p v-else>当前布局有未保存的修改，确定离开吗？</p>
    <template #footer>
      <el-button @click="settleLeave(false)">继续编辑</el-button>
      <el-button type="danger" @click="settleLeave(true)">放弃修改</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import { isAxiosError } from 'axios'
import { ElMessage } from 'element-plus'
import { onBeforeRouteLeave } from 'vue-router'
import { getApiErrorMessage, getPrintTemplateDetail, updatePrintTemplateLayout, uploadPrintTemplateImage } from '../api/p1'
import { tenantQueryContext } from '../utils/tenant-query-context'
import { isPrintImageReference, loadPrintDesignImage } from '../utils/print-design-images'
import PrintLayoutCanvas from './print-layout-canvas.vue'
import PrintDesignPreview from './print-design-preview.vue'

type Orientation = 'PORTRAIT' | 'LANDSCAPE'
type Paper = {
  paperKind: string
  orientation: Orientation | ''
  widthMm: number
  heightMm: number
  marginTopMm: number
  marginRightMm: number
  marginBottomMm: number
  marginLeftMm: number
}
type Layout = {
  schemaVersion: 1
  paper: Paper
  outputStyle: Record<string, unknown>
  nodes: PrintNode[]
}

type Geometry = { xMm: number; yMm: number; widthMm: number; heightMm: number }
type EntryColumn = { fieldKey: string; label: string; widthMm: number; alignment: string; wrap: boolean }
type PrintNode = Geometry & {
  componentId: string
  type: string
  repeatScope: 'FIRST' | 'EVERY' | 'LAST'
  text?: string
  fieldKey?: string
  label?: string
  columns?: EntryColumn[]
  headerHeightMm?: number
  minRowHeightMm?: number
  repeatHeader?: boolean
  resourceId?: string
  resourceSha256?: string
  fit?: 'contain'
  style?: {
    fontSizePt?: number
    fontWeight?: number
    bold?: boolean
    alignment?: string
    wrap?: boolean
    strokeWidthMm?: number
    lineHeight?: number
    borderColor?: string
  }
}

const props = defineProps<{ tenantCode: string; templateId: string }>()
const emit = defineEmits<{ close: []; saved: [] }>()
const measurements = [
  { key: 'widthMm', label: '纸张宽度', minimum: 0 },
  { key: 'heightMm', label: '纸张高度', minimum: 0 },
  { key: 'marginTopMm', label: '上边距', minimum: 0 },
  { key: 'marginRightMm', label: '右边距', minimum: 0 },
  { key: 'marginBottomMm', label: '下边距', minimum: 0 },
  { key: 'marginLeftMm', label: '左边距', minimum: 0 }
] as const
const geometryFields = [
  { key: 'xMm', label: '左侧位置' },
  { key: 'yMm', label: '顶部位置' },
  { key: 'widthMm', label: '组件宽度' },
  { key: 'heightMm', label: '组件高度' }
] as const
const alignments = [
  { value: 'LEFT', label: '左对齐' }, { value: 'CENTER', label: '居中' }, { value: 'RIGHT', label: '右对齐' }
]
const basePalette = [
  { type: 'text', label: '文本' }, { type: 'field', label: '数据字段' }, { type: 'rect', label: '矩形' },
  { type: 'horizontalLine', label: '横线' }, { type: 'verticalLine', label: '竖线' },
  { type: 'entryTable', label: '分录表格' }
]
const canUseImages = computed(() => props.tenantCode.toLowerCase() !== 'system')
const palette = computed(() => canUseImages.value
  ? [...basePalette, { type: 'image', label: '图片' }, { type: 'logo', label: '企业标志' }] : basePalette)
const fieldNames = [
  ['companyName', '企业名称'], ['voucherDate', '凭证日期'], ['voucherWord', '凭证字'],
  ['voucherDisplayNo', '凭证展示编号'], ['voucherInternalNo', '凭证内部编号'],
  ['attachmentCount', '附件张数'], ['debitTotal', '借方合计'], ['creditTotal', '贷方合计'],
  ['creatorName', '制单人'], ['reviewerName', '复核人'], ['posterName', '记账人'], ['printDate', '打印日期']
] as const
const entryFields = [
  ['entrySummary', '摘要'], ['entrySubject', '科目编码及名称'], ['entrySubjectCode', '科目编码'],
  ['entrySubjectName', '科目名称'], ['debitAmount', '借方金额'], ['creditAmount', '贷方金额']
] as const
const layout = ref<Layout | null>(null)
const previewLayout = shallowRef<Layout | null>(null)
const savedImages = shallowRef<Record<string, { resourceSha256: string; versionId: string }>>({})
const imageSources = shallowRef<Record<string, string>>({})
const uploading = ref(false)
const imageRequest = new AbortController()
const selectedId = ref<string | null>(null)
const selectedIndex = computed(() => layout.value?.nodes.findIndex(node => node.componentId === selectedId.value) ?? -1)
const selected = computed(() => layout.value?.nodes[selectedIndex.value])
const hasEntries = computed(() => layout.value?.nodes.some(node => node.type === 'entryTable') ?? false)
const voucherType = ref('')
const visibleFields = computed(() => {
  const entries: Array<readonly [string, string]> = [...fieldNames]
  if (voucherType.value === '收款凭证' || voucherType.value === 'REC') entries.push(['debitSubject', '借方科目'])
  if (voucherType.value === '付款凭证' || voucherType.value === 'PAY') entries.push(['creditSubject', '贷方科目'])
  return entries
})
const name = ref('')
const revision = ref('')
const originalPaperKind = ref('')
const otherKind = computed(() => ['A4', 'CUSTOM'].includes(originalPaperKind.value) ? '' : originalPaperKind.value)
const error = ref('')
const canDefineLayout = ref(false)
const loading = ref(true)
const saving = ref(false)
const recheckNeeded = ref(false)
const editingBlocked = computed(() => loading.value || saving.value || uploading.value || recheckNeeded.value)
const retainedDraft = ref<{ templateName: string; layoutJson: string } | null>(null)
const savedLayout = shallowRef<{ templateName: string; layoutJson: string | null } | null>(null)
const hasUnsavedChanges = computed(() => {
  if (retainedDraft.value) return true
  const saved = savedLayout.value
  return saved !== null && (saved.templateName !== name.value
    || saved.layoutJson !== (layout.value === null ? null : JSON.stringify(layout.value)))
})
const generation = tenantQueryContext.generation
let mounted = true
const leavePrompt = ref(false)
let leaveConfirmation: Promise<boolean> | null = null
let resolveLeave: ((allowed: boolean) => void) | undefined

const isCurrent = () => mounted && !tenantQueryContext.changing && generation === tenantQueryContext.generation

function confirmLeave(): boolean | Promise<boolean> {
  if (!isCurrent()) return true
  if (saving.value || uploading.value) {
    ElMessage.warning('请等待当前保存或上传结束')
    return false
  }
  if (!hasUnsavedChanges.value) return true
  if (!leaveConfirmation) {
    leaveConfirmation = new Promise<boolean>(resolve => { resolveLeave = resolve })
    leavePrompt.value = true
  }
  return leaveConfirmation
}

function settleLeave(allowed: boolean) {
  const resolve = resolveLeave
  resolveLeave = undefined
  leaveConfirmation = null
  leavePrompt.value = false
  resolve?.(allowed)
}

async function closeDialog(done: () => void) {
  if (await confirmLeave() && isCurrent()) done()
}

async function requestClose() {
  if (await confirmLeave() && isCurrent()) emit('close')
}

function warnBeforeUnload(event: BeforeUnloadEvent) {
  if (isCurrent() && (hasUnsavedChanges.value || saving.value || uploading.value)) {
    event.preventDefault()
    event.returnValue = ''
  }
}

function isValidPaper(paper: Paper) {
  return typeof paper.paperKind === 'string' && paper.paperKind.length > 0
    && (paper.orientation === 'PORTRAIT' || paper.orientation === 'LANDSCAPE')
    && measurements.every(({ key, minimum }) => Number.isFinite(paper[key]) && paper[key] >= minimum)
    && paper.widthMm > 0 && paper.heightMm > 0
    && paper.marginLeftMm + paper.marginRightMm < paper.widthMm
    && paper.marginTopMm + paper.marginBottomMm < paper.heightMm
}

function resizeA4(paper: Paper) {
  paper.widthMm = paper.orientation === 'LANDSCAPE' ? 297 : 210
  paper.heightMm = paper.orientation === 'LANDSCAPE' ? 210 : 297
}

function setPaperKind(kind: string) {
  if (!layout.value) return
  const paper = layout.value.paper
  paper.paperKind = kind
  if (kind === 'A4') resizeA4(paper)
}

function setOrientation(orientation: Orientation) {
  if (!layout.value) return
  const paper = layout.value.paper
  paper.orientation = orientation
  if (paper.paperKind === 'A4') resizeA4(paper)
}

function startAddDrag(event: DragEvent, type: string) {
  event.dataTransfer?.setData('application/x-fms-print-component', type)
}

function nextComponentId(nodes: PrintNode[]) {
  let suffix = nodes.length + 1
  while (nodes.some(node => node.componentId === 'component-' + suffix)) suffix++
  return 'component-' + suffix
}

function addNode(type: string, position?: { xMm: number; yMm: number }) {
  if (!isCurrent() || !layout.value || editingBlocked.value || !isValidPaper(layout.value.paper)
    || !palette.value.some(item => item.type === type) || (type === 'entryTable' && hasEntries.value)) return
  const { paper, nodes } = layout.value
  const widthMm = type === 'verticalLine' ? 0 : Math.min(type === 'entryTable' ? 100 : 45,
    paper.widthMm - paper.marginLeftMm - paper.marginRightMm)
  const heightMm = type === 'horizontalLine' ? 0 : Math.min(type === 'entryTable' ? 38 : 10,
    paper.heightMm - paper.marginTopMm - paper.marginBottomMm)
  const node: PrintNode = {
    componentId: nextComponentId(nodes), type, widthMm, heightMm, repeatScope: type === 'entryTable' ? 'EVERY' : 'FIRST',
    xMm: Math.max(paper.marginLeftMm, Math.min(position?.xMm ?? paper.marginLeftMm,
      paper.widthMm - paper.marginRightMm - widthMm)),
    yMm: Math.max(paper.marginTopMm, Math.min(position?.yMm ?? paper.marginTopMm,
      paper.heightMm - paper.marginBottomMm - heightMm))
  }
  if (type === 'text') node.text = '文本'
  if (type === 'field') node.fieldKey = 'voucherDisplayNo'
  if (type === 'entryTable') {
    node.fieldKey = 'entries'
    node.columns = [{ fieldKey: 'entrySummary', label: '摘要', widthMm, alignment: 'LEFT', wrap: true }]
    node.headerHeightMm = Math.min(8, heightMm / 2)
    node.minRowHeightMm = Math.min(6, heightMm / 2)
    node.repeatHeader = true
  }
  nodes.push(node)
  selectedId.value = node.componentId
}

function resetCanvasImages() {
  Object.values(imageSources.value).forEach(url => URL.revokeObjectURL(url))
  imageSources.value = {}
}

async function readSavedImages(nodes: PrintNode[], versionId: string | null) {
  const references: Record<string, { resourceSha256: string; versionId: string }> = {}
  resetCanvasImages()
  for (const node of nodes) {
    if (!isPrintImageReference(node) || !versionId || references[node.resourceId]) continue
    references[node.resourceId] = { resourceSha256: node.resourceSha256, versionId }
  }
  savedImages.value = references
  for (const [resourceId, reference] of Object.entries(references)) {
    try {
      const image = await loadPrintDesignImage(props.tenantCode, props.templateId,
        { resourceId, resourceSha256: reference.resourceSha256 }, reference.versionId, imageRequest.signal)
      if (!isCurrent()) {
        URL.revokeObjectURL(image.url)
        return
      }
      imageSources.value = { ...imageSources.value, [resourceId]: image.url }
    } catch {
      if (isCurrent()) error.value = '布局中有图片暂时无法读取，请核对权限或替换图片。'
    }
  }
}

async function chooseImage(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  const node = selected.value
  if (!file || !node || (node.type !== 'image' && node.type !== 'logo') || editingBlocked.value
    || !canUseImages.value || !isCurrent()) return
  if (!file.size || file.size > 8 * 1024 * 1024) {
    error.value = '请选择不超过 8 MiB 的 PNG 或 JPEG 图片'
    return
  }
  uploading.value = true
  error.value = ''
  try {
    const uploaded = await uploadPrintTemplateImage(props.tenantCode, props.templateId, file, imageRequest.signal)
    if (!isCurrent() || !layout.value?.nodes.includes(node)) return
    const reference = { resourceId: uploaded?.resourceId, resourceSha256: uploaded?.resourceSha256 }
    if (!isPrintImageReference(reference)) throw new Error('上传结果缺少可核验的图片引用')
    const saved = savedImages.value[reference.resourceId]
    const versionId = saved?.resourceSha256 === reference.resourceSha256 ? saved.versionId : undefined
    const image = await loadPrintDesignImage(props.tenantCode, props.templateId, reference, versionId, imageRequest.signal)
    if (!isCurrent() || !layout.value?.nodes.includes(node)) {
      URL.revokeObjectURL(image.url)
      return
    }
    const previous = imageSources.value[image.resourceId]
    if (previous) URL.revokeObjectURL(previous)
    imageSources.value = { ...imageSources.value, [image.resourceId]: image.url }
    Object.assign(node, reference, { fit: 'contain' })
  } catch (cause) {
    if (isCurrent()) error.value = getApiErrorMessage(cause, '上传或读取打印图片失败')
  } finally {
    if (isCurrent()) uploading.value = false
  }
}

function openPreview() {
  if (!isCurrent() || !layout.value || !isValidPaper(layout.value.paper)) {
    error.value = '请先设置有效的纸张和边距'
    return
  }
  previewLayout.value = JSON.parse(JSON.stringify(layout.value))
}

function locateComponent(index: number) {
  const node = layout.value?.nodes[index]
  if (!node || !isCurrent()) return
  previewLayout.value = null
  selectedId.value = node.componentId
}

function changeGeometry(id: string, geometry: Geometry) {
  if (!isCurrent() || editingBlocked.value) return
  const node = layout.value?.nodes.find(item => item.componentId === id)
  if (!node) return
  const columns = node.columns
  const lastColumn = columns?.at(-1)
  if (columns && lastColumn && node.widthMm !== geometry.widthMm) {
    const preceding = columnWidth(columns.slice(0, -1))
    const remaining = normalizeMm(geometry.widthMm - preceding)
    if (remaining <= 0) {
      error.value = '表格宽度不足，请先调整列宽'
      return
    }
    lastColumn.widthMm = remaining
  }
  Object.assign(node, geometry)
  error.value = ''
}

function normalizeMm(value: number) {
  return Number(value.toFixed(9))
}

function columnWidth(columns: EntryColumn[]) {
  return normalizeMm(columns.reduce((sum, column) => sum + column.widthMm, 0))
}

function entryFieldUsed(fieldKey: string, current: EntryColumn) {
  return selected.value?.columns?.some(column => column !== current && column.fieldKey === fieldKey) ?? false
}

function changeColumnWidth(index: number, widthMm: number | undefined) {
  const node = selected.value
  const column = node?.columns?.[index]
  if (!node?.columns || !column || widthMm === undefined || widthMm <= 0) return
  column.widthMm = widthMm
  node.widthMm = columnWidth(node.columns)
}

function addColumn() {
  const columns = selected.value?.columns
  if (!columns?.length) return
  const field = entryFields.find(item => !columns.some(column => column.fieldKey === item[0]))
  if (!field) return
  const widest = columns.reduce((current, column) => column.widthMm > current.widthMm ? column : current)
  const widthMm = normalizeMm(widest.widthMm / 2)
  if (widthMm <= 0 || widthMm >= widest.widthMm) return
  widest.widthMm = normalizeMm(widest.widthMm - widthMm)
  const amount = field[0] === 'debitAmount' || field[0] === 'creditAmount'
  columns.push({ fieldKey: field[0], label: field[1], widthMm, alignment: amount ? 'RIGHT' : 'LEFT', wrap: !amount })
}

function moveColumn(index: number, offset: number) {
  const columns = selected.value?.columns
  if (!columns || index + offset < 0 || index + offset >= columns.length) return
  const [column] = columns.splice(index, 1)
  columns.splice(index + offset, 0, column)
}

function removeColumn(index: number) {
  const columns = selected.value?.columns
  if (!columns || columns.length <= 1) return
  const [removed] = columns.splice(index, 1)
  const adjacent = columns[Math.min(index, columns.length - 1)]
  adjacent.widthMm = normalizeMm(adjacent.widthMm + removed.widthMm)
}

function changeSelectedDimension(key: keyof Geometry, value: number | undefined) {
  const node = selected.value
  if (!node || value === undefined) return
  const { xMm, yMm, widthMm, heightMm } = node
  changeGeometry(node.componentId, { xMm, yMm, widthMm, heightMm, [key]: value })
}

function layerIndex() {
  return layout.value?.nodes.findIndex(node => node.componentId === selectedId.value) ?? -1
}

function canMoveLayer(offset: number) {
  const index = layerIndex()
  return index >= 0 && index + offset >= 0 && index + offset < (layout.value?.nodes.length ?? 0)
}

function moveLayer(offset: number) {
  if (!layout.value || !canMoveLayer(offset)) return
  const index = layerIndex()
  const [node] = layout.value.nodes.splice(index, 1)
  layout.value.nodes.splice(index + offset, 0, node)
}

function copyNode() {
  const node = selected.value
  if (!layout.value || !node || node.type === 'entryTable') return
  const copy: PrintNode = JSON.parse(JSON.stringify(node))
  copy.componentId = nextComponentId(layout.value.nodes)
  layout.value.nodes.splice(layerIndex() + 1, 0, copy)
  selectedId.value = copy.componentId
}

function removeNode() {
  const index = layerIndex()
  if (!layout.value || index < 0) return
  layout.value.nodes.splice(index, 1)
  selectedId.value = null
}

function setNodeStyle<K extends keyof NonNullable<PrintNode['style']>>(
  field: K, value: NonNullable<PrintNode['style']>[K]
) {
  const node = selected.value
  if (!node) return
  node.style = { ...node.style, [field]: value }
}

function setNodeWeight(bold: boolean) {
  const node = selected.value
  if (!node) return
  node.style = { ...node.style, bold, fontWeight: bold ? 700 : 400 }
}

async function loadCurrent() {
  if (!isCurrent()) return
  loading.value = true
  canDefineLayout.value = false
  try {
    const record = await getPrintTemplateDetail(props.tenantCode, props.templateId)
    if (!isCurrent()) return
    if (record.templateId !== props.templateId || !/^[1-9][0-9]*$/.test(record.revision)) {
      error.value = '未取得模板当前修订，请先刷新'
      return
    }
    const parsed: Layout | null = record.layoutJson === null ? null : JSON.parse(record.layoutJson)
    if (record.layoutJson !== null && (!parsed || parsed.schemaVersion !== 1 || !parsed.paper || !isValidPaper(parsed.paper)
      || !parsed.outputStyle || !Array.isArray(parsed.nodes))) {
      error.value = '当前布局格式暂不可编辑'
      return
    }
    name.value = record.templateName ?? ''
    voucherType.value = record.voucherType
    revision.value = record.revision
    const currentLayoutJson = parsed === null ? null : JSON.stringify(parsed)
    savedLayout.value = { templateName: name.value, layoutJson: currentLayoutJson }
    layout.value = parsed
    recheckNeeded.value = false
    selectedId.value = null
    if (parsed === null) {
      resetCanvasImages()
      savedImages.value = {}
      originalPaperKind.value = ''
      canDefineLayout.value = true
      error.value = retainedDraft.value ? '当前版本没有布局。请核对后再决定是否恢复本次编辑。'
        : '原模板没有记录布局。可以填写纸张及组件，保存为新版本。'
      return
    }
    originalPaperKind.value = parsed.paper.paperKind
    if (retainedDraft.value?.templateName === name.value && retainedDraft.value.layoutJson === currentLayoutJson) {
      retainedDraft.value = null
      error.value = ''
      ElMessage.success('当前版本已包含本次编辑内容')
    } else {
      error.value = retainedDraft.value ? '已重读当前版本。请核对后再决定是否恢复本次编辑。' : ''
    }
    await readSavedImages(parsed.nodes, record.currentVersionId)
  } catch (cause) {
    if (isCurrent()) error.value = getApiErrorMessage(cause, '打印布局暂时无法读取')
  } finally {
    if (isCurrent()) loading.value = false
  }
}

function defineLayout() {
  if (!isCurrent() || !canDefineLayout.value) return
  layout.value = {
    schemaVersion: 1,
    paper: {
      paperKind: '', orientation: '', widthMm: NaN, heightMm: NaN,
      marginTopMm: NaN, marginRightMm: NaN, marginBottomMm: NaN, marginLeftMm: NaN
    },
    outputStyle: {},
    nodes: []
  }
  canDefineLayout.value = false
  originalPaperKind.value = ''
  error.value = ''
}

function restoreDraft() {
  const draft = retainedDraft.value
  if (!draft || recheckNeeded.value || !isCurrent()) return
  layout.value = JSON.parse(draft.layoutJson)
  name.value = draft.templateName
  retainedDraft.value = null
  canDefineLayout.value = false
  selectedId.value = null
  error.value = ''
}

onMounted(loadCurrent)

async function save() {
  if (!isCurrent() || !layout.value || !revision.value || saving.value || uploading.value || recheckNeeded.value) return
  if (!name.value.trim() || !isValidPaper(layout.value.paper)) {
    error.value = '请填写模板名称，并确保页边距以内有可用的打印区域'
    return
  }
  const missingImage = layout.value.nodes.findIndex(node => (node.type === 'image' || node.type === 'logo') && !isPrintImageReference(node))
  if (missingImage !== -1) {
    error.value = `第${missingImage + 1}个组件：请为图片选择已上传的原件`
    locateComponent(missingImage)
    return
  }
  saving.value = true
  error.value = ''
  const draft = { templateName: name.value, layoutJson: JSON.stringify(layout.value) }
  try {
    await updatePrintTemplateLayout(props.tenantCode, props.templateId, {
      ...draft, expectedVersion: revision.value
    })
    if (!isCurrent()) return
    savedLayout.value = draft
    retainedDraft.value = null
    ElMessage.success('打印布局已保存')
    emit('saved')
  } catch (cause) {
    if (!isCurrent()) return
    const response = isAxiosError<{ code?: number }>(cause) ? cause.response : undefined
    const stale = response?.status === 409 && response.data?.code === 90160006
    if (stale || (isAxiosError(cause) && (!response || response.status >= 500))) {
      retainedDraft.value = draft
      recheckNeeded.value = true
      error.value = stale ? '模板已被修改，请重读当前版本。' : '暂时无法确认保存结果，请重读当前版本。'
    } else {
      error.value = getApiErrorMessage(cause, '保存打印布局失败')
      const code = response?.data?.code
      if (code === 90160001 || code === 90160002 || code === 90160003) {
        const index = /^第([1-9][0-9]{0,3})个组件：/.exec(error.value)
        if (index) locateComponent(Number(index[1]) - 1)
      }
    }
  } finally {
    if (isCurrent()) saving.value = false
  }
}

onBeforeRouteLeave(confirmLeave)
watch(() => hasUnsavedChanges.value || saving.value || uploading.value, needsWarning => {
  if (needsWarning) window.addEventListener('beforeunload', warnBeforeUnload)
  else window.removeEventListener('beforeunload', warnBeforeUnload)
})
watch(() => tenantQueryContext.generation, () => {
  settleLeave(true)
  emit('close')
}, { flush: 'sync' })
onUnmounted(() => {
  mounted = false
  settleLeave(true)
  window.removeEventListener('beforeunload', warnBeforeUnload)
  imageRequest.abort()
  resetCanvasImages()
})
</script>

<style scoped>
.layout-designer { display: grid; grid-template-columns: 125px minmax(0, 1fr) 325px; gap: 16px; }
.layout-designer h3 { margin: 0 0 12px; font-size: 15px; }
.palette { display: grid; gap: 8px; }
.palette :deep(.el-button) { margin-left: 0; width: 100%; }
.paper-section { min-width: 0; }
.layout-properties { max-height: 70vh; overflow: auto; padding-right: 8px; }
.node-actions { display: flex; flex-wrap: wrap; gap: 6px; margin-bottom: 12px; }
.node-actions :deep(.el-button) { margin-left: 0; }
.entry-column { border-top: 1px solid var(--el-border-color); padding-top: 12px; }
.measurement-unit { margin-left: 8px; }
@media (max-width: 860px) {
  .layout-designer { grid-template-columns: 1fr; }
  .palette { display: flex; flex-wrap: wrap; }
  .palette :deep(.el-button) { width: auto; }
  .layout-properties { max-height: none; }
}
</style>
