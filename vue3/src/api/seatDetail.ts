import request from '@/utils/request'
import type { SeatMapVo } from '@/types/api'

/**
 * 节目座位图
 *
 * 三个可选参数对应后端的三层优化：
 * - rowCodes：只拉可视区域的排，把「整场 HVALS」降成「可视排 HVALS」
 * - seatVersion：上次拿到的版本号，服务端版本没变时返回 notModified=true（不带座位体）
 */
export function getSeatList(data: {
  programId: string | number
  rowCodes?: number[]
  seatVersion?: string
}) {
  return request<SeatMapVo>({
    url: '/ticketflow/program/seat/relate/info',
    method: 'post',
    data: data
  })
}
