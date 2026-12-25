import request from '@/utils/request'

export interface SeatBitmapVo {
  programId: number | string
  ticketCategoryId: number | string
  totalSeats: number
  version?: string
  topology: string
  availBitmap: string
  soldBitmap: string
}

/**
 * 轻量座位位图快照：返回 Base64 位图与拓扑描述符，供座位图按位渲染。
 */
export function getSeatBitmap(
  programId: string | number,
  ticketCategoryId: string | number,
  ifNoneMatch?: string,
) {
  return request<SeatBitmapVo>({
    url: '/ticketflow/program/seat/bitmap',
    method: 'get',
    params: { programId, ticketCategoryId },
    headers: ifNoneMatch ? { 'If-None-Match': ifNoneMatch } : undefined,
  })
}

/**
 * 解析位图：Big-Endian 位序，bitOffset 0 位于第 0 字节最高位。
 */
export function decodeBitmap(base64: string, totalSeats: number): boolean[] {
  const binary = atob(base64 || '')
  const result: boolean[] = new Array(totalSeats).fill(false)
  for (let i = 0; i < totalSeats; i++) {
    const byteIndex = i >> 3
    if (byteIndex >= binary.length) break
    const byte = binary.charCodeAt(byteIndex)
    result[i] = ((byte >> (7 - (i & 7))) & 1) === 1
  }
  return result
}

export interface BitmapSeatCell {
  index: number
  available: boolean
  sold: boolean
}

/**
 * 按拓扑连续段展开为座位网格行（一段一排/一段过道区间）。
 */
export function buildSeatGrid(vo: SeatBitmapVo): BitmapSeatCell[][] {
  const avail = decodeBitmap(vo.availBitmap, vo.totalSeats)
  const sold = decodeBitmap(vo.soldBitmap, vo.totalSeats)
  const segments = (vo.topology || '').split('|')[1] || ''
  const rows: BitmapSeatCell[][] = []
  segments
    .split(',')
    .filter(Boolean)
    .forEach((seg) => {
      const [startStr, lenStr] = seg.split(':')
      const start = Number(startStr)
      const len = Number(lenStr)
      if (!Number.isFinite(start) || !Number.isFinite(len)) return
      const row: BitmapSeatCell[] = []
      for (let i = 0; i < len; i++) {
        const index = start + i
        row.push({ index, available: !!avail[index], sold: !!sold[index] })
      }
      rows.push(row)
    })
  return rows
}
