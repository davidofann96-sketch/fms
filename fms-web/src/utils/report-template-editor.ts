import type { ReportTemplateLine } from '../api/p1'

export type ReportTemplateSubjectMapping = {
  subjectCode: string
  direction: string
  balanceBasis: string
  display: boolean
  remark: string
}

export type EditableReportTemplateLine = ReportTemplateLine & {
  itemCode: string
  itemType: string
  displayFormat: string
  indentLevel: number
  bold: boolean
  visible: boolean
  remark: string
  sourceSubjectMappings: ReportTemplateSubjectMapping[]
}

export function createReportTemplateLine(lineNo: number, itemKey = `ITEM_${Date.now()}`): EditableReportTemplateLine {
  return {
    lineNo,
    itemKey,
    itemCode: '',
    itemName: '',
    itemType: '数据行',
    displayType: '项目',
    displayFormat: '#,##0.00',
    indentLevel: 0,
    bold: false,
    visible: true,
    remark: '',
    sourceSubjects: [],
    sourceSubjectMappings: [],
    formula: ''
  }
}

export function normalizeReportTemplateLine(line: ReportTemplateLine): EditableReportTemplateLine {
  const mappings = line.sourceSubjectMappings?.length
    ? line.sourceSubjectMappings
    : (line.sourceSubjects || []).map((subjectCode) => ({
        subjectCode,
        direction: '加项',
        balanceBasis: '余额',
        display: true,
        remark: ''
      }))

  return {
    ...line,
    itemCode: line.itemCode || line.itemKey,
    itemType: line.itemType || defaultItemType(line.displayType),
    displayFormat: line.displayFormat || '#,##0.00',
    indentLevel: line.indentLevel ?? 0,
    bold: line.bold ?? false,
    visible: line.visible ?? true,
    remark: line.remark || '',
    sourceSubjectMappings: mappings.map((mapping) => normalizeSubjectMapping(mapping))
  }
}

export function removeReportTemplateLine(lines: EditableReportTemplateLine[], index: number) {
  return lines.filter((_, itemIndex) => itemIndex !== index).map((line, itemIndex) => ({ ...line, lineNo: itemIndex + 1 }))
}

export function toReportTemplateSaveLines(lines: EditableReportTemplateLine[]): ReportTemplateLine[] {
  return lines.map((line, index) => {
    const sourceSubjectMappings = line.sourceSubjectMappings
      .filter((mapping) => mapping.subjectCode)
      .map((mapping) => normalizeSubjectMapping(mapping))

    return {
      lineNo: index + 1,
      itemKey: line.itemKey,
      itemCode: line.itemCode,
      itemName: line.itemName,
      itemType: line.itemType,
      displayType: displayTypeForItemType(line.itemType),
      displayFormat: line.displayFormat,
      indentLevel: line.indentLevel,
      bold: line.bold,
      visible: line.visible,
      remark: line.remark,
      sourceSubjects: sourceSubjectMappings.map((mapping) => mapping.subjectCode),
      sourceSubjectMappings,
      formula: line.formula
    }
  })
}

export function normalizeSubjectMapping(mapping: Partial<ReportTemplateSubjectMapping>): ReportTemplateSubjectMapping {
  return {
    subjectCode: mapping.subjectCode || '',
    direction: normalizeMappingDirection(mapping.direction),
    balanceBasis: normalizeBalanceBasis(mapping.balanceBasis),
    display: mapping.display !== false,
    remark: mapping.remark || ''
  }
}

export function normalizeMappingDirection(direction?: string) {
  if (direction === '抵减' || direction === 'subtract') return '抵减'
  return '加项'
}

export function normalizeBalanceBasis(balanceBasis?: string) {
  if (balanceBasis === '明细借方余额' || balanceBasis === 'debit-detail') return '明细借方余额'
  if (balanceBasis === '明细贷方余额' || balanceBasis === 'credit-detail') return '明细贷方余额'
  if (balanceBasis === '借方发生额' || balanceBasis === 'period-debit') return '借方发生额'
  if (balanceBasis === '贷方发生额' || balanceBasis === 'period-credit') return '贷方发生额'
  return '余额'
}

export function defaultSubjectMapping(subjectCode = ''): ReportTemplateSubjectMapping {
  return normalizeSubjectMapping({ subjectCode })
}

export function defaultItemType(displayType: string) {
  if (displayType === '合计') return '合计行'
  if (displayType === '小计') return '小计行'
  if (displayType === '标题' || displayType === '空白行') return '文本行'
  return '数据行'
}

export function displayTypeForItemType(itemType: string) {
  if (itemType === '合计行') return '合计'
  if (itemType === '小计行') return '小计'
  if (itemType === '文本行') return '标题'
  return '项目'
}
