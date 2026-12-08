export type GeneralLedgerSubjectOption = { subjectCode: string; level: number; leaf: boolean; enabled: boolean }

export function filterGeneralLedgerSubjects<T extends GeneralLedgerSubjectOption>(subjects: T[], level: string, showDisabled: boolean, leafOnly = true) {
  return subjects.filter((subject) => {
    if ((leafOnly && !subject.leaf) || (!showDisabled && !subject.enabled)) return false
    if (level === '全部') return true
    if (level === '末级') return subject.leaf
    return subject.level === Number(level)
  })
}
