export interface GeneralLedgerSubjectSource {
  subjectCode: string
  subjectName: string
  parentCode?: string | null
  level?: number
}

export function generalLedgerSubjectTitle(subjects: readonly GeneralLedgerSubjectSource[], subjectCode: string) {
  const root = subjectAncestors(subjects, subjectCode)[0]
  return root ? `${root.subjectName}总账` : '总账'
}

export function generalLedgerSubjectName(
  subjects: readonly GeneralLedgerSubjectSource[],
  subjectCode: string,
  showFullName: boolean
) {
  const ancestors = subjectAncestors(subjects, subjectCode)
  if (!ancestors.length) return ''
  return showFullName ? ancestors.map((subject) => subject.subjectName).join(' / ') : ancestors.at(-1)?.subjectName || ''
}

function subjectAncestors(subjects: readonly GeneralLedgerSubjectSource[], subjectCode: string) {
  const byCode = new Map(subjects.map((subject) => [subject.subjectCode, subject]))
  const ancestors: GeneralLedgerSubjectSource[] = []
  const visited = new Set<string>()
  let current = byCode.get(subjectCode)
  while (current && !visited.has(current.subjectCode)) {
    ancestors.unshift(current)
    visited.add(current.subjectCode)
    current = current.parentCode ? byCode.get(current.parentCode) : undefined
  }
  return ancestors
}
