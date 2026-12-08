import type { AuxiliaryValue } from '../api/p1'

export function auxiliaryValueOptionLabel(value: AuxiliaryValue, separator = ' ') {
  const nameAndCode = `${value.valueCode}${separator}${value.valueName}`
  return value.dimCode === 'EMPLOYEE' && value.employeeRealName
    ? `${nameAndCode}（真实姓名：${value.employeeRealName}）`
    : nameAndCode
}
