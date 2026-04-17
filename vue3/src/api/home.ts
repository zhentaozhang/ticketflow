import request from '@/utils/request'
import type { PageResult, ProgramCategoryItem, ProgramHomeCategory } from '@/types/api'

/**
 * 通过类型查询节目类型
 * @param data.type 1 = 一级分类
 */
export function getcategoryType(data: { type: number | string }) {
  return request<ProgramCategoryItem[]>({
    url: '/ticketflow/program/program/category/selectByType',
    method: 'post',
    data: data
  })
}

/**
 * 首页按分类分组的节目列表
 *
 * 返回数组：每个元素是一个分类 + 该分类下的节目。
 * 原返回值被首页当成 `programList` 直接遍历，不做分页。
 */
export function getMainCategory(data: {
  areaId?: number | string | null
  parentProgramCategoryIds?: Array<number | string>
}) {
  return request<ProgramHomeCategory[]>({
    url: '/ticketflow/program/program/home/list',
    method: 'post',
    data: data
  })
}

export type { PageResult }
