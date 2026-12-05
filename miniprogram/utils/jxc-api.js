const CONFIG = require('../config.js')
const { normalizeMedia } = require('./jxc-media')
const { ensureCloudInitialized } = require('./jxc-cloud')

/**
 * 津乡厨后端请求封装。
 *
 * 职责：拼基址、带登录 token、把 errno 统一交给页面判断。
 * 不引入 apifm 之类的第三方 SDK，避免再依赖 API 工厂协议。
 */

/** 并发登录只发一次请求：页面同时触发多个接口时不应该连开五次 wx.login。 */
let loginPromise = null
let lastPosition
let positionRequest

function recentPosition() {
  return lastPosition && Date.now() - lastPosition.receivedAt < 5 * 60 * 1000
    ? lastPosition.position
    : null
}

function currentPosition() {
  const cached = recentPosition()
  if (cached) return Promise.resolve(cached)
  if (positionRequest) return positionRequest
  if (typeof wx.getLocation !== 'function') return Promise.resolve(null)
  positionRequest = new Promise(resolve => {
    wx.getLocation({
      type: 'gcj02',
      success: ({ latitude, longitude }) => {
        const position = { latitude, longitude }
        lastPosition = { position, receivedAt: Date.now() }
        resolve(position)
      },
      fail: () => resolve(null)
    })
  }).catch(() => null).finally(() => {
    positionRequest = null
  })
  return positionRequest
}

function baseUrl() {
  return String(CONFIG.apiBaseUrl || '').replace(/\/+$/, '')
}

function token() {
  return wx.getStorageSync('token') || ''
}

/** 云托管内部链路开关（config.cloud.enabled） */
function useContainer() {
  return !!(CONFIG.cloud && CONFIG.cloud.enabled && wx.cloud && wx.cloud.callContainer)
}

/** 统一处理响应体：能解析出 errno 就交给调用方，否则视为格式异常。 */
function settle(resolve, data) {
  const body = data
  if (body && typeof body === 'object' && typeof body.errno !== 'undefined') {
    resolve(normalizeMedia(body, baseUrl()))
    return
  }
  resolve({ errno: -1, errmsg: '返回格式异常' })
}

/**
 * 云托管内部链路：path 直接给后端路径，不带域名，也不受「request 合法域名」白名单限制。
 * 服务名必须与云托管服务一致，否则网关不知道转发给哪个服务。
 */
function viaContainer(path, opts, header) {
  return new Promise((resolve, reject) => {
    // 首页不需要请求。首次访问后端时初始化，并始终早于 callContainer。
    ensureCloudInitialized()
    wx.cloud.callContainer({
      config: { env: CONFIG.cloud.env },
      path,
      method: opts.method || 'GET',
      data: opts.data || {},
      header: Object.assign({ 'X-WX-SERVICE': CONFIG.cloud.service }, header),
      success(res) {
        settle(resolve, res.data)
      },
      fail(err) {
        reject(err)
      }
    })
  })
}

/** HTTPS 公网链路：需要域名在「request 合法域名」内，或开发版关闭 urlCheck。 */
function viaHttp(path, opts, header) {
  return new Promise((resolve, reject) => {
    wx.request({
      url: baseUrl() + path,
      method: opts.method || 'GET',
      data: opts.data || {},
      header,
      timeout: 10000,
      success(res) {
        settle(resolve, res.data)
      },
      fail(err) {
        reject(err)
      }
    })
  })
}

/** 原生请求，不带任何自动登录，登录接口自身要用它，否则会绕回自己。 */
function raw(path, options) {
  const opts = options || {}
  const header = Object.assign({
    'content-type': 'application/json'
  }, opts.header || {})
  const current = token()
  if (current) {
    header['X-Litemall-Token'] = current
  }
  if (!useContainer()) {
    return viaHttp(path, opts, header)
  }
  // 云托管优先；链路不可用（未 init、服务未开 MINIAPP 调用、基础库过低等）时回落 HTTPS，
  // 保证开发版/体验版不会因为内部链路问题整体打不开。config.cloud.fallbackToHttp=false 可关闭回落。
  return Promise.resolve().then(() => viaContainer(path, opts, header)).catch((err) => {
    if (CONFIG.cloud && CONFIG.cloud.fallbackToHttp === false) {
      throw err
    }
    console.warn('[jxc-api] 云托管链路失败，回落 HTTPS：', (err && err.errMsg) || err)
    return viaHttp(path, opts, header)
  })
}

/**
 * 微信登录换 token。
 *
 * 后端 `/wx/auth/login_by_weixin` 需要 code + userInfo；userInfo 现在可由后端兜底，
 * 但为了兼容上游契约仍然带一份占位资料。本地调试时后端有固定 openid 的兜底开关，
 * 生产则必须配置真实 AppSecret，否则这里会失败——失败就是失败，不在前端伪造 token。
 */
function login(force) {
  if (!force && token()) {
    return Promise.resolve(token())
  }
  if (loginPromise) {
    return loginPromise
  }
  loginPromise = new Promise((resolve, reject) => {
    wx.login({
      success(res) {
        if (!res.code) {
          reject(new Error('微信未返回登录 code'))
          return
        }
        raw('/wx/auth/login_by_weixin', {
          method: 'POST',
          data: {
            code: res.code,
            userInfo: {
              nickName: '微信用户',
              avatarUrl: '',
              gender: 0,
              language: 'zh_CN',
              city: '',
              province: '',
              country: ''
            }
          }
        }).then((body) => {
          const data = (body && body.data) || {}
          if (body && body.errno === 0 && data.token) {
            wx.setStorageSync('token', data.token)
            if (data.userInfo) {
              wx.setStorageSync('userInfo', data.userInfo)
            }
            resolve(data.token)
          } else {
            reject(new Error((body && body.errmsg) || '登录失败'))
          }
        }).catch(reject)
      },
      fail(err) {
        reject(err)
      }
    })
  })
  // 无论成功失败都要释放，否则一次网络抖动会让后续所有登录都卡在旧 Promise 上
  const release = () => { loginPromise = null }
  loginPromise.then(release, release)
  return loginPromise
}

/**
 * 业务请求：遇到 501（未登录）自动登录并重试一次。
 *
 * 只重试一次，避免"登录成功但接口仍报未登录"时打出无限循环；
 * 重试后仍 501 就原样返回，由页面决定提示什么。
 */
function request(path, options) {
  const opts = options || {}
  return raw(path, opts).then((body) => {
    if (body.errno !== 501 || opts.noRelogin) {
      return body
    }
    return login(true).then(() => raw(path, opts))
  })
}

module.exports = {
  baseUrl,
  ensureLogin: () => login(false),
  relogin: () => login(true),
  logout: () => {
    lastPosition = null
    wx.removeStorageSync('token')
  },
  recentPosition,
  currentPosition,
  isLoggedIn: () => !!token(),
  get: (path, data, extra) => request(path, Object.assign({ method: 'GET', data }, extra || {})),
  post: (path, data, extra) => request(path, Object.assign({ method: 'POST', data }, extra || {}))
}
