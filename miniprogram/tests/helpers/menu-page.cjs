/**
 * 点单页测试夹具：在 Node 里加载 pages/menu/index.js，替换 wx / api / 配置。
 *
 * 只做三件事：记录弹窗与请求、支持 setData 的 'a.b' / 'a[0].b' 路径、
 * 让测试能手动触发 showModal / chooseLocation 的回调。
 */
const fs = require('node:fs')
const vm = require('node:vm')
const path = require('node:path')

const PAGES = path.join(__dirname, '..', '..', 'pages')

/** setData 只支持路径赋值，这里按 'goods[0].picUrl' 这类键写入对象。 */
function assignPath(target, key, value) {
  const parts = String(key).replace(/\[(\d+)\]/g, '.$1').split('.').filter(Boolean)
  let node = target
  for (let i = 0; i < parts.length - 1; i++) {
    if (node[parts[i]] == null) node[parts[i]] = {}
    node = node[parts[i]]
  }
  node[parts[parts.length - 1]] = value
}

function createWx() {
  const storage = new Map()
  const log = {
    toast: [], modal: [], loading: [], preview: [], navigate: [],
    location: [], switchTab: [], actionSheet: [], choose: []
  }
  const wx = {
    getStorageSync: (key) => storage.get(key),
    setStorageSync: (key, value) => storage.set(key, value),
    removeStorageSync: (key) => storage.delete(key),
    showToast: (options) => log.toast.push(options),
    showModal: (options) => log.modal.push(options),
    showLoading: (options) => log.loading.push(options),
    hideLoading: () => {},
    previewImage: (options) => log.preview.push(options),
    navigateTo: (options) => log.navigate.push(options),
    redirectTo: (options) => log.navigate.push(options),
    switchTab: (options) => log.switchTab.push(options),
    openLocation: (options) => log.location.push(options),
    chooseLocation: (options) => log.choose.push(options),
    showActionSheet: (options) => log.actionSheet.push(options)
  }
  return { wx, storage, log }
}

function createApi(handler) {
  const requests = []
  const request = (method, requestPath, data) => {
    requests.push({ method, path: requestPath, data })
    return Promise.resolve(handler ? handler(method, requestPath, data) : { errno: 0, data: {} })
  }
  return {
    requests,
    api: {
      baseUrl: () => 'http://127.0.0.1:18080',
      ensureLogin: () => Promise.resolve('token'),
      get: (requestPath, data) => request('GET', requestPath, data),
      post: (requestPath, data) => request('POST', requestPath, data)
    }
  }
}

function createMenu(options, route = 'menu') {
  const opts = options || {}
  const { wx, storage, log } = createWx()
  const { api, requests } = createApi(opts.api)
  let page
  vm.runInNewContext(fs.readFileSync(path.join(PAGES, route, 'index.js'), 'utf8'), {
    require: (name) => {
      if (name.indexOf('jxc-media') >= 0) {
        return { localizePreviewMedia: opts.localize || ((value) => Promise.resolve(value)) }
      }
      if (name.indexOf('jxc-api') >= 0) return api
      if (name.includes('jxc-stores')) {
        const stores = require('../../utils/jxc-stores')
        return opts.shop ? { ...stores, getStore: () => ({ code: stores.DEFAULT_STORE, delivery: true, ...opts.shop }) } : stores
      }
      if (name.indexOf('jxc-cart-options') >= 0) return require('../../utils/jxc-cart-options')
      return { shop: opts.shop || { name: '津乡厨熟食·熏肉铺子', address: '宝坻区政远路菜市场' } }
    },
    Page: (value) => { page = value },
    wx,
    console
  })
  page.setData = (patch) => {
    Object.keys(patch || {}).forEach((key) => assignPath(page.data, key, patch[key]))
  }
  return { page, wx, storage, log, api, requests }
}

const settle = () => new Promise(setImmediate)

module.exports = { createMenu, assignPath, settle }
