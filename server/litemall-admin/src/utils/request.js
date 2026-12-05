import axios from 'axios'
import { ElMessage } from 'element-plus'
import { getToken, removeToken } from '@/utils/auth'

/**
 * 后端统一响应是 { errno, errmsg, data }。
 * 这里把 errno 收口：成功直接给 data，失败抛 Error(errmsg)，501 视为登录失效。
 */
const service = axios.create({
  baseURL: '/admin',
  timeout: 15000
})

service.interceptors.request.use((config) => {
  const token = getToken()
  if (token) {
    config.headers['X-Litemall-Admin-Token'] = token
  }
  return config
})

let redirecting = false

service.interceptors.response.use(
  (response) => {
    const body = response.data
    if (!body || typeof body.errno === 'undefined') {
      return Promise.reject(Object.assign(new Error('后端返回格式异常'), { systemError: true }))
    }
    if (body.errno === 0) {
      return body.data
    }
    if (body.errno === 501) {
      removeToken()
      if (!redirecting && !location.hash.includes('/login')) {
        redirecting = true
        ElMessage.error('登录已失效，请重新登录')
        setTimeout(() => {
          location.hash = '#/login'
          redirecting = false
        }, 600)
      }
      return Promise.reject(new Error('登录已失效'))
    }
    if (body.errno === 506) {
      ElMessage.error('当前账号没有该操作权限')
      return Promise.reject(new Error(body.errmsg || '没有权限'))
    }
    const code = Number(body.errno)
    const message = code === 502 ? '后端处理失败（业务码 502）' : body.errmsg || '请求失败'
    return Promise.reject(Object.assign(new Error(message), { code, systemError: code >= 500 && code < 506 }))
  },
  (error) => {
    const status = error.response?.status
    const message = status === 404 ? '当前后端未提供此接口（HTTP 404）'
      : status ? '后端请求失败（HTTP ' + status + '）'
      : error.code === 'ECONNABORTED' ? '后端响应超时' : '连不上后端服务'
    return Promise.reject(Object.assign(new Error(message), { status, systemError: true }))
  }
)

export default service
