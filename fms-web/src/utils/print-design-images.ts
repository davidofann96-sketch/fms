import { readPrintTemplateImage } from '../api/p1'

export type PrintImageReference = { resourceId: string; resourceSha256: string }
export type PrintDesignImage = PrintImageReference & { widthPx: number; heightPx: number; url: string }

export const isPrintImageReference = (value: { resourceId?: string; resourceSha256?: string }): value is PrintImageReference =>
  /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/.test(value.resourceId ?? '')
  && /^[0-9a-f]{64}$/.test(value.resourceSha256 ?? '')

export async function loadPrintDesignImage(tenantCode: string, templateId: string, reference: PrintImageReference,
  versionId: string | undefined, signal: AbortSignal): Promise<PrintDesignImage> {
  if (!isPrintImageReference(reference) || !globalThis.crypto?.subtle) {
    throw new Error('无法验证打印图片资源')
  }
  const { mediaType, bytes } = await readPrintTemplateImage(tenantCode, templateId, reference.resourceId, versionId, signal)
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', bytes))
  const hex = Array.from(digest, byte => byte.toString(16).padStart(2, '0')).join('')
  if (hex !== reference.resourceSha256) throw new Error('打印图片和布局引用不一致')

  const blob = new Blob([bytes], { type: mediaType })
  const bitmap = await createImageBitmap(blob)
  const { width: widthPx, height: heightPx } = bitmap
  bitmap.close()
  if (widthPx < 1 || widthPx > 4096 || heightPx < 1 || heightPx > 4096) {
    throw new Error('打印图片尺寸不可用')
  }
  signal.throwIfAborted()
  return { ...reference, widthPx, heightPx, url: URL.createObjectURL(blob) }
}
