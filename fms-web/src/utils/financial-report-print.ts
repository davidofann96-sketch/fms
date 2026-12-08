import type { FinancialReportRow } from '../api/p1'
import { buildReportTemplateLayout, escapeReportTemplateHtml } from './report-template-layout'

export interface FinancialReportPrintData {
  tenantName: string
  periodLabel: string
  reportType: string
  preparedBy?: string | null
  reviewedBy?: string | null
  validationText?: string
  visibleColumns?: string[]
  year?: number
  month?: number
  rows: FinancialReportRow[]
}

export function buildFinancialReportPrintHtml(data: FinancialReportPrintData) {
  return wrapPrintDocument(buildFinancialReportPage(data), data.reportType)
}

export function buildFinancialReportsPrintHtml(reports: FinancialReportPrintData[]) {
  return wrapPrintDocument(reports.map(buildFinancialReportPage).join(''), '批量财务报表', true)
}

function buildFinancialReportPage(data: FinancialReportPrintData) {
  const layout = buildReportTemplateLayout(data.reportType, data.rows.map((row, index) => ({
    lineNo: index + 1, itemKey: row.itemKey, itemName: row.itemName, displayType: '项目', amount: ''
  })), data.visibleColumns || [], data.year && data.month ? { year: data.year, month: data.month } : undefined)
  const byKey = new Map(data.rows.map(row => [row.itemKey, row]))
  const columns = layout.columnWidths.map(width => `<col style="width:${width}%" />`).join('')
  const headers = layout.headers.map(header => `<th>${escapeReportTemplateHtml(header)}</th>`).join('')
  const body = layout.rows.map(row => `<tr>${row.map(cell => {
    const source = cell.itemKey ? byKey.get(cell.itemKey) : undefined
    let value = cell.text
    if (cell.money && source) {
      if (cell.amountRole === 'opening') value = money(source.openingAmount)
      else if (cell.amountRole === 'period') value = money(source.periodAmount)
      else if (cell.amountRole === 'closing') value = money(source.closingAmount)
      else value = '-'
    }
    const padding = (cell.indentLevel || 0) * 12
    return `<td class="${cell.money ? 'money' : ''}" style="padding-left:${padding + 5}px;${cell.bold ? 'font-weight:700;' : ''}">${escapeReportTemplateHtml(value)}</td>`
  }).join('')}</tr>`).join('')

  return `<section class="report-page"><h1>${escapeReportTemplateHtml(data.reportType)}</h1><div class="meta"><span>企业名称：${escapeReportTemplateHtml(data.tenantName)}</span><span>报表期间：${escapeReportTemplateHtml(data.periodLabel)}</span><span>单位：元</span></div><table><colgroup>${columns}</colgroup><thead><tr>${headers}</tr></thead><tbody>${body}</tbody></table><div class="signatures"><span>制表人：${escapeReportTemplateHtml(data.preparedBy || '')}</span><span>审核人：${escapeReportTemplateHtml(data.reviewedBy || '')}</span><span class="signature-reserved">企业负责人：</span></div></section>`
}

function wrapPrintDocument(body: string, title: string, batch = false) {
  return `<!doctype html><html lang="zh-CN"><head><meta charset="UTF-8" /><title>${escapeReportTemplateHtml(title)}</title><style>
@page { size: A4 landscape; margin: 10mm; }
*{box-sizing:border-box}body{margin:0;color:#1f2937;font:11px/1.45 "Microsoft YaHei",Arial,sans-serif}h1{text-align:center;font-size:20px;margin:0 0 8px}.meta,.signatures{display:flex;justify-content:space-between;gap:12px;margin:8px 0}table{width:100%;border-collapse:collapse;table-layout:fixed}th,td{border:1px solid #9ca3af;padding:5px;overflow-wrap:anywhere;vertical-align:middle}th{background:#f3f4f6}.money{text-align:right;font-variant-numeric:tabular-nums}.signatures{margin-top:14px}.signature-reserved{flex:0 0 42mm;min-width:42mm;text-align:left;white-space:nowrap}
.report-page{${batch ? 'page-break-after:always;' : ''}}.report-page:last-child{page-break-after:auto}
</style></head><body>${body}</body></html>`
}

export function printFinancialReport(data: FinancialReportPrintData, opener = () => window.open('', '_blank')) {
  return writeAndPrint(buildFinancialReportPrintHtml(data), opener)
}

export function printFinancialReports(data: FinancialReportPrintData[], opener = () => window.open('', '_blank')) {
  if (!data.length) return false
  return writeAndPrint(buildFinancialReportsPrintHtml(data), opener)
}

function writeAndPrint(html: string, opener: () => Window | null) {
  const printWindow = opener()
  if (!printWindow) return false
  printWindow.document.open()
  printWindow.document.write(html)
  printWindow.document.close()
  printWindow.focus()
  printWindow.print()
  return true
}

function money(value: number) {
  return Number(value || 0).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}
