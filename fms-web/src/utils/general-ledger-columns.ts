export const generalLedgerColumnKeys = [
  'year', 'period', 'subject', 'opening', 'periodDebit', 'periodCredit', 'yearDebit', 'yearCredit', 'closing'
] as const

export type GeneralLedgerColumnKey = typeof generalLedgerColumnKeys[number]

export function defaultGeneralLedgerColumns(): GeneralLedgerColumnKey[] {
  return [...generalLedgerColumnKeys]
}

export function normalizeGeneralLedgerColumns(keys: readonly string[]): GeneralLedgerColumnKey[] {
  const valid = new Set(generalLedgerColumnKeys)
  const selected = new Set(keys.filter((key): key is GeneralLedgerColumnKey => valid.has(key as GeneralLedgerColumnKey)))
  selected.add('period')
  return generalLedgerColumnKeys.filter((key) => selected.has(key))
}
