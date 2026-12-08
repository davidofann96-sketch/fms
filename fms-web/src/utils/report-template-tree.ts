import type { EditableReportTemplateLine } from './report-template-editor'
import { createReportTemplateLine } from './report-template-editor'

export type ReportTemplateTreeNode = {
  id: string
  line: EditableReportTemplateLine
  children: ReportTemplateTreeNode[]
}

export function buildReportTemplateTree(lines: EditableReportTemplateLine[]): ReportTemplateTreeNode[] {
  const roots: ReportTemplateTreeNode[] = []
  const stack: ReportTemplateTreeNode[] = []
  for (const line of lines) {
    const level = Math.max(0, Math.min(line.indentLevel, stack.length))
    const node: ReportTemplateTreeNode = { id: line.itemKey, line, children: [] }
    stack.length = level
    if (level === 0) roots.push(node)
    else stack[level - 1].children.push(node)
    stack[level] = node
  }
  return roots
}

export function addChildLine(lines: EditableReportTemplateLine[], parentIndex: number) {
  const parent = lines[parentIndex]
  if (!parent) return lines
  const next = createReportTemplateLine(lines.length + 1)
  next.indentLevel = Math.min(5, parent.indentLevel + 1)
  const insertAt = subtreeEnd(lines, parentIndex)
  return [...lines.slice(0, insertAt), next, ...lines.slice(insertAt)]
}

export function removeLineSubtree(lines: EditableReportTemplateLine[], index: number) {
  if (!lines[index]) return lines
  return [...lines.slice(0, index), ...lines.slice(subtreeEnd(lines, index))].map((line, lineIndex) => ({ ...line, lineNo: lineIndex + 1 }))
}

export function moveLineWithinLevel(lines: EditableReportTemplateLine[], index: number, direction: -1 | 1) {
  const current = lines[index]
  if (!current) return lines
  const currentStart = index
  const currentEnd = subtreeEnd(lines, index)
  const siblings = siblingStarts(lines, current.indentLevel, parentIndex(lines, index))
  const siblingIndex = siblings.indexOf(currentStart)
  const targetStart = siblings[siblingIndex + direction]
  if (targetStart === undefined) return lines
  const targetEnd = subtreeEnd(lines, targetStart)
  if (direction < 0) {
    return [...lines.slice(0, targetStart), ...lines.slice(currentStart, currentEnd), ...lines.slice(targetEnd, currentStart), ...lines.slice(targetStart, targetEnd), ...lines.slice(currentEnd)]
  }
  return [...lines.slice(0, currentStart), ...lines.slice(currentEnd, targetStart), ...lines.slice(targetStart, targetEnd), ...lines.slice(currentStart, currentEnd), ...lines.slice(targetEnd)]
}

export function moveLineBefore(lines: EditableReportTemplateLine[], fromIndex: number, beforeIndex: number) {
  if (!lines[fromIndex] || !lines[beforeIndex] || fromIndex === beforeIndex) return lines
  if (lines[fromIndex].indentLevel !== lines[beforeIndex].indentLevel || parentIndex(lines, fromIndex) !== parentIndex(lines, beforeIndex)) return lines
  const fromEnd = subtreeEnd(lines, fromIndex)
  const moving = lines.slice(fromIndex, fromEnd)
  const remaining = [...lines.slice(0, fromIndex), ...lines.slice(fromEnd)]
  const adjustedTarget = beforeIndex > fromIndex ? beforeIndex - moving.length : beforeIndex
  return [...remaining.slice(0, adjustedTarget), ...moving, ...remaining.slice(adjustedTarget)]
}

function subtreeEnd(lines: EditableReportTemplateLine[], index: number) {
  const level = lines[index].indentLevel
  let end = index + 1
  while (end < lines.length && lines[end].indentLevel > level) end += 1
  return end
}

function siblingStarts(lines: EditableReportTemplateLine[], level: number, parent: number) {
  return lines.flatMap((line, index) => line.indentLevel === level && parentIndex(lines, index) === parent ? [index] : [])
}

function parentIndex(lines: EditableReportTemplateLine[], index: number) {
  const level = lines[index].indentLevel
  for (let cursor = index - 1; cursor >= 0; cursor -= 1) {
    if (lines[cursor].indentLevel < level) return cursor
  }
  return -1
}
