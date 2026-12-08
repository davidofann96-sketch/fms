<template>
  <section class="canvas" aria-label="布局画布">
    <p v-if="!area" role="status">请先设置有效的纸张尺寸和边距。</p>
    <div v-else ref="sheet" class="sheet" :style="sheetStyle" @pointermove="updateGesture"
      @pointerup="finishGesture" @pointercancel="cancelPointer" @lostpointercapture="cancelPointer"
      @dragover="allowDrop" @drop="dropComponent">
      <div class="margins" :style="boxStyle(area)" aria-hidden="true" />
      <div v-for="node in nodes" :key="node.componentId" class="node" :style="boxStyle(displayBox(node))"
        :class="{ active: node.componentId === activeId }">
        <button type="button" class="node-button" :class="node.type"
          :aria-label="nameOf(node)" :aria-pressed="node.componentId === activeId"
          aria-keyshortcuts="ArrowUp ArrowDown ArrowLeft ArrowRight"
          @focus="selectNode(node)" @click="selectNode(node)"
          @pointerdown="beginGesture($event, node, 'move')" @keydown="onKey($event, node)">
          <span v-if="node.type === 'text' || node.type === 'field'" class="sample">{{ nameOf(node) }}</span>
          <span v-else-if="node.type === 'entryTable'" class="table-sample" aria-hidden="true" />
          <template v-else-if="node.type === 'image' || node.type === 'logo'">
            <img v-if="node.resourceId && imageSources?.[node.resourceId]" :src="imageSources[node.resourceId]"
              class="image-resource" alt="" draggable="false" />
            <span v-else class="image-sample">{{ nameOf(node) }}</span>
          </template>
        </button>
        <template v-if="node.componentId === activeId">
          <span v-for="corner in handles(node)" :key="corner" aria-hidden="true"
            class="handle" :class="corner" @pointerdown="beginGesture($event, node, corner)" />
        </template>
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'

type Point = { xMm: number; yMm: number }
type Box = Point & { widthMm: number; heightMm: number }
type Paper = { widthMm: number; heightMm: number; marginLeftMm: number; marginRightMm: number; marginTopMm: number; marginBottomMm: number }
type LayoutNode = Box & { componentId: string; type: string; text?: string; label?: string; fieldKey?: string; resourceId?: string }
type Handle = 'nw' | 'ne' | 'sw' | 'se'
type Mode = Handle | 'move'

const props = defineProps<{
  paper: Paper
  nodes: readonly LayoutNode[]
  activeId: string | null
  imageSources?: Readonly<Record<string, string>>
}>()
const emit = defineEmits<{
  select: [id: string]
  change: [id: string, geometry: Box]
  add: [type: string, position: Point]
}>()
const types = new Map([
  ['text', '文本'], ['field', '数据字段'], ['rect', '矩形'], ['horizontalLine', '横线'],
  ['verticalLine', '竖线'], ['entryTable', '分录表格'], ['image', '图片'], ['logo', '企业标志']
])
const transferType = 'application/x-fms-print-component'
const sheet = ref<HTMLElement | null>(null)
const area = computed<Box | null>(() => {
  const p = props.paper
  const margins = [p.marginLeftMm, p.marginRightMm, p.marginTopMm, p.marginBottomMm]
  if (!margins.every(n => Number.isFinite(n) && n >= 0)) return null
  const widthMm = p.widthMm - p.marginLeftMm - p.marginRightMm
  const heightMm = p.heightMm - p.marginTopMm - p.marginBottomMm
  if (![widthMm, heightMm].every(n => Number.isFinite(n) && n > 0)) return null
  return { xMm: p.marginLeftMm, yMm: p.marginTopMm, widthMm, heightMm }
})
const sheetStyle = computed(() => ({
  aspectRatio: `${props.paper.widthMm} / ${props.paper.heightMm}`,
  maxWidth: `${85 * props.paper.widthMm / props.paper.heightMm}vh`
}))
const drag = shallowRef<{
  id: string; pointerId: number; mode: Mode; start: Point; original: Box; preview: Box
} | null>(null)

