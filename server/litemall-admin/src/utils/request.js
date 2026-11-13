import axios from 'axios'
import { ElMessage } from 'element-plus'
import { getToken, removeToken } from '@/utils/auth'

/**
 * 后端统一响应是 { errno, errmsg, data }。
 * 这里把 errno 收口：成功直接给 data，失败抛 Error(errmsg)，501 视为登录失效。
 */
const service = axios.create({
  baseURL: '/admin',
  timeout: 15000,
  withCredentials: true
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
      return Promise.reject(Object.assign(new Error('返回格式异常'), { systemError: true }))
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
    const message = body.errmsg || '请求失败'
    return Promise.reject(Object.assign(new Error(message), { systemError: Number(body.errno) >= 500 && Number(body.errno) < 506 }))
  },
  (error) => {
    const message = error.response && error.response.status === 404
      ? '接口不存在（404）'
      : '连不上后端服务'
    return Promise.reject(Object.assign(new Error(message), { systemError: true }))
  }
)

export default service
