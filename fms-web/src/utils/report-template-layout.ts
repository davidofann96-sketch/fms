import type { ReportTemplatePreviewRow } from '../api/p1'

export interface ReportTemplateLayoutCell {
  text: string
  itemKey?: string
  indentLevel?: number
  bold?: boolean
  money?: boolean
  amountRole?: 'opening' | 'period' | 'closing' | 'comparison'
  comparisonKey?: string
}

export interface ReportTemplateLayout {
  headers: string[]
  rows: ReportTemplateLayoutCell[][]
  columnWidths: number[]
}

const blankMoney = (row?: ReportTemplatePreviewRow, amountRole?: ReportTemplateLayoutCell['amountRole']): ReportTemplateLayoutCell => ({
  text: '', money: true, itemKey: row?.itemKey, amountRole
})

function itemCell(row?: ReportTemplatePreviewRow): ReportTemplateLayoutCell {
  return {
    text: row?.itemName || '',
    itemKey: row?.itemKey,
    indentLevel: row?.indentLevel || 0,
    bold: row?.bold === true
  }
}

function lineCell(row?: ReportTemplatePreviewRow): ReportTemplateLayoutCell {
  return { text: row ? String(row.lineNo) : '', itemKey: row?.itemKey }
}

function alignBeforeFinalTotal(
  rows: ReportTemplatePreviewRow[],
  targetLength: number,
  totalKey: string,
  preferredBoundaryKey?: string
) {
  const blanks = Math.max(targetLength - rows.length, 0)
  if (!blanks) return rows
  const boundaryIndex = preferredBoundaryKey
    ? rows.findIndex(row => row.itemKey === preferredBoundaryKey)
    : -1
  if (boundaryIndex > 0) {
    return [
      ...rows.slice(0, boundaryIndex),
      ...Array<ReportTemplatePreviewRow | undefined>(blanks).fill(undefined),
      ...rows.slice(boundaryIndex)
    ]
  }
  const finalRow = rows.at(-1)
  if (finalRow?.itemKey === totalKey) {
    return [...rows.slice(0, -1), ...Array<ReportTemplatePreviewRow | undefined>(blanks).fill(undefined), finalRow]
  }
  return [...rows, ...Array<ReportTemplatePreviewRow | undefined>(blanks).fill(undefined)]
}

function textLength(value: string) {
  return Array.from(value).reduce((sum, char) => sum + (/[^\x00-\xff]/.test(char) ? 2 : 1), 0)
}

function printableColumnWidths(headers: string[], rows: ReportTemplateLayoutCell[][]) {
  const minimums = headers.map((header, index) => {
    if (header === '行次') return 6
    if (rows.some(row => row[index]?.money)) return 11
    return headers.length >= 8 ? 12 : 16
  })
  const remaining = Math.max(100 - minimums.reduce((sum, width) => sum + width, 0), 0)
  const demands = headers.map((header, index) => {
    const longest = Math.max(textLength(header), ...rows.map(row => textLength(row[index]?.text || '')))
    return Math.max(1, Math.min(longest, 40))
  })
  const totalDemand = demands.reduce((sum, demand) => sum + demand, 0)
  const widths = minimums.map((minimum, index) => minimum + remaining * demands[index] / totalDemand)
  const rounded = widths.map(width => Number(width.toFixed(5)))
  rounded[rounded.length - 1] = Number((rounded.at(-1)! + 100 - rounded.reduce((sum, width) => sum + width, 0)).toFixed(5))
  return rounded
}

function layout(headers: string[], rows: ReportTemplateLayoutCell[][]): ReportTemplateLayout {
  return { headers, rows, columnWidths: printableColumnWidths(headers, rows) }
}

export function buildReportTemplateLayout(
  reportType: string,
  sourceRows: ReportTemplatePreviewRow[],
  visibleColumns: string[] = [],
  context?: { year: number; month: number }
): ReportTemplateLayout {
  const rows = sourceRows.filter(row => row.visible !== false)

  if (reportType === '资产负债表') {
    const totalIndex = rows.findIndex(row => row.itemKey === 'ASSET_TOTAL')
    const splitIndex = totalIndex >= 0 ? totalIndex + 1 : Math.ceil(rows.length / 2)
    const assets = rows.slice(0, splitIndex)
    const liabilitiesAndEquity = rows.slice(splitIndex)
    const rowCount = Math.max(assets.length, liabilitiesAndEquity.length)
    const alignedAssets = alignBeforeFinalTotal(assets, rowCount, 'ASSET_TOTAL', 'BS_NON_CURRENT_ASSETS')
    const alignedRight = alignBeforeFinalTotal(liabilitiesAndEquity, rowCount, 'LIABILITY_EQUITY_TOTAL', 'BS_EQUITY')
    const headers = ['资产', '行次', '期初余额', '期末余额', '负债和所有者权益', '行次', '期初余额', '期末余额']
    const layoutRows = Array.from({ length: rowCount }, (_, index) => {
        const asset = alignedAssets[index]
        const right = alignedRight[index]
        return [
          itemCell(asset), lineCell(asset), blankMoney(asset, 'opening'), blankMoney(asset, 'closing'),
          itemCell(right), lineCell(right), blankMoney(right, 'opening'), blankMoney(right, 'closing')
        ]
      })
    return layout(headers, layoutRows)
  }

  if (reportType === '利润表') {
    const defaults = ['项目', '行次', '本期金额', '本年累计金额']
    const columnKeys = visibleColumns.length ? visibleColumns : defaults
    const headers = columnKeys.map(header => header.replace(/^(\d{4}年\d{1,2}月)金额$/, '$1'))
    return layout(headers, rows.map(row => columnKeys.map(header => {
      if (header === '项目') return itemCell(row)
      if (header === '行次') return lineCell(row)
      if (header === '本年累计金额') return blankMoney(row, 'closing')
      if (header === '本期金额' || header === '月（本期金额）'
        || (context && header === `${context.year}年${context.month}月金额`)) return blankMoney(row, 'period')
      return { ...blankMoney(row, 'comparison'), comparisonKey: header }
    })))
  }

  const headers = ['行次', '项目', '金额']
  return layout(headers, rows.map(row => [lineCell(row), itemCell(row), blankMoney(row, 'period')]))
}

export function buildReportTemplateTableHtml(layout: ReportTemplateLayout) {
  const columns = layout.columnWidths.map(width => `<col style="width:${width}%" />`).join('')
  const headers = layout.headers.map(header => `<th>${escapeHtml(header)}</th>`).join('')
  const body = layout.rows.map(row => {
    const cells = row.map(cell => {
      const indent = Math.max(cell.indentLevel || 0, 0) * 18
      const style = [
        indent ? `padding-left:${indent}px` : '',
        cell.bold ? 'font-weight:700' : '',
        cell.money ? 'text-align:right;font-variant-numeric:tabular-nums' : ''
      ].filter(Boolean).join(';')
      return `<td${style ? ` style="${style}"` : ''}>${escapeHtml(cell.text)}</td>`
    }).join('')
    return `<tr>${cells}</tr>`
  }).join('')
  return `<table><colgroup>${columns}</colgroup><thead><tr>${headers}</tr></thead><tbody>${body || `<tr><td class="empty" colspan="${layout.headers.length}">暂无模板预览数据</td></tr>`}</tbody></table>`
}

export function escapeReportTemplateHtml(value: string) {
  return escapeHtml(value)
}

function escapeHtml(value: string) {
  return value
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}