function geometry(node: Box): Box {
  return { xMm: node.xMm, yMm: node.yMm, widthMm: node.widthMm, heightMm: node.heightMm }
}
function equal(a: Box, b: Box) {
  return a.xMm === b.xMm && a.yMm === b.yMm && a.widthMm === b.widthMm && a.heightMm === b.heightMm
}
function displayBox(node: LayoutNode) {
  return drag.value?.id === node.componentId ? drag.value.preview : node
}
function boxStyle(box: Box) {
  const { widthMm, heightMm } = props.paper
  return {
    left: `${100 * box.xMm / widthMm}%`, top: `${100 * box.yMm / heightMm}%`,
    width: `${100 * box.widthMm / widthMm}%`, height: `${100 * box.heightMm / heightMm}%`
  }
}
function nameOf(node: LayoutNode) {
  return (node.type === 'text' ? node.text : node.label || node.fieldKey) || types.get(node.type) || '组件'
}
function selectNode(node: LayoutNode) {
  if (node.componentId !== props.activeId) emit('select', node.componentId)
}
function handles(node: Box): Handle[] {
  return node.widthMm === 0 || node.heightMm === 0 ? ['nw', 'se'] : ['nw', 'ne', 'sw', 'se']
}
function paperPoint(clientX: number, clientY: number): Point | null {
  const rect = sheet.value?.getBoundingClientRect()
  if (!rect || rect.width <= 0 || rect.height <= 0) return null
  return { xMm: (clientX - rect.left) * props.paper.widthMm / rect.width,
    yMm: (clientY - rect.top) * props.paper.heightMm / rect.height }
}
const clamp = (n: number, low: number, high: number) => Math.max(low, Math.min(n, high))
const mm = (n: number) => Number(n.toFixed(6))

function transformAxis(start: number, size: number, delta: number, low: number, high: number,
  mode: 'move' | 'start' | 'end'): [number, number] {
  // Existing sub-millimetre dimensions and zero-thickness lines survive movement.
  if (delta === 0) return [start, size]
  if (mode === 'move') return [mm(clamp(start + delta, low, high - size)), size]
  if (size === 0) return [start, size]
  const minimum = Math.min(0.01, size)
  if (mode === 'end') return [start, mm(clamp(size + delta, minimum, high - start))]
  const end = start + size
  const next = mm(clamp(start + delta, low, end - minimum))
  return [next, mm(end - next)]
}
function changedBox(box: Box, dx: number, dy: number, mode: Mode): Box {
  const a = area.value
  if (!a) return box
  const [xMm, widthMm] = transformAxis(box.xMm, box.widthMm, dx, a.xMm, a.xMm + a.widthMm,
    mode === 'move' ? mode : mode.endsWith('w') ? 'start' : 'end')
  const [yMm, heightMm] = transformAxis(box.yMm, box.heightMm, dy, a.yMm, a.yMm + a.heightMm,
    mode === 'move' ? mode : mode.startsWith('n') ? 'start' : 'end')
  if ((box.widthMm > 0 && widthMm <= 0) || (box.heightMm > 0 && heightMm <= 0)
    || xMm < a.xMm || yMm < a.yMm
    || mm(xMm + widthMm) > mm(a.xMm + a.widthMm) || mm(yMm + heightMm) > mm(a.yMm + a.heightMm)) return box
  return { xMm, yMm, widthMm, heightMm }
}
function beginGesture(event: PointerEvent, node: LayoutNode, mode: Mode) {
  if (event.button !== 0 || !event.isPrimary || drag.value) return
  const start = paperPoint(event.clientX, event.clientY)
  if (!start || !sheet.value) return
  event.preventDefault()
  const target = event.currentTarget as HTMLElement
  if (mode === 'move' && target !== document.activeElement) target.focus({ preventScroll: true })
  else selectNode(node)
  sheet.value.setPointerCapture(event.pointerId)
  const original = geometry(node)
  drag.value = { id: node.componentId, pointerId: event.pointerId, mode, start, original, preview: original }
}
function updateGesture(event: PointerEvent) {
  const gesture = drag.value
  if (!gesture || gesture.pointerId !== event.pointerId) return
  const current = props.nodes.find(node => node.componentId === gesture.id)
  if (!current || !equal(current, gesture.original)) { cancel(); return }
  const point = paperPoint(event.clientX, event.clientY)
  if (!point) { cancel(); return }
  drag.value = { ...gesture, preview: changedBox(gesture.original,
    point.xMm - gesture.start.xMm, point.yMm - gesture.start.yMm, gesture.mode) }
}
function cancel() {
  const id = drag.value?.pointerId
  drag.value = null
  if (id !== undefined && sheet.value?.hasPointerCapture(id)) sheet.value.releasePointerCapture(id)
}
function cancelPointer(event: PointerEvent) {
  if (drag.value?.pointerId === event.pointerId) cancel()
}
function finishGesture(event: PointerEvent) {
  if (drag.value?.pointerId !== event.pointerId) return
  updateGesture(event)
  const gesture = drag.value
  cancel()
  if (gesture && !equal(gesture.original, gesture.preview)) emit('change', gesture.id, gesture.preview)
}
watch(area, cancel)
function onKey(event: KeyboardEvent, node: LayoutNode) {
  if (event.key === 'Escape' && drag.value) { cancel(); event.preventDefault(); return }
  if (drag.value || event.ctrlKey || event.metaKey) return
  const step = event.shiftKey ? 10 : 1
  const dx = event.key === 'ArrowLeft' ? -step : event.key === 'ArrowRight' ? step : 0
  const dy = event.key === 'ArrowUp' ? -step : event.key === 'ArrowDown' ? step : 0
  if (!dx && !dy) return
  event.preventDefault()
  const next = changedBox(node, dx, dy, event.altKey ? 'se' : 'move')
  if (!equal(next, node)) emit('change', node.componentId, next)
}
function allowDrop(event: DragEvent) {
  if (event.dataTransfer?.types.includes(transferType)) {
    event.preventDefault()
    event.dataTransfer.dropEffect = 'copy'
  }
}
function dropComponent(event: DragEvent) {
  const transfer = event.dataTransfer
  if (!transfer?.types.includes(transferType)) return
  event.preventDefault()
  const type = transfer.getData(transferType)
  const point = paperPoint(event.clientX, event.clientY)
  const a = area.value
  if (!types.has(type) || !point || !a) return
  emit('add', type, { xMm: mm(clamp(point.xMm, a.xMm, a.xMm + a.widthMm)),
    yMm: mm(clamp(point.yMm, a.yMm, a.yMm + a.heightMm)) })
}
</script>

