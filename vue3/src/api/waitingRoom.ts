import request from '@/utils/request'

export { saveAdmissionPass, getAdmissionPass, clearAdmissionPass } from '@/utils/admissionPass'

export interface WaitingRoomVo {
  programId: number | string
  seq: number
  cursor: number
  admitted: boolean
  aheadCount: number
  estimatedSeconds: number
  admissionPass?: string
}

/** 进入排队室取号：低负载或未开启排队室时直接返回 admitted=true 与通行证。 */
export function enterWaitingRoom(programId: string | number) {
  return request<WaitingRoomVo>({
    url: '/ticketflow/program/program/waiting-room/enter',
    method: 'post',
    data: { programId },
  })
}

/** 轮询排队进度：已放行时返回 admissionPass。 */
export function pollWaitingRoom(programId: string | number) {
  return request<WaitingRoomVo>({
    url: '/ticketflow/program/program/waiting-room/poll',
    method: 'get',
    params: { programId },
  })
}
