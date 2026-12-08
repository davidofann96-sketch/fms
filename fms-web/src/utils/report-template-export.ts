import type { ReportTemplatePreviewRow } from '../api/p1'
import { buildReportTemplateLayout, buildReportTemplateTableHtml, escapeReportTemplateHtml } from './report-template-layout'

export interface ReportTemplateExportData {
  templateName: string
  reportType: string
  year: number
  month: number
  rows: ReportTemplatePreviewRow[]
}

export function buildReportTemplateExcelHtml(data: ReportTemplateExportData) {
  const title = `${data.templateName || data.reportType} - 报表模板`
  const table = buildReportTemplateTableHtml(buildReportTemplateLayout(data.reportType, data.rows))

  return `<!doctype html>
<html>
<head>
  <meta charset="utf-8" />
  <style>
    body { font-family: "Microsoft YaHei", Arial, sans-serif; }
    h1 { font-size: 18px; }
    .meta { color: #606266; margin-bottom: 12px; }
    table { border-collapse: collapse; width: 100%; }
    th, td { border: 1px solid #dcdfe6; padding: 6px 8px; font-size: 12px; }
    th { background: #f5f7fa; text-align: left; }
  </style>
</head>
<body>
  <h1>${escapeReportTemplateHtml(title)}</h1>
  <div class="meta">报表类型：${escapeReportTemplateHtml(data.reportType)}；预览期间：${data.year}年${data.month}月</div>
  ${table}
</body>
</html>`
}
