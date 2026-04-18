import request from '@/utils/request'
import type { ProgramItem } from '@/types/api'

/** 推荐节目列表 */
export function getProgramRecommendList(params: {
  areaId?: number | string | null
  parentProgramCategoryId?: number | string | null
  programId?: number | string | null
}) {
  return request<ProgramItem[]>({
    url: '/ticketflow/program/program/recommend/list',
    method: 'post',
    data: params
  })
}
