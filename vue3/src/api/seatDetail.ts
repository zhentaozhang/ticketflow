import request from '@/utils/request'
import type { SeatMapVo } from '@/types/api'

/** 节目座位图 */
export function getSeatList(data: { programId: string | number }) {
  return request<SeatMapVo>({
    url: '/ticketflow/program/seat/relate/info',
    method: 'post',
    data: data
  })
}
