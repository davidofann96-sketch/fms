import type { AccountingSubjectTree, AuxiliaryRule, AuxiliaryType, AuxiliaryValue } from '../api/p1'

export interface VoucherEntryOptions {
  subjectTree: AccountingSubjectTree
  ruleRows: AuxiliaryRule[]
  typeRows: AuxiliaryType[]
  valueRows: Record<string, AuxiliaryValue[]>
}

export interface AuxiliaryRequirement {
  dimCode: string
  dimName: string
  required: boolean
  allowMulti: boolean
  values: AuxiliaryValue[]
  sourceRuleName: string
  sourceRuleRevision?: string
}

type Dimension = NonNullable<AuxiliaryRule['ruleDefinition']>['dimensions'][number]
type SelectedDimension = { dimension: Dimension; rule: AuxiliaryRule }
type RuleSelection = Map<string, SelectedDimension> | string

function positiveId(value?: string | null): value is string {
  return typeof value === 'string' && /^[1-9][0-9]{0,18}$/.test(value)
    && (value.length < 19 || value <= '9223372036854775807')
}

function groupMembersKnown(tree: AccountingSubjectTree, refs: string[]): boolean {
  if (!Array.isArray(refs) || refs.length < 2) return false
  const members = new Set(refs)
  if (members.size !== refs.length || [...members].some(ref => !positiveId(ref))) return false

  const confirmed = new Set<string>()
  const rowIds = new Set<string>()
  for (const row of tree.subjects) {
    if (!row || row.tenantCode !== tree.tenantCode || row.year !== tree.year || row.versionCode !== tree.versionCode) return false
    const stableId = row.stableSubjectId
    if (!positiveId(stableId) || !members.has(stableId)) continue
    if (row.enabled !== true || row.leaf !== true || !positiveId(row.subjectId)
        || confirmed.has(stableId) || rowIds.has(row.subjectId)) return false
    confirmed.add(stableId)
    rowIds.add(row.subjectId)
  }
  return confirmed.size === members.size
}

function completeRequirements(rules: AuxiliaryRule[], tree: AccountingSubjectTree,
  subject: AccountingSubjectTree['subjects'][number]): RuleSelection {
  if (!positiveId(subject.stableSubjectId) || !positiveId(subject.subjectId)) return '目标科目的稳定身份无法核实'
  const exact = new Map<string, SelectedDimension>()
  const broad = new Map<string, SelectedDimension>()
  for (const rule of rules) {
    const definition = rule.ruleDefinition
    if (!definition || definition.formatVersion !== 1 || rule.scopeKnown !== true) return '凭证辅助规则的科目范围尚未核实'
    // scopeKnown 来自服务端对完整年度科目集合的核验。科目组还需逐项核当前页面快照。
    let ref: string
    switch (definition.scopeKind) {
      case 'SUBJECT':
        ref = subject.stableSubjectId
        break
      case 'GROUP':
        if (rule.tenantCode !== tree.tenantCode || rule.versionCode !== tree.versionCode
            || !groupMembersKnown(tree, definition.scopeRefs)) return '凭证辅助规则的科目组成员无法核实'
        ref = subject.stableSubjectId
        break
      case 'CATEGORY':
        if (!['资产', '负债', '共同', '权益', '成本', '损益'].includes(subject.category)) return '目标科目的类别无法核实'
        ref = subject.category
        break
      case 'LEVEL':
        if (!Number.isInteger(subject.level) || subject.level < 1 || subject.level > 4) return '目标科目的级次无法核实'
        ref = String(subject.level)
        break
      default: return '凭证辅助规则的范围成员无法核实'
    }
    if (!definition.scopeRefs.includes(ref)) continue
    const selected = definition.scopeKind === 'SUBJECT' ? exact : broad
    for (const dimension of definition.dimensions) {
      if (selected.has(dimension.dimTypeId)) return '同一维度存在重复或无法确定覆盖关系的辅助规则'
      selected.set(dimension.dimTypeId, { dimension, rule })
    }
  }
  for (const [code, dimension] of exact) broad.set(code, dimension)
  return broad
}

function legacyRequirements(rules: AuxiliaryRule[], tree: AccountingSubjectTree, subjectCode: string): RuleSelection {
  const ranks = new Map<string, number>()
  for (let code = subjectCode; code;) {
    const node = tree.subjects.find(subject => subject.subjectCode === code)
    if (!node || ranks.has(code)) return '凭证辅助规则的科目父链无法核实'
    ranks.set(code, ranks.size)
    code = node.parentCode
  }
  const dimensions = new Map<string, SelectedDimension>()
  const nearest = new Map<string, number>()
  const seen = new Map<string, Set<string>>()
  for (const rule of rules) {
    const scope = rule.subjectScope?.trim()
    if (!scope) return '凭证辅助规则的科目范围尚未核实'
    const rank = ranks.get(scope)
    if (rank === undefined) {
      if (subjectCode.startsWith(scope)) return '凭证辅助规则的科目父链无法核实'
      continue
    }
    if (!rule.dimTypes.length || !['必填', '选填'].includes(rule.required ?? '')) return '凭证辅助规则的填写要求无法核实'
    const atScope = seen.get(scope) ?? new Set<string>()
    seen.set(scope, atScope)
    for (const code of rule.dimTypes) {
      if (atScope.has(code)) return '同一科目范围存在重复辅助规则'
      atScope.add(code)
      if (rank >= (nearest.get(code) ?? Infinity)) continue
      nearest.set(code, rank)
      dimensions.set(code, {
        dimension: { dimTypeId: code, required: rule.required === '必填', multiValue: rule.allowMulti === true }, rule
      })
    }
  }
  return dimensions
}

export function resolveVoucherRequirements(options: VoucherEntryOptions, subjectCode: string): AuxiliaryRequirement[] | string {
  const tree = options.subjectTree
  const matches = tree.subjects.filter(subject => subject.subjectCode === subjectCode)
  const target = matches[0]
  if (matches.length !== 1 || !target?.enabled || !target.leaf) return '请选择当前年度可用的末级科目'
  if (options.ruleRows.some(rule => rule.status === '启用' && (rule.ruleDefinition != null || rule.scopeKnown != null)
      && (!rule.applicableBusinesses.length || rule.applicableBusinesses.some(business => !['期初', '凭证'].includes(business))))) {
    return '凭证辅助规则的适用业务尚未核实'
  }
  const rules = options.ruleRows.filter(rule => rule.status === '启用' && rule.applicableBusinesses.includes('凭证'))
  if (!rules.length) return []
  const dimensions = rules.some(rule => rule.ruleDefinition != null || rule.scopeKnown != null)
    ? completeRequirements(rules, tree, target) : legacyRequirements(rules, tree, subjectCode)
  if (typeof dimensions === 'string') return dimensions
  const requirements: AuxiliaryRequirement[] = []
  for (const { dimension, rule } of dimensions.values()) {
    const type = options.typeRows.find(type => type.dimCode === dimension.dimTypeId && type.enabled)
    if (!type) return `辅助核算维度不可用：${dimension.dimTypeId}`
    requirements.push({ dimCode: type.dimCode, dimName: type.displayName, required: dimension.required,
      allowMulti: dimension.multiValue, values: options.valueRows[type.dimCode], sourceRuleName: rule.ruleName,
      sourceRuleRevision: positiveId(rule.sourceRuleRevision) ? rule.sourceRuleRevision : undefined })
  }
  return requirements
}
