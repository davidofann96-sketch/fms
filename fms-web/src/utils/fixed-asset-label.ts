type PrintWindow = {
  document: { open: () => void; write: (html: string) => void; close: () => void }
  addEventListener: (event: string, handler: () => void, options?: { once?: boolean }) => void
  focus: () => void
  print: () => void
}

export function validateAssetLabelSelection(assetIds: readonly (number | string)[]) {
  return assetIds.length ? '' : '请先勾选需要打印标签的资产'
}

export function openPrintDocument(
  html: string,
  opener: () => PrintWindow | null = () => window.open('', '_blank') as PrintWindow | null
) {
  const printWindow = opener()
  if (!printWindow) return false
  printWindow.addEventListener('load', () => {
    printWindow.focus()
    printWindow.print()
  }, { once: true })
  printWindow.document.open()
  printWindow.document.write(html)
  printWindow.document.close()
  return true
}