<style scoped>
.canvas { min-width: 0; padding: 16px; background: var(--el-fill-color-light); }
.sheet { position: relative; width: 100%; margin-inline: auto; background: white; color: #1f2937;
  box-shadow: 0 0 0 1px var(--el-border-color), var(--el-box-shadow-lighter); }
.margins { position: absolute; pointer-events: none; outline: 1px dashed var(--el-border-color); }
.node { position: absolute; }
.node-button { display: flex; width: 100%; height: 100%; position: relative; align-items: center;
  padding: 0; margin: 0; border: 0; background: transparent; color: inherit;
  font: inherit; cursor: move; touch-action: none; user-select: none; }
.node-button:focus-visible, .node.active { outline: 2px solid var(--el-color-primary); }
.node.active { outline-width: 1px; }
.sample, .image-sample { display: block; max-width: 100%; overflow: hidden; white-space: nowrap;
  text-overflow: ellipsis; line-height: 1.15; text-align: left; }
.rect { border: 1px solid currentColor; }
.horizontalLine::before, .verticalLine::before { content: ''; position: absolute; }
.horizontalLine::before { width: 100%; top: 50%; border-top: 1px solid currentColor; }
.verticalLine::before { height: 100%; left: 50%; border-left: 1px solid currentColor; }
.horizontalLine::after, .verticalLine::after { content: ''; position: absolute; inset: 0; }
.horizontalLine::after { top: calc(50% - 5px); height: 10px; }
.verticalLine::after { left: calc(50% - 5px); width: 10px; }
.table-sample { width: 100%; height: 100%; box-sizing: border-box; border: 1px solid currentColor;
  background: repeating-linear-gradient(to right, transparent 0 calc(25% - 1px), currentColor calc(25% - 1px) 25%),
    repeating-linear-gradient(to bottom, transparent 0 calc(33.333% - 1px), currentColor calc(33.333% - 1px) 33.333%); }
.image, .logo { justify-content: center; border: 1px dashed var(--el-text-color-secondary); }
.image-sample { color: var(--el-text-color-secondary); font-size: 0.8em; }
.image-resource { width: 100%; height: 100%; object-fit: contain; pointer-events: none; }
.handle { position: absolute; z-index: 1; width: 9px; height: 9px; background: white;
  border: 1px solid var(--el-color-primary); box-sizing: border-box; touch-action: none; }
.nw, .sw { left: 0; } .ne, .se { right: 0; }
.nw, .ne { top: 0; } .sw, .se { bottom: 0; }
.nw { transform: translate(-50%, -50%); cursor: nwse-resize; }
.se { transform: translate(50%, 50%); cursor: nwse-resize; }
.ne { transform: translate(50%, -50%); cursor: nesw-resize; }
.sw { transform: translate(-50%, 50%); cursor: nesw-resize; }
</style>
