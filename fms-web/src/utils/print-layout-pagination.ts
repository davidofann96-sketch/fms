const FONT = 'noto-sans-cjk-sc-vf-2.004'
const PT_TO_MM = 25.4 / 72
const EPSILON = 1e-8
// Limits apply to one in-memory drawing, never to the stored voucher or its amounts.
const LIMITS = { layoutBytes: 1_048_576, nodes: 2000, pages: 1000, blocks: 100_000, textUnits: 2_000_000, measuredUnits: 24_000_000 }

export interface PrintTextStyle {
  fontResourceId: string
  fontSizePt: number
  fontWeight: 400 | 700
  textColor: string
  lineHeight: number
}
export type PrintMeasure = (text: string, style: PrintTextStyle) => number
export interface PrintImageMetadata { resourceSha256: string; widthPx: number; heightPx: number }
export interface PrintLayoutData {
  fields: Record<string, string>
  entries: Record<string, string>[]
  images?: Record<string, PrintImageMetadata>
}
interface Box { xMm: number; yMm: number; widthMm: number; heightMm: number }
type BlockGeometry = Box & { componentId: string }
export type PrintBlock = BlockGeometry & (
  | { kind: 'text'; text: string; style: PrintTextStyle }
  | { kind: 'rect'; fillColor: string | null; strokeColor: string; strokeWidthMm: number }
  | { kind: 'line'; strokeColor: string; strokeWidthMm: number }
  | { kind: 'image'; resourceId: string; resourceSha256: string }
)
export interface PrintPage {
  pageNumber: number
  widthMm: number
  heightMm: number
  backgroundColor: string
  blocks: PrintBlock[]
}

type Dict = Record<string, unknown>
type Alignment = 'LEFT' | 'CENTER' | 'RIGHT'
type Scope = 'FIRST' | 'EVERY' | 'LAST'
type Style = PrintTextStyle & {
  alignment: Alignment; wrap: boolean; backgroundColor: string | null; borderColor: string
  borderWidthMm: number; strokeWidthMm: number
}
type Component = Box & { componentId: string; repeatScope: Scope; style: Style; textBorderMm: number } & (
  | { type: 'text'; text: string }
  | { type: 'field'; fieldKey: string }
  | { type: 'horizontalLine' | 'verticalLine' | 'rect' }
  | { type: 'image' | 'logo'; resourceId: string; resourceSha256: string; fitted: Box }
  | { type: 'entryTable'; columns: Column[]; minRowHeightMm: number; headerHeightMm: number; repeatHeader: boolean }
)
type Table = Extract<Component, { type: 'entryTable' }>
interface Column { fieldKey: string; label: string; widthMm: number; alignment: Alignment; wrap: boolean }
interface MeasuredLine { text: string; width: number }
const fields = new Set(['companyName', 'voucherDate', 'voucherWord', 'voucherDisplayNo', 'voucherInternalNo',
  'attachmentCount', 'debitTotal', 'creditTotal', 'creatorName', 'reviewerName', 'posterName', 'printDate',
  'debitSubject', 'creditSubject'])
const columnLabels = new Map(Object.entries({ entrySummary: '分录摘要', entrySubject: '分录原科目编码及名称',
  entrySubjectCode: '分录原科目编码', entrySubjectName: '分录原科目名称', debitAmount: '借方金额', creditAmount: '贷方金额' }))
const total = (key: string) => key === 'debitTotal' || key === 'creditTotal'
const amount = (key: string) => key === 'debitAmount' || key === 'creditAmount'
const signatures = new Set(['creatorName', 'reviewerName', 'posterName'])
const alignments = ['LEFT', 'CENTER', 'RIGHT'] as const
const baseStyle: Style = { fontResourceId: FONT, fontSizePt: 12, fontWeight: 400, textColor: '#000000',
  alignment: 'LEFT', lineHeight: 1.2, wrap: false, backgroundColor: null, borderColor: '#000000',
  borderWidthMm: 0.2, strokeWidthMm: 0.2 }

function fail(message: string): never { throw new Error(message) }

