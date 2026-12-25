import request from '@/utils/request'

export interface WaitingRoomVo {
  programId: number | string
  seq: number
  cursor: number
  admitted: boolean
  aheadCount: number
  estimatedSeconds: number
  admissionPass?: string
}

const PASS_STORAGE_KEY = 'ticketflow:admissionPass'

export function enterWaitingRoom(programId: string | number) {
  return request<WaitingRoomVo>({
    url: '/ticketflow/program/program/waiting-room/enter',
    method: 'post',
    data: { programId },
  })
}

export function pollWaitingRoom(programId: string | number) {
  return request<WaitingRoomVo>({
    url: '/ticketflow/program/program/waiting-room/poll',
    method: 'get',
    params: { programId },
  })
}

export function saveAdmissionPass(pass: string): void {
  sessionStorage.setItem(PASS_STORAGE_KEY, pass)
}

export function getAdmissionPass(): string | null {
  return sessionStorage.getItem(PASS_STORAGE_KEY)
}

export function clearAdmissionPass(): void {
  sessionStorage.removeItem(PASS_STORAGE_KEY)
}
