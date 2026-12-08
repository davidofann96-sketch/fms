import type { TenantInitializationComponent, TenantInitializationResults, TenantPlatformDetail, TenantSourceFact } from '../api/p1'

const COMPONENT_NAMES: Record<TenantInitializationComponent, string> = {
  ADMIN_USER: '初始管理员', PRESET_ROLES: '预置角色', SETTLEMENT_METHODS: '结算方式',
  ACCOUNTING_SUBJECTS: '会计科目', SUBJECT_YEAR_VERSION: '科目年度版本', AUXILIARY_TYPES: '辅助核算类型',
  ACCOUNTING_PERIODS: '会计期间', VOUCHER_RULES: '凭证规则', VOUCHER_SUBJECT_MAPPINGS: '凭证科目映射',
  VOUCHER_AUXILIARY_MAPPINGS: '凭证辅助核算映射', BUSINESS_VOUCHER_TEMPLATES: '业务凭证模板',
  CARRY_FORWARD_RULES: '结转规则', ASSET_CATEGORIES: '资产分类', REPORT_TEMPLATES: '报表模板',
  REPORT_GENERATION_RULES: '报表生成规则', PRINT_TEMPLATES: '打印模板'
}

const COMPONENT_STATES = { SUCCEEDED: '已完成', FAILED: '失败', NOT_STARTED: '未执行', UNKNOWN: '待核' }
const FAILURE_LABELS = { INIT_FAILED: '初始化执行失败', SOURCE_CONFLICT: '来源冲突', PRECONDITION_FAILED: '未满足执行条件' }

export function tenantInitializationRows(
  results?: TenantInitializationResults | null,
  summary?: TenantPlatformDetail['initialization']['components']
) {
  return (Object.entries(COMPONENT_NAMES) as [TenantInitializationComponent, string][]).map(([code, name]) => {
    const result = results?.components[code]
    const item = result ?? summary?.[code]
    return {
      code,
      name,
      state: item ? COMPONENT_STATES[item.state] : '待核',
      count: item?.state === 'SUCCEEDED' ? item.objectCount ?? '待核' : !item || item.state === 'UNKNOWN' ? '待核' : '-',
      versions: result?.sourceVersions?.map(version => `${version.sourceCode} · ${version.versionCode}`).join('、') ?? '-',
      failure: result?.failure ? FAILURE_LABELS[result.failure] : '-'
    }
  })
}

export function tenantInitializationStatus(fact?: TenantSourceFact<boolean>) {
  if (fact?.state !== 'KNOWN') return '待核'
  return fact.value ? '已完成' : '未完成'
}