export class PrintLayoutComponentError extends Error {
  constructor(readonly componentIndex: number, message: string) {
    super(`第${componentIndex + 1}个组件：${message}`)
  }
}

function forComponent<T>(index: number, read: () => T): T {
  try {
    return read()
  } catch (cause) {
    if (cause instanceof PrintLayoutComponentError) throw cause
    throw new PrintLayoutComponentError(index, cause instanceof Error ? cause.message : '无法处理此组件')
  }
}
function object(value: unknown): Dict {
  if (!value || typeof value !== 'object' || Array.isArray(value)) fail('打印布局需要有效的对象')
  return value as Dict
}
function keys(obj: Dict, allowed: readonly string[]) {
  if (Object.keys(obj).some(key => !allowed.includes(key))) fail('打印布局包含未登记的属性')
}
// Count JSON bytes incrementally, before allocating a copy or inspecting arbitrary nested input.
function checkLayoutSize(root: unknown) {
  const encoder = new TextEncoder()
  let remaining = LIMITS.layoutBytes
  function charge(bytes: number) {
    remaining -= bytes
    if (remaining < 0) fail('布局大小超过1 MiB')
  }
  function primitive(value: string | number | boolean | null) {
    if (typeof value === 'string' && value.length > remaining) fail('布局大小超过1 MiB')
    charge(encoder.encode(JSON.stringify(value)).length)
  }
  function visit(value: unknown, depth: number) {
    if (depth > 12) fail('打印布局嵌套超过12层')
    if (value === null || typeof value === 'number' || typeof value === 'string' || typeof value === 'boolean') {
      primitive(value)
      return
    }
    charge(2)
    if (Array.isArray(value)) {
      charge(Math.max(0, value.length - 1))
      for (const item of value) visit(item, depth + 1)
      return
    }
    const obj = object(value)
    let first = true
    for (const key in obj) {
      if (!Object.hasOwn(obj, key) || obj[key] === undefined) continue
      charge(first ? 1 : 2)
      first = false
      primitive(key)
      visit(obj[key], depth + 1)
    }
  }
  visit(root, 1)
}
function string(value: unknown, allowEmpty = false): string {
  if (typeof value !== 'string' || (!allowEmpty && !value.trim())) fail('打印布局的文本属性无效')
  return value
}
function literal(value: unknown) {
  const text = string(value, true)
  if (/<\s*\/?\s*[a-z][a-z0-9:-]*(?:\s+[^<>]*)?\/?>|<!\s*(?:doctype|--)/i.test(text)) fail('打印布局文本含有标记')
  return text
}
function numeric(value: unknown, allowZero = false) {
  if (typeof value !== 'number' || !Number.isFinite(value) || value < 0 || (!allowZero && value === 0)) fail('打印尺寸无效')
  return value
}
function flag(value: unknown): boolean {
  if (typeof value !== 'boolean') fail('打印布局的开关值无效')
  return value
}
function choice<T extends string>(value: unknown, allowed: readonly T[]): T {
  if (!allowed.includes(value as T)) fail('打印布局包含未支持的选项')
  return value as T
}
function color(value: unknown): string {
  if (typeof value !== 'string' || !/^#[0-9a-f]{6}$/i.test(value)) fail('打印颜色无效')
  return value
}
function readStyle(value: unknown, parent: Style, output = false): Style {
  const obj = object(value)
  const styleKeys = ['fontResourceId', 'fontSizePt', 'fontWeight', 'bold', 'alignment', 'lineHeight', 'wrap',
    'strokeWidthMm', 'textColor', 'backgroundColor', 'borderColor', 'borderWidthMm']
  keys(obj, output ? [...styleKeys, 'scalePercent'] : styleKeys)
  if (obj.scalePercent !== undefined && obj.scalePercent !== 100) fail('打印缩放必须为100%')
  if (obj.fontResourceId !== undefined && obj.fontResourceId !== FONT) fail('缺少该布局指定的正式字体')
  const result = { ...parent }
  if (obj.fontWeight !== undefined) {
    if (obj.fontWeight !== 400 && obj.fontWeight !== 700) fail('打印字重无效')
    result.fontWeight = obj.fontWeight
  }
  if (obj.bold !== undefined) {
    const weight = flag(obj.bold) ? 700 : 400
    if (obj.fontWeight !== undefined && weight !== obj.fontWeight) fail('打印字重与加粗设置不一致')
    result.fontWeight = weight
  }
  if (obj.fontSizePt !== undefined) result.fontSizePt = numeric(obj.fontSizePt)
  if (obj.lineHeight !== undefined) result.lineHeight = numeric(obj.lineHeight)
  if (obj.wrap !== undefined) result.wrap = flag(obj.wrap)
  if (obj.alignment !== undefined) result.alignment = choice(obj.alignment, alignments)
  for (const key of ['backgroundColor', 'borderColor', 'textColor'] as const) {
    if (obj[key] !== undefined) result[key] = color(obj[key])
  }
  for (const key of ['borderWidthMm', 'strokeWidthMm'] as const) {
    if (obj[key] !== undefined) result[key] = numeric(obj[key], true)
  }
  return result
}

function readPaper(value: unknown) {
  const p = object(value)
  keys(p, ['widthMm', 'heightMm', 'orientation', 'paperKind', 'marginTopMm', 'marginBottomMm', 'marginLeftMm', 'marginRightMm'])
  const widthMm = numeric(p.widthMm), heightMm = numeric(p.heightMm)
  const orientation = choice(p.orientation, ['PORTRAIT', 'LANDSCAPE'] as const)
  const kind = string(p.paperKind)
  if (!/^[a-z0-9_-]+$/i.test(kind) || (orientation === 'PORTRAIT' ? widthMm > heightMm : widthMm < heightMm)
    || (kind === 'A4' && (Math.min(widthMm, heightMm) !== 210 || Math.max(widthMm, heightMm) !== 297))) fail('纸张类型、方向与尺寸不符')
  const left = numeric(p.marginLeftMm, true), top = numeric(p.marginTopMm, true)
  const right = widthMm - numeric(p.marginRightMm, true), bottom = heightMm - numeric(p.marginBottomMm, true)
  if (right <= left || bottom <= top) fail('纸张的可用区域为空')
  return { widthMm, heightMm, left, top, right, bottom }
}
function readColumn(raw: unknown): Column {
  const col = object(raw)
  keys(col, ['fieldKey', 'label', 'widthMm', 'wrap', 'alignment'])
  const fieldKey = string(col.fieldKey), fieldName = columnLabels.get(fieldKey)
  if (!fieldName) fail('分录表含有未登记的字段')
  return { fieldKey, label: (col.label === undefined ? '' : literal(col.label)) || fieldName,
    widthMm: numeric(col.widthMm), wrap: flag(col.wrap), alignment: choice(col.alignment, alignments) }
}
function readComponent(raw: unknown, paper: ReturnType<typeof readPaper>, inherited: Style, images: PrintLayoutData['images']): Component {
  const node = object(raw)
  const componentId = string(node.componentId)
  const type = node.type
  const common = ['componentId', 'type', 'xMm', 'yMm', 'widthMm', 'heightMm', 'repeatScope', 'style']
  const style = node.style === undefined ? inherited : readStyle(node.style, inherited)
  const xMm = numeric(node.xMm, true), yMm = numeric(node.yMm, true)
  const widthMm = numeric(node.widthMm, type === 'verticalLine'), heightMm = numeric(node.heightMm, type === 'horizontalLine')
  if (xMm < paper.left || yMm < paper.top || xMm + widthMm > paper.right + EPSILON || yMm + heightMm > paper.bottom + EPSILON
    || (type === 'verticalLine' && widthMm > heightMm) || (type === 'horizontalLine' && heightMm > widthMm)) fail('组件 ' + componentId + ' 超出可打印区域或线条方向不符')
  const textBorderMm = node.style !== undefined && object(node.style).borderWidthMm !== undefined ? style.borderWidthMm : 0
  const base = { componentId, style, textBorderMm, xMm, yMm, widthMm, heightMm, repeatScope: choice(node.repeatScope, ['FIRST', 'EVERY', 'LAST'] as const) }
  if (type === 'image' || type === 'logo') {
    keys(node, [...common, 'resourceId', 'resourceSha256', 'fit'])
    const resourceId = string(node.resourceId), digest = string(node.resourceSha256)
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(resourceId)
      || !/^[0-9a-f]{64}$/i.test(digest) || node.fit !== 'contain') fail('组件 ' + componentId + ' 的图片引用或缩放方式无效')
    const resourceSha256 = digest.toLowerCase()
    const image = images && Object.hasOwn(images, resourceId) ? images[resourceId] : undefined
    if (!image || typeof image.resourceSha256 !== 'string' || image.resourceSha256.toLowerCase() !== resourceSha256) {
      fail('组件 ' + componentId + ' 缺少与布局摘要一致的已核验图片')
    }
    if (![image.widthPx, image.heightPx].every(size => Number.isInteger(size) && size >= 1 && size <= 4096)) {
      fail('组件 ' + componentId + ' 的图片像素尺寸无效')
    }
    const scale = Math.min(widthMm / image.widthPx, heightMm / image.heightPx)
    const width = image.widthPx * scale, height = image.heightPx * scale
    const fitted = { xMm: xMm + (widthMm - width) / 2, yMm: yMm + (heightMm - height) / 2, widthMm: width, heightMm: height }
    return { ...base, type, resourceId, resourceSha256, fitted }
  }
  if (type === 'rect' || type === 'horizontalLine' || type === 'verticalLine') {
    keys(node, common)
    return { ...base, type }
  }
  if (type === 'text') {
    keys(node, [...common, 'text'])
    return { ...base, type, text: literal(node.text) }
  }
  if (node.label !== undefined) literal(node.label)
  if (type === 'field') {
    keys(node, [...common, 'label', 'fieldKey'])
    const fieldKey = string(node.fieldKey)
    if (!fields.has(fieldKey)) fail('组件 ' + componentId + ' 使用了未登记的字段')
    return { ...base, type, fieldKey }
  }
  if (type !== 'entryTable') fail('组件 ' + componentId + ' 类型未知')
  keys(node, [...common, 'label', 'fieldKey', 'columns', 'repeatHeader', 'minRowHeightMm', 'headerHeightMm'])
  if (node.fieldKey !== 'entries' || !Array.isArray(node.columns) || !node.columns.length
    || node.columns.length > columnLabels.size) fail('分录表的字段或列数无效')
  const columns = node.columns.map(readColumn)
  if (new Set(columns.map(col => col.fieldKey)).size !== columns.length
    || Math.abs(columns.reduce((sum, col) => sum + col.widthMm, 0) - widthMm) > EPSILON) fail('分录列重复或总列宽与表宽不符')
  const minRowHeightMm = numeric(node.minRowHeightMm), headerHeightMm = numeric(node.headerHeightMm)
  if (minRowHeightMm + headerHeightMm > heightMm + EPSILON) fail('分录表区域无法容纳表头和一条分录')
  return { ...base, type, columns, minRowHeightMm, headerHeightMm, repeatHeader: flag(node.repeatHeader) }
}

