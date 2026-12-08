import type { ReportTemplateRecord } from '../api/p1'

export interface ReportTemplateActionContext {
  tenantCode: string
  permissions: string[]
}

export function canPublishReportTemplate(row: ReportTemplateRecord, context: ReportTemplateActionContext) {
  return Boolean(
    row.systemPreset &&
      context.tenantCode === 'system' &&
      context.permissions.includes('report:template_system_manage') &&
      context.permissions.includes('report:template_publish') &&
      row.publishStatus !== '已发布'
  )
}

export function canCreateReportTemplate(row: ReportTemplateRecord, context: ReportTemplateActionContext) {
  if (!row.systemPreset) return false
  if (context.tenantCode === 'system') {
    return context.permissions.includes('report:template_system_manage') && context.permissions.includes('report:template_copy')
  }
  return context.permissions.includes('report:template_create')
}

export function canCopyReportTemplate(row: ReportTemplateRecord, context: ReportTemplateActionContext) {
  return Boolean(!row.systemPreset && context.tenantCode !== 'system' && context.permissions.includes('report:template_copy'))
}

export function canEditReportTemplate(row: ReportTemplateRecord, context: ReportTemplateActionContext) {
  if (context.tenantCode === 'system') {
    return Boolean(
      row.systemPreset &&
        row.publishStatus !== '已发布' &&
        context.permissions.includes('report:template_system_manage') &&
        context.permissions.includes('report:template_edit')
    )
  }
  return Boolean(!row.systemPreset && context.permissions.includes('report:template_edit'))
}
