import type {
  AuxiliarySupplementCandidate, AuxiliarySupplementEditorState, AuxiliarySupplementFileLine,
  AuxiliarySupplementFileProblem, AuxiliarySupplementGroup
} from '../api/p1'

export interface SupplementEditorRow {
  row: AuxiliarySupplementCandidate
  state: AuxiliarySupplementEditorState
}

export function supplementTarget(row: AuxiliarySupplementCandidate) {
  return row.voucherId && row.entryId ? `V/${row.voucherId}/${row.entryId}`
    : `B/${row.year}/${row.periodId}/${row.stableSubjectId}`
}

export function supplementFileRows(edits: SupplementEditorRow[]) {
  return edits.flatMap(({ row, state }) => {
    const required = state.dimensions.filter(dimension => dimension.required)
    const missing = row.missingByCombination.flatMap(group => group.dimTypeIds)
    const prefix = [supplementTarget(row), state.expectedState, String(row.year), row.periodId, row.subjectCode,
      row.documentNo ?? '', row.summary ?? '', state.debit, state.credit, [...new Set(missing)].join('、'), row.status]
    return state.groups.flatMap((group, index) => {
      const itemRows = group.items.map(item => {
        const option = state.dimensions.find(dimension => dimension.dimTypeId === item.dimTypeId)?.values
          .find(value => value.valueId === item.valueId)
        return [item.dimTypeId, option?.valueCode ?? '']
      })
      for (const dimension of required) {
        if (!group.items.some(item => item.dimTypeId === dimension.dimTypeId)) itemRows.push([dimension.dimTypeId, ''])
      }
      if (!itemRows.length) itemRows.push(['', ''])
      return itemRows.map(item => [...prefix, String(index + 1), group.debit, group.credit, ...item])
    })
  })
}

export function allocationUnits(amount: string): bigint | null {
  const parts = /^([0-9]{1,12})(?:\.([0-9]{1,6}))?$/.exec(amount)
  return parts ? BigInt(parts[1]) * 1_000_000n + BigInt((parts[2] ?? '').padEnd(6, '0')) : null
}

export function supplementFileGroups(edit: SupplementEditorRow, lines: AuxiliarySupplementFileLine[]) {
  const groups = new Map<number, AuxiliarySupplementGroup>()
  const errors: AuxiliarySupplementFileProblem[] = []
  const issue = (line: AuxiliarySupplementFileLine, message: string) =>
    errors.push({ rowNumber: line.rowNumber, subject: edit.row.subjectCode, message })
  for (const line of lines) {
    if (line.expectedState !== edit.state.expectedState) {
      issue(line, '原记录已变化，请重新导出此记录后填写')
      continue
    }
    let group = groups.get(line.group)
    if (!group) {
      group = { debit: line.debit, credit: line.credit, items: [] }
      groups.set(line.group, group)
    }
    if (allocationUnits(group.debit) !== allocationUnits(line.debit) || allocationUnits(group.credit) !== allocationUnits(line.credit)) {
      issue(line, '同一组合的分配借方和贷方必须一致')
      continue
    }
    if (!line.dimension) continue
    const dimension = edit.state.dimensions.find(option => option.dimTypeId === line.dimension)
    const value = dimension?.values.find(option => option.valueCode === line.valueCode)
    if (!value) {
      issue(line, `${dimension?.name ?? line.dimension} 缺少可选值，请填写当前启用的值编码`)
      continue
    }
    if (group.items.some(item => item.dimTypeId === line.dimension)) {
      issue(line, `${dimension?.name ?? line.dimension} 在同一个组合中重复，请保留一个值`)
      continue
    }
    group.items.push({ dimTypeId: line.dimension, valueId: value.valueId, valueName: value.valueName })
  }
  const ordered = [...groups.entries()].sort(([left], [right]) => left - right)
  if (!errors.length && lines.length && ordered.some(([number], index) => number !== index + 1)) {
    issue(lines[0], '组合序号须从 1 开始连续编号')
  }
  return { groups: ordered.map(([, group]) => group), errors }
}
