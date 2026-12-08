export type FinancialReportPeriodType = 'MONTH' | 'QUARTER' | 'HALF_YEAR' | 'YEAR'

export interface FinancialReportPeriodSource {
  month: number
  periodName?: string
  status?: string
}

export interface FinancialReportPeriodOption {
  label: string
  value: number
}

export interface FinancialReportPrintGuard {
  allowed: boolean
  message?: string
}

export const PROFIT_PERIOD_MODE_CURRENT = '期间模式：仅当前期间'
export const PROFIT_PERIOD_MODE_YTD = '期间模式：年初至今'
export const PROFIT_PRIOR_YTD_VISIBLE = '上年同期累计：显示'

export function normalizeAllSelection<T>(selected: Array<T | 'ALL'>, available: T[]): T[] {
  if (selected.includes('ALL')) return [...available]
  return selected.filter((item): item is T => item !== 'ALL' && available.includes(item as T))
}

export function filterFinancialReportSnapshots<T extends { reportType: string; periodType?: string | null; month: number }>(
  snapshots: T[],
  reportType: string,
  periodTypes: string[],
  months: number[]
): T[] {
  const typeOrder = ['MONTH', 'QUARTER', 'HALF_YEAR', 'YEAR']
  return snapshots
    .filter(item => item.reportType === reportType)
    .filter(item => periodTypes.includes(item.periodType || 'MONTH'))
    .filter(item => months.includes(item.month))
    .slice()
    .sort((left, right) => left.month - right.month
      || typeOrder.indexOf(left.periodType || 'MONTH') - typeOrder.indexOf(right.periodType || 'MONTH'))
}

export function resolveProfitReportColumns(settings: string[] | null | undefined, year: number, month: number) {
  const selected = settings || []
  const usesMode = selected.includes(PROFIT_PERIOD_MODE_CURRENT) || selected.includes(PROFIT_PERIOD_MODE_YTD)
  if (!usesMode) return selected.length ? [...new Set(selected)] : ['项目', '行次', `${year}年${month}月金额`, '本年累计金额']
  const startMonth = selected.includes(PROFIT_PERIOD_MODE_YTD) ? 1 : month
  const periodColumns = Array.from({ length: month - startMonth + 1 }, (_, index) => `${year}年${startMonth + index}月金额`)
  return [
    '项目',
    '行次',
    ...periodColumns,
    '本年累计金额',
    ...(selected.includes(PROFIT_PRIOR_YTD_VISIBLE) ? ['上年同期累计金额'] : [])
  ]
}

export function selectPublishedSystemPresets<T extends { publishStatus?: string; enabled?: boolean }>(presets: T[]) {
  return presets.filter(preset => preset.publishStatus === '已发布' && preset.enabled !== false)
}

export function buildFinancialReportPeriodOptions(
  periodType: FinancialReportPeriodType | string,
  periods: FinancialReportPeriodSource[]
): FinancialReportPeriodOption[] {
  if (periodType === 'QUARTER') {
    return [
      { label: '第1季度', value: 3 },
      { label: '第2季度', value: 6 },
      { label: '第3季度', value: 9 },
      { label: '第4季度', value: 12 }
    ]
  }
  if (periodType === 'HALF_YEAR') return [{ label: '中报', value: 6 }]
  if (periodType === 'YEAR') return [{ label: '年报', value: 12 }]
  return periods
    .filter((item) => item.status !== '停用')
    .slice()
    .sort((a, b) => a.month - b.month)
    .map((item) => ({ label: `${item.month}月`, value: item.month }))
}

export function financialReportResultHeading(status?: string | null) {
  return !status || status === '试算' ? '试算报表' : '正式报表'
}

export function financialReportResultHint(status?: string | null) {
  return !status || status === '试算'
    ? '试算数据会随凭证和账簿数据变化'
    : '正式报表为结账成功后生成的数据'
}

export function formalFinancialReportListTitle() {
  return '正式报表列表'
}

export function formalFinancialReportListHint() {
  return '结账后生成的正式报表，可复核、锁定和解锁'
}

export function financialReportPrintGuard(rows: unknown[] | null | undefined): FinancialReportPrintGuard {
  if (!rows?.length) {
    return {
      allowed: false,
      message: '暂无报表数据，不能打印。请先查询试算报表或选择已有正式报表。'
    }
  }
  return { allowed: true }
}

export function buildFinancialReportLayoutRows(rows: FinancialReportRow[]): ReportTemplatePreviewRow[] {
  return rows.map((row, index) => ({
    lineNo: row.lineNo || index + 1,
    itemKey: row.itemKey,
    itemName: row.itemName,
    itemType: row.itemType || '数据行',
    displayType: row.displayType || '项目',
    indentLevel: row.indentLevel || 0,
    bold: row.bold === true,
    visible: row.visible !== false,
    sourceSubjects: row.sourceSubjects || [],
    formula: row.formula || '',
    amount: ''
  }))
}
import type { FinancialReportRow, ReportTemplatePreviewRow } from '../api/p1'
