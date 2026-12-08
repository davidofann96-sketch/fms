export interface LedgerPeriodSource {
  month: number
  status?: string
}

export function buildLedgerPeriodOptions(periods: LedgerPeriodSource[]) {
  return [
    { label: '全部', value: 0 },
    ...periods
      .filter((period) => period.status !== '停用')
      .slice()
      .sort((left, right) => left.month - right.month)
      .map((period) => ({ label: `${period.month}月`, value: period.month }))
  ]
}