function projected(record: Record<string, string>, key: string, componentId: string): string {
  if (!record || !Object.prototype.hasOwnProperty.call(record, key) || typeof record[key] !== 'string') {
    fail('组件 ' + componentId + ' 缺少已提供的字段 ' + key)
  }
  return record[key]
}

// A grapheme stays intact. Measure complete candidate lines so kerning and shaping use the real font.
function* paragraphs(text: string) {
  let start = 0
  for (const match of text.matchAll(/\r\n|[\r\n]/g)) {
    yield text.slice(start, match.index)
    start = match.index! + match[0].length
  }
  yield text.slice(start)
}
let segmenter: Intl.Segmenter | undefined
function wrapText(text: string, width: number, wrap: boolean, measure: (value: string) => number, where: string): MeasuredLine[] {
  const lines: MeasuredLine[] = []
  function append(line: string, measured: number) {
    if (lines.length >= LIMITS.blocks) fail(where + ' 超过可绘制的文本行数')
    lines.push({ text: line, width: measured })
  }
  for (const paragraph of paragraphs(text)) {
    const whole = measure(paragraph)
    if (whole <= width + EPSILON) {
      append(paragraph, whole)
      continue
    }
    if (!wrap) fail(where + ' 超过可用宽度')
    if (typeof Intl.Segmenter !== 'function') fail(where + ' 缺少支持完整字形的换行能力')
    segmenter ??= new Intl.Segmenter('zh', { granularity: 'grapheme' })
    const parts = Array.from(segmenter.segment(paragraph), item => item.segment)
    let offset = 0
    while (offset < parts.length) {
      const remaining = parts.length - offset
      let best = 0, upper = 1
      const candidate = (count: number) => parts.slice(offset, offset + count).join('')
      while (measure(candidate(upper)) <= width + EPSILON) {
        best = upper
        if (best === remaining) break
        upper = Math.min(remaining, best * 2)
      }
      while (upper - best > 1) {
        const middle = Math.floor((best + upper) / 2)
        if (measure(candidate(middle)) <= width + EPSILON) best = middle
        else upper = middle
      }
      if (best === 0) fail(where + ' 的单个字形超过可用宽度')
      const line = candidate(best)
      append(line, measure(line))
      offset += best
    }
  }
  return lines
}

