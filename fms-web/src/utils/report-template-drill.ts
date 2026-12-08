import type { ReportTemplatePreviewRow } from '../api/p1'

export interface ReportTemplateDrillContext {
  year: number
  month: number
}

export function firstReportTemplateDrillSubject(row: ReportTemplatePreviewRow) {
  const mappingSubject = row.sourceSubjectMappings?.find((mapping) => mapping.subjectCode)?.subjectCode
  if (mappingSubject) return mappingSubject
  return row.sourceSubjects?.find(Boolean) || ''
}

export function buildReportTemplateDrillQuery(row: ReportTemplatePreviewRow, context: ReportTemplateDrillContext) {
  const subjectCode = firstReportTemplateDrillSubject(row)
  if (!subjectCode) return null
  return {
    year: String(context.year),
    month: String(context.month),
    subjectCode
  }
}
