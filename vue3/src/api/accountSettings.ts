import request from '@/utils/request'

/** 修改密码（成功后需重新登录） */
export function getEditPsdApi(data: { oldPassword: string; password: string }) {
  return request<unknown>({
    url: '/ticketflow/user/user/update/password',
    method: 'post',
    data: data
  })
}

/** 修改邮箱（成功后需重新登录） */
export function getEditEmailApi(data: { email: string }) {
  return request<unknown>({
    url: '/ticketflow/user/user/update/email',
    method: 'post',
    data: data
  })
}

/** 更换手机号（成功后需重新登录） */
export function getEditMobileApi(data: { mobile: string }) {
  return request<unknown>({
    url: '/ticketflow/user/user/update/mobile',
    method: 'post',
    data: data
  })
}

/** 实名认证 */
export function getAuthenticationApi(data: {
  id: string | number
  relName: string
  idNumber: string
}) {
  return request<unknown>({
    url: '/ticketflow/user/user/authentication',
    method: 'post',
    data: data
  })
}
