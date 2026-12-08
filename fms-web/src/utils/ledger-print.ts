export function ledgerPrintGuard(rows: unknown[] | null | undefined) {
  if (!rows?.length) {
    return { allowed: false, message: '当前无可打印数据。' }
  }
  return { allowed: true }
}

export function formatLedgerAmount(value: string | number | null | undefined) {
  if (value == null) return '—'
  if (value === '***') return '***'
  const amount = /^(-?)([0-9]+)(?:\.([0-9]+))?$/.exec(String(value))
  if (!amount) return '—'

  const fraction = (amount[3] ?? '').padEnd(3, '0')
  const cents = BigInt(amount[2]) * 100n + BigInt(fraction.slice(0, 2)) + (fraction[2] >= '5' ? 1n : 0n)
  const sign = amount[1] === '-' && cents !== 0n ? '-' : ''
  return `${sign}${cents / 100n}.${String(cents % 100n).padStart(2, '0')}`
}