function lineHeight(style: Style) {
  const em = style.fontSizePt * PT_TO_MM
  const height = em * style.lineHeight
  if (!Number.isFinite(height) || height < em) fail('行高不足以容纳正式字体')
  return height
}
type Draw = (blocks: PrintBlock[], block: PrintBlock) => void
type Lines = (value: string, width: number, style: Style, wrap: boolean, where: string) => MeasuredLine[]

function drawLines(out: PrintBlock[], draw: Draw, lines: MeasuredLine[], box: Box, componentId: string, style: Style, alignment: Alignment) {
  const heightMm = lineHeight(style)
  if (lines.length * heightMm > box.heightMm + EPSILON) fail('组件 ' + componentId + ' 超过可用高度')
  let yMm = box.yMm + (box.heightMm - lines.length * heightMm) / 2
  for (const line of lines) {
    const spare = box.widthMm - line.width
    const xMm = box.xMm + (alignment === 'CENTER' ? spare / 2 : alignment === 'RIGHT' ? spare : 0)
    if (line.text) draw(out, { kind: 'text', componentId, xMm, yMm, widthMm: line.width, heightMm, text: line.text, style })
    yMm += heightMm
  }
}

function tablePages(table: Table, entries: Record<string, string>[], lines: Lines, draw: Draw) {
  const pages: PrintBlock[][] = []
  const { style, columns, componentId, headerHeightMm, minRowHeightMm, heightMm } = table
  const lh = lineHeight(style), padding = style.borderWidthMm
  const innerWidth = (col: Column) => numeric(col.widthMm - 2 * padding)
  const headers = columns.map(col => lines(col.label, innerWidth(col), style, col.wrap, componentId + ' 表头'))
  let y = 0
  function row(cells: MeasuredLine[][], h: number, continuation = false) {
    const out = pages[pages.length - 1]
    let x = table.xMm
    for (const [i, col] of columns.entries()) {
      draw(out, { kind: 'rect', componentId, xMm: x, yMm: table.yMm + y, widthMm: col.widthMm, heightMm: h,
        fillColor: style.backgroundColor, strokeColor: style.borderColor, strokeWidthMm: style.borderWidthMm })
      const marker = continuation && i === 0 ? lines('续', innerWidth(col), style, false, componentId + ' 续页标记') : []
      if (marker.length) drawLines(out, draw, marker, { xMm: x + padding, yMm: table.yMm + y + padding,
        widthMm: innerWidth(col), heightMm: lh }, componentId, style, 'LEFT')
      const dy = continuation ? lh : 0
      drawLines(out, draw, cells[i], { xMm: x + padding, yMm: table.yMm + y + padding + dy,
        widthMm: innerWidth(col), heightMm: h - 2 * padding - dy }, componentId, style, col.alignment)
      x += col.widthMm
    }
    y += h
  }
  function nextPage() {
    if (pages.length && table.repeatScope !== 'EVERY') fail('组件 ' + componentId + ' 需要跨页，请将分录表显示页设为每页')
    if (pages.length >= LIMITS.pages) fail('打印页数超过本次分页上限')
    pages.push([])
    y = 0
    if (pages.length === 1 || table.repeatHeader) row(headers, headerHeightMm)
  }
  nextPage()
  const nextArea = heightMm - (table.repeatHeader ? headerHeightMm : 0)
  for (const [index, entry] of entries.entries()) {
    const cells = columns.map(col => {
      const where = componentId + ' 第' + (index + 1) + '条 ' + col.label
      const value = projected(entry, col.fieldKey, where)
      const result = lines(value, innerWidth(col), style, !amount(col.fieldKey) && col.wrap, where)
      if (amount(col.fieldKey) && result.length !== 1) fail(where + ' 的金额不能拆分')
      return result
    })
    const length = Math.max(...cells.map(cell => cell.length))
    const required = Math.max(minRowHeightMm, length * lh + 2 * padding)
    if (required <= heightMm - y + EPSILON) {
      row(cells, required)
      continue
    }
    // Preserve whole rows whenever a fresh page can hold one.
    if (required <= nextArea + EPSILON) {
      nextPage()
      row(cells, required)
      continue
    }
    let offset = 0
    while (offset < length) {
      const labelHeight = offset > 0 ? lh : 0
      const free = heightMm - y
      const count = Math.min(length - offset, Math.floor((free - labelHeight - 2 * padding + EPSILON) / lh))
      if (count < 1 || free + EPSILON < minRowHeightMm) {
        if (free + EPSILON >= nextArea) fail('组件 ' + componentId + ' 无法容纳续页标记及分录文本')
        nextPage()
        continue
      }
      const h = Math.max(minRowHeightMm, labelHeight + count * lh + 2 * padding)
      row(cells.map(cell => cell.slice(offset, offset + count)), h, offset > 0)
      offset += count
      if (offset < length) nextPage()
    }
  }
  return pages
}

