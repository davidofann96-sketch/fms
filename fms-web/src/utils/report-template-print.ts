import type { ReportTemplatePreviewRow } from '../api/p1'
import { buildReportTemplateLayout, buildReportTemplateTableHtml, escapeReportTemplateHtml } from './report-template-layout'

export interface ReportTemplatePrintData {
  templateName: string
  reportType: string
  tenantName?: string
  year: number
  month: number
  preparedBy?: string
  reviewedBy?: string
  rows: ReportTemplatePreviewRow[]
}

export type PrintWindowOpener = () => (Window | null)

export function buildReportTemplatePrintHtml(data: ReportTemplatePrintData) {
  const title = data.reportType || '财务报表'
  const documentTitle = `${title} - 报表模板`
  const table = buildReportTemplateTableHtml(buildReportTemplateLayout(data.reportType, data.rows))

  return `<!doctype html>
<html lang="zh-CN">
<head>
  <meta charset="UTF-8" />
  <title>${escapeReportTemplateHtml(documentTitle)}</title>
  <style>
    @page { size: A4 landscape; margin: 14mm; }
    * { box-sizing: border-box; }
    body { margin: 0; color: #1f2937; font-family: "Microsoft YaHei", Arial, sans-serif; font-size: 12px; }
    header { margin-bottom: 10px; }
    h1 { margin: 0 0 8px; font-size: 20px; line-height: 1.3; text-align: center; }
    .meta-row, .signature-row { display: flex; justify-content: space-between; gap: 12px; color: #374151; line-height: 1.6; }
    table { width: 100%; border-collapse: collapse; table-layout: fixed; }
    th, td { border: 1px solid #d1d5db; padding: 5px 6px; vertical-align: top; overflow-wrap: anywhere; }
    th { background: #f3f4f6; text-align: left; font-weight: 700; }
    .money { text-align: right; font-variant-numeric: tabular-nums; }
    .empty { text-align: center; color: #6b7280; padding: 28px; }
    .signature-row { margin-top: 12px; }
  </style>
</head>
<body>
  <header>
    <h1>${escapeReportTemplateHtml(title)}</h1>
    <div class="meta-row">
      <span>企业名称：${escapeReportTemplateHtml(data.tenantName || '-')}</span>
      <span>报表期间：${data.year}年${data.month}月</span>
      <span>单位：元</span>
    </div>
  </header>
  ${table}
  <div class="signature-row">
    <span>制表人：${escapeReportTemplateHtml(data.preparedBy || '')}</span>
    <span>审核人：${escapeReportTemplateHtml(data.reviewedBy || '')}</span>
    <span>企业负责人：</span>
  </div>
</body>
</html>`
}

export function printReportTemplatePreview(data: ReportTemplatePrintData, opener: PrintWindowOpener = () => window.open('', '_blank')) {
  const printWindow = opener()
  if (!printWindow) return false
  printWindow.document.open()
  printWindow.document.write(buildReportTemplatePrintHtml(data))
  printWindow.document.close()
  printWindow.focus()
  printWindow.print()
  return true
}
