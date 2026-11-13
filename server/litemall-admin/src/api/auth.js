import request from '@/utils/request'

export function login(username, password) {
  return request({ url: '/auth/login', method: 'post', data: { username, password } })
}

export function logout() {
  return request({ url: '/auth/logout', method: 'post' })
}

export function getInfo() {
  return request({ url: '/auth/info', method: 'get' })
}