/** Draw one projected voucher in paper millimetres. The caller supplies only authorized, preformatted strings. */
export function paginatePrintLayout(layout: unknown, data: PrintLayoutData, measure: PrintMeasure): PrintPage[] {
  const root = object(layout)
  checkLayoutSize(root)
  keys(root, ['schemaVersion', 'paper', 'outputStyle', 'nodes'])
  if (root.schemaVersion !== 1 || !Array.isArray(root.nodes) || root.nodes.length > LIMITS.nodes) fail('打印布局版本或组件数量无效')
  const paper = readPaper(root.paper), output = readStyle(root.outputStyle, baseStyle, true)
  // The output background fills the paper. Component fills remain transparent unless explicitly set.
  const inherited = { ...output, backgroundColor: null }
  const ids = new Set<string>()
  const nodes = root.nodes.map((raw, index) => forComponent(index, () => {
    const node = readComponent(raw, paper, inherited, data?.images)
    if (ids.has(node.componentId)) fail('打印布局的组件标识重复')
    ids.add(node.componentId)
    return node
  }))
  if (!data || !Array.isArray(data.entries) || !data.fields || typeof data.fields !== 'object') fail('缺少打印字段或分录投影')
  const tables = nodes.filter((node): node is Table => node.type === 'entryTable')
  if (tables.length > 1) throw new PrintLayoutComponentError(nodes.indexOf(tables[1]), '布局只能绑定一张分录表')
  const totals = new Set<string>()
  for (const [index, node] of nodes.entries()) {
    if (node.type !== 'field' || !total(node.fieldKey)) continue
    if (totals.has(node.fieldKey)) throw new PrintLayoutComponentError(index, '重复绘制同一项凭证合计')
    totals.add(node.fieldKey)
  }
  let blocks = 0, textUnits = 0, measuredUnits = 0
  const draw: Draw = (out, block) => {
    if (++blocks > LIMITS.blocks) fail('绘制块超过本次分页上限')
    out.push(block)
  }
  const lines: Lines = (value, width, style, wrap, where) => {
    textUnits += value.length
    if (textUnits > LIMITS.textUnits) fail('文本超过本次分页上限')
    return wrapText(value, width, wrap, text => {
      measuredUnits += text.length + 1
      if (measuredUnits > LIMITS.measuredUnits) fail('字体测量超过本次分页上限')
      const result = measure(text, style)
      if (!Number.isFinite(result) || result < 0) fail(where + ' 的正式字体测量失败')
      return result
    }, where)
  }
  const table = tables[0]
  const bodyPages = table ? forComponent(nodes.indexOf(table), () => tablePages(table, data.entries, lines, draw)) : [[]]
  return bodyPages.map((body, i) => {
    const page: PrintPage = { pageNumber: i + 1, widthMm: paper.widthMm, heightMm: paper.heightMm,
      backgroundColor: output.backgroundColor ?? '#FFFFFF', blocks: [] }
    for (const [index, node] of nodes.entries()) {
      if (node.type === 'entryTable') {
        for (const block of body) page.blocks.push(block)
        continue
      }
      const scope = node.type === 'field' && total(node.fieldKey) ? 'LAST' : node.repeatScope
      if ((scope === 'FIRST' && i !== 0) || (scope === 'LAST' && i + 1 !== bodyPages.length)) continue
      const { componentId, xMm, yMm, widthMm, heightMm, style } = node
      const box = { componentId, xMm, yMm, widthMm, heightMm }
      if (node.type === 'horizontalLine' || node.type === 'verticalLine') {
        const horizontal = node.type === 'horizontalLine'
        draw(page.blocks, { ...box, kind: 'line', xMm: horizontal ? xMm : xMm + widthMm / 2,
          yMm: horizontal ? yMm + heightMm / 2 : yMm, widthMm: horizontal ? widthMm : 0,
          heightMm: horizontal ? 0 : heightMm, strokeColor: style.borderColor, strokeWidthMm: style.strokeWidthMm })
        continue
      }
      if (node.type === 'field' && table && (total(node.fieldKey) || signatures.has(node.fieldKey))
        && xMm < table.xMm + table.widthMm - EPSILON && xMm + widthMm > table.xMm + EPSILON
        && yMm < table.yMm + table.heightMm - EPSILON && yMm + heightMm > table.yMm + EPSILON) {
        throw new PrintLayoutComponentError(index, '第' + page.pageNumber + '页的合计或签字区域与分录表重叠')
      }
      if (node.type === 'rect' || style.backgroundColor || node.textBorderMm > 0) draw(page.blocks, { ...box, kind: 'rect',
        fillColor: style.backgroundColor, strokeColor: style.borderColor, strokeWidthMm: node.type === 'rect' ? style.strokeWidthMm : node.textBorderMm })
      if (node.type === 'image' || node.type === 'logo') {
        draw(page.blocks, { kind: 'image', componentId, ...node.fitted, resourceId: node.resourceId, resourceSha256: node.resourceSha256 })
      }
      if (node.type === 'field' || node.type === 'text') {
        forComponent(index, () => {
          const value = node.type === 'field' ? projected(data.fields, node.fieldKey, componentId) : node.text
          const where = '第' + page.pageNumber + '页组件 ' + componentId
          const inset = node.textBorderMm
          const inner = { xMm: xMm + inset, yMm: yMm + inset, widthMm: widthMm - 2 * inset, heightMm: heightMm - 2 * inset }
          if (inner.widthMm <= 0 || inner.heightMm <= 0) fail(where + ' 的边框占满可绘制区域')
          drawLines(page.blocks, draw, lines(value, inner.widthMm, style, style.wrap, where), inner, componentId, style, style.alignment)
        })
      }
    }
    return page
  })
}
