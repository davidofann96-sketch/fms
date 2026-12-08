export interface DownloadFile {
  fileName: string
  contentType: string
  content: string
  base64Encoded?: boolean
  signal?: AbortSignal
}

interface BinaryDownloadFile {
  fileName: string
  loadBlob: () => Promise<Blob>
  signal: AbortSignal
}

export async function downloadFile(result: DownloadFile | BinaryDownloadFile) {
  if (!result.fileName || ('contentType' in result && !result.contentType)) {
    throw new Error('下载文件信息不完整')
  }
  const signal = result.signal
  const source = 'loadBlob' in result ? result.loadBlob : makeDownloadBlob(result)
  const picker = (window as typeof window & {
    showSaveFilePicker?: (options: { suggestedName: string }) => Promise<{
      createWritable: () => Promise<{
        write: (data: Blob) => Promise<void>
        close: () => Promise<void>
        abort: () => Promise<void>
      }>
    }>
  }).showSaveFilePicker
  signal?.throwIfAborted()
  const handle = typeof picker === 'function' ? await picker.call(window, { suggestedName: result.fileName }) : undefined
  signal?.throwIfAborted()
  const blob = typeof source === 'function' ? await source() : source
  signal?.throwIfAborted()
  if (handle) {
    const writable = await handle.createWritable()
    try {
      signal?.throwIfAborted()
      await writable.write(blob)
      signal?.throwIfAborted()
      await writable.close()
    } catch (error) {
      if (signal) await writable.abort().catch(() => undefined)
      throw error
    }
    return result.fileName
  }
  const url = window.URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = result.fileName
  link.style.display = 'none'
  document.body.appendChild(link)
  link.click()
  link.remove()
  window.URL.revokeObjectURL(url)
  return result.fileName
}

export function makeDownloadBlob(result: DownloadFile) {
  return result.base64Encoded || result.fileName.toLowerCase().endsWith('.xlsx')
    ? base64Blob(result.content, result.contentType)
    : new Blob([result.content], { type: result.contentType || 'text/plain;charset=utf-8' })
}

function base64Blob(content: string, contentType: string) {
  const binary = window.atob(content)
  const bytes = new Uint8Array(binary.length)
  for (let index = 0; index < binary.length; index += 1) {
    bytes[index] = binary.charCodeAt(index)
  }
  return new Blob([bytes], { type: contentType })
}
