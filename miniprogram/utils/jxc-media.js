const CONFIG = require('../config.js')
const { ensureCloudInitialized } = require('./jxc-cloud')

/** Local storage URLs must follow the API host used by the phone preview.
 * Keep production/CDN URLs and packaged image paths unchanged.
 */
function normalizeMedia(value, apiBase) {
  const match = String(apiBase || '').match(/^https?:\/\/[^/]+/i)
  if (!match) return value
  const origin = match[0]
  const localStorage = /https?:\/\/(?:localhost|127\.\d+\.\d+\.\d+|192\.168\.\d+\.\d+|10\.\d+\.\d+\.\d+|172\.(?:1[6-9]|2\d|3[01])\.\d+\.\d+)(?::\d+)?(\/wx\/storage\/fetch\/[^\s"'<>]+)/gi
  if (typeof value === 'string') return value.replace(localStorage, (_, path) => origin + path)
  if (Array.isArray(value)) return value.map(item => normalizeMedia(item, apiBase))
  if (value && typeof value === 'object') {
    const result = {}
    Object.keys(value).forEach(key => { result[key] = normalizeMedia(value[key], apiBase) })
    return result
  }
  return value
}
// Cache images when the native image loader cannot reach shop storage.
const pendingImages = new Map()
let active = 0
const queue = []
function runNext() {
  while (active < 4 && queue.length) {
    active++
    const job = queue.shift()
    job().finally(() => { active--; runNext() })
  }
}
function cacheImage(url, cloud, origin) {
  if (pendingImages.has(url)) return pendingImages.get(url)
  const promise = new Promise(resolve => {
    queue.push(() => new Promise(done => {
      const callbacks = {
        success(res) {
          const type = String((res.header || res.headers || {})['Content-Type'] || (res.header || res.headers || {})['content-type'] || '')
          if (res.statusCode !== 200 || !type.startsWith('image/') || !(res.data instanceof ArrayBuffer) || res.data.byteLength > 5 * 1024 * 1024) {
            finish(url); return
          }
          // Keep the server's randomized filename; no user data or tokens in paths.
          const key = url.split('/').pop().split('?')[0].replace(/[^a-zA-Z0-9._-]/g, '_')
          const filePath = wx.env.USER_DATA_PATH + '/jxc-preview-' + key
          wx.getFileSystemManager().writeFile({ filePath, data: res.data,
            success() { finish(filePath) },
            fail(error) { console.warn('[jxc-media] image cache failed', error.errMsg); finish(url) }
          })
        },
        fail(error) { console.warn('[jxc-media] image request failed', error.errMsg); finish(url) }
      }
      if (cloud) {
        try {
          ensureCloudInitialized()
          wx.cloud.callContainer({
            config: { env: cloud.env }, path: url.slice(origin.length), method: 'GET',
            header: { 'X-WX-SERVICE': cloud.service }, responseType: 'arraybuffer', ...callbacks
          })
          return
        } catch (error) {
          console.warn('[jxc-media] 云托管取图启动失败，回落 HTTPS：', error.errMsg || error.message)
        }
      }
      wx.request({ url, responseType: 'arraybuffer', timeout: 10000, ...callbacks })
      function finish(value) {
        if (value === url) pendingImages.delete(url)
        resolve(value); done()
      }
    }))
    runNext()
  })
  pendingImages.set(url, promise)
  return promise
}
async function localizePreviewMedia(value, apiBase) {
  const origin = String(apiBase || '').replace(/\/+$/, '')
  // 只有局域网地址才需要中转取图：<image> 不该直连 192.168/10.x/127.0.0.1 这类内网。
  const needsLocalFetch = /^http:\/\/(?:192\.168\.|10\.|127\.|localhost[:/]|172\.(?:1[6-9]|2\d|3[01])\.)/.test(origin)
  if (typeof wx === 'undefined' || !wx.env || !wx.env.USER_DATA_PATH || !wx.getFileSystemManager) return value
  const cloud = origin === CONFIG.apiBaseUrl && CONFIG.cloud && CONFIG.cloud.enabled &&
    wx.cloud && wx.cloud.callContainer ? CONFIG.cloud : null
  if (!needsLocalFetch && !cloud) return value
  const imagePattern = /https?:\/\/[^\s"'<>]+\/wx\/storage\/fetch\/[^\s"'<>]+/g
  const urls = new Set()
  function collect(item) {
    if (typeof item === 'string') {
      ;(item.match(imagePattern) || []).forEach(url => { if (url.startsWith(origin + '/wx/storage/fetch/')) urls.add(url) })
    } else if (Array.isArray(item)) item.forEach(collect)
    else if (item && typeof item === 'object') Object.keys(item).forEach(key => collect(item[key]))
  }
  collect(value)
  const replacements = new Map(await Promise.all(Array.from(urls).map(async url => [url, await cacheImage(url, cloud, origin)])))
  function replace(item) {
    if (typeof item === 'string') return item.replace(imagePattern, url => replacements.get(url) || url)
    if (Array.isArray(item)) return item.map(replace)
    if (item && typeof item === 'object') {
      const result = {}; Object.keys(item).forEach(key => { result[key] = replace(item[key]) }); return result
    }
    return item
  }
  return replace(value)
}
module.exports = { normalizeMedia, localizePreviewMedia }

