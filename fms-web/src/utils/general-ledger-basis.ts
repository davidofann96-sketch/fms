export function generalLedgerBasisLabel(includeUnposted: boolean) {
  return includeUnposted ? '非正式/试算口径（含未记账凭证）' : '正式口径（仅已记账凭证）'
}

export function generalLedgerQueryOptions(includeUnposted: boolean) {
  return { includeUnposted }
}
