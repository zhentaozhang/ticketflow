import request from '@/utils/request'
import type { PageResult, ProgramCategoryItem, ProgramItem } from '@/types/api'

/** 获取子类（按父分类 id） */
export function getChildrenType(params: { parentProgramCategoryId: number | string }) {
  return request<ProgramCategoryItem[]>({
    url: '/ticketflow/program/program/category/selectByParentProgramCategoryId',
    method: 'post',
    data: params
  })
}

/** 全部分类页的节目分页 */
export function getProgramPageType(params: {
  areaId?: number | string | null
  parentProgramCategoryId?: number | string | null
  programCategoryId?: number | string | null
  startDateTime?: string
  endDateTime?: string
  timeType?: number | string
  type?: number | string
  pageNumber: number
  pageSize: number
}) {
  return request<PageResult<ProgramItem>>({
    url: '/ticketflow/program/program/page',
    method: 'post',
    data: params
  })
}

/** 搜索（头部搜索框 → AllType 页） */
export function getProgramSearch(params: {
  content: string
  areaId?: number | string | null
  parentProgramCategoryId?: number | string | null
  programCategoryId?: number | string | null
  startDateTime?: string
  endDateTime?: string
  timeType?: number | string
  type?: number | string
  pageNumber: number
  pageSize: number
}) {
  return request<PageResult<ProgramItem>>({
    url: '/ticketflow/program/program/search',
    method: 'post',
    data: params
  })
}
