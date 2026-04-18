import request from '@/utils/request'
import type { UserInfoVo } from '@/types/api'

/**
 * 更新个人信息
 *
 * 函数名原为 getPersonInfo，实际打的是 /user/update（POST 更新），
 * 名字与语义相反，调用方每次都要去翻 url 才知道在做什么，故更名。
 */
export function updatePersonInfo(data: Partial<UserInfoVo>) {
  return request<unknown>({
    url: '/ticketflow/user/user/update',
    method: 'post',
    data: data
  })
}

/** 按 userId 查询个人信息（accountSettings 用它判断邮箱/实名状态） */
export function getPersonInfoId(data: { id: string | number }) {
  return request<UserInfoVo>({
    url: '/ticketflow/user/user/get/id',
    method: 'post',
    data: data
  })
}
