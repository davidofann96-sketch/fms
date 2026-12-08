import { readPrintDesignFont } from '../api/p1'
import type { PrintMeasure } from './print-layout-pagination'

export const printDesignFontFamily = 'FmsStandardVoucherPrint'
const FONT_SIZE = 36144788
const FONT_SHA256 = '990c807e79c25662a5a9ecf7f971baeb2bf2eab9a559e5ecf15cdfdb8561d21f'
const PX_PER_MM = 96 / 25.4

function unicodeCoverage(bytes: ArrayBuffer) {
  // The sfnt is read only after its exact version digest has been checked.
  const view = new DataView(bytes)
  const tableCount = view.getUint16(4)
  let cmap = 0
  for (let index = 0; index < tableCount; index++) {
    const entry = 12 + index * 16
    if (view.getUint32(entry) === 0x636d6170) {
      cmap = view.getUint32(entry + 8)
      break
    }
  }
  if (!cmap) throw new Error('打印字体的字符目录不可用')

  const subtables: { offset: number; format: number }[] = []
  for (let index = 0; index < view.getUint16(cmap + 2); index++) {
    const record = cmap + 4 + index * 8
    const platform = view.getUint16(record)
    const encoding = view.getUint16(record + 2)
    if (platform !== 0 && (platform !== 3 || (encoding !== 1 && encoding !== 10))) continue
    const offset = cmap + view.getUint32(record + 4)
    const format = view.getUint16(offset)
    if (format === 4 || format === 12) subtables.push({ offset, format })
  }
  if (!subtables.length) throw new Error('打印字体的字符目录不可用')

  function hasGlyph(code: number, table: (typeof subtables)[number]) {
    const { format, offset } = table
    if (format === 12) {
      let low = 0
      let high = view.getUint32(offset + 12) - 1
      while (low <= high) {
        const index = (low + high) >>> 1
        const group = offset + 16 + index * 12
        const start = view.getUint32(group)
        const end = view.getUint32(group + 4)
        if (code < start) high = index - 1
        else if (code > end) low = index + 1
        else return view.getUint32(group + 8) + code - start !== 0
      }
      return false
    }

    if (code > 0xffff) return false
    const count = view.getUint16(offset + 6) / 2
    let low = 0
    let high = count - 1
    while (low < high) {
      const middle = (low + high) >>> 1
      if (view.getUint16(offset + 14 + middle * 2) < code) low = middle + 1
      else high = middle
    }
    const start = view.getUint16(offset + 16 + count * 2 + low * 2)
    const end = view.getUint16(offset + 14 + low * 2)
    if (code < start || code > end) return false
    const delta = view.getInt16(offset + 16 + count * 4 + low * 2)
    const rangeAddress = offset + 16 + count * 6 + low * 2
    const range = view.getUint16(rangeAddress)
    if (!range) return ((code + delta) & 0xffff) !== 0
    const glyph = view.getUint16(rangeAddress + range + (code - start) * 2)
    return glyph !== 0 && ((glyph + delta) & 0xffff) !== 0
  }

  const checked = new Set<number>()
  return (text: string) => {
    for (const character of text) {
      const code = character.codePointAt(0)!
      if (checked.has(code)) continue
      if (!subtables.some(table => hasGlyph(code, table))) {
        throw new Error('模板中的部分文字无法用标准打印字体显示')
      }
      checked.add(code)
    }
  }
}

export async function loadPrintDesignFont(tenantCode: string, signal: AbortSignal) {
  const bytes = await readPrintDesignFont(tenantCode, signal)
  if (bytes.byteLength !== FONT_SIZE || !globalThis.crypto?.subtle) {
    throw new Error('无法验证标准打印字体')
  }
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', bytes))
  const hex = Array.from(digest, byte => byte.toString(16).padStart(2, '0')).join('')
  if (hex !== FONT_SHA256) throw new Error('标准打印字体与当前版本不一致')

  const requireGlyphs = unicodeCoverage(bytes)
  const canvas = document.createElement('canvas')
  const context = canvas.getContext('2d')
  if (!context) throw new Error('当前浏览器无法测量打印文字')
  const face = await new FontFace(printDesignFontFamily, bytes, { style: 'normal', weight: '400 700' }).load()
  if (signal.aborted) throw new DOMException('Canceled', 'AbortError')
  document.fonts.add(face)

  const measure: PrintMeasure = (text, style) => {
    requireGlyphs(text)
    context.font = `${style.fontWeight} ${style.fontSizePt * 96 / 72}px "${printDesignFontFamily}"`
    return context.measureText(text).width / PX_PER_MM
  }
  return { measure, release: () => document.fonts.delete(face) }
}
