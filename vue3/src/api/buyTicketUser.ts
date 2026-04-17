import request from '@/utils/request'
import type { TicketUserVo } from '@/types/api'

/**
 * 新增观演人
 *
 * 列表与删除接口在 accountCenter.ts（selectTicketUserListApi / delTicketUserApi），
 * 这里只保留新增：同一个 url 不要在两处维护。
 */
export function saveTicketUser(data: Partial<TicketUserVo>) {
  return request<unknown>({
    url: '/ticketflow/user/ticket/user/add',
    method: 'post',
    data: data
  })
}
