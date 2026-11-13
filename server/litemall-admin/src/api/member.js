import request from '@/utils/request'

export function listMembers(params) {
  return request({ url: '/member/list', method: 'get', params })
}

export function memberDetail(userId) {
  return request({ url: '/member/detail', method: 'get', params: { userId } })
}

export function activateMember(data) {
  return request({ url: '/member/activate', method: 'post', data })
}

export function disableMember(data) {
  return request({ url: '/member/disable', method: 'post', data })
}

export function restoreMember(data) {
  return request({ url: '/member/restore', method: 'post', data })
}

export function updateMember(data) {
  return request({ url: '/member/update', method: 'post', data })
}
