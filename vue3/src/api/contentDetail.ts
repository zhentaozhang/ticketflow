import request from '@/utils/request'
import type { ProgramDetailVo } from '@/types/api'

/** 节目详情 */
export function getProgramDetails(data: { id: number | string }) {
  return request<ProgramDetailVo>({
    url: '/ticketflow/program/program/detail',
    method: 'post',
    data: data
  })
}
