import request from '@/utils/request'
import type { AreaItem } from '@/types/api'

/** 当前城市（按 IP 定位） */
export function getCurrentCity() {
  return request<AreaItem>({
    url: '/ticketflow/basedata/area/current',
    method: 'post'
  })
}

/** 热门城市 */
export function getHotCity() {
  return request<AreaItem[]>({
    url: '/ticketflow/basedata/area/hot',
    method: 'post'
  })
}

/** 其余城市（按拼音分组，前端自行聚合） */
export function getOtherCity() {
  return request<AreaItem[]>({
    url: '/ticketflow/basedata/area/selectCityData',
    method: 'post'
  })
}
