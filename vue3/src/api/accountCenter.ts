import request from '@/utils/request'
import type { TicketUserVo } from '@/types/api'

/** 观演人列表（下单页与常用观演人页共用） */
export function selectTicketUserListApi(params: { userId: string | number }) {
  return request<TicketUserVo[]>({
    url: '/ticketflow/user/ticket/user/list',
    method: 'post',
    data: params
  })
}

/** 删除观演人 */
export function delTicketUserApi(params: { id: string | number }) {
  return request<unknown>({
    url: '/ticketflow/user/ticket/user/delete',
    method: 'post',
    data: params
  })
}
