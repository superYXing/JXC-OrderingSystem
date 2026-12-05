const { syncTheme } = require('../../utils/jxc-theme')
const api = require('../../utils/jxc-api')
const { localizePreviewMedia } = require('../../utils/jxc-media')
const { CHILI_GOODS_SN, CHILI_LIMIT, confirmAdd, selectCartLine } = require('../../utils/jxc-cart-options')
const PLACEHOLDER = '/images/goods-placeholder.png'

function money(value) {
  const num = Number(value)
  return isFinite(num) ? num.toFixed(2) : '0.00'
}

/** specifications 字段是 JSON 数组字符串（如 ["500g"]），解析失败就当作空。 */
function specLabel(product) {
  const raw = product.specifications
  if (!raw) return '默认规格'
  if (Array.isArray(raw)) return raw.length ? raw.join(' / ') : '默认规格'
  try {
    const arr = JSON.parse(raw)
    if (Array.isArray(arr) && arr.length) return arr.join(' / ')
  } catch (e) {
    // 保持安静：解析失败走下面的兜底
  }
  return String(raw)
}

function detailBlocksOf(html) {
  const blocks = []
  const images = /<p\b[^>]*>\s*(<img\b[^>]*>)\s*<\/p\s*>|(<img\b[^>]*>)/gi
  let start = 0
  let match
  while ((match = images.exec(html))) {
    const src = (match[1] || match[2]).match(/\ssrc\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s>]+))/i)
    if (!src) continue
    const text = html.slice(start, match.index)
    if (text.trim()) blocks.push({ html: text })
    blocks.push({ src: (src[1] || src[2] || src[3]).replace(/&amp;/g, '&') })
    start = images.lastIndex
  }
  if (html.slice(start).trim()) blocks.push({ html: html.slice(start) })
  return blocks
}

function galleryOf(info, products) {
  const list = []
  const push = (url) => {
    const value = String(url || '').trim()
    if (value && list.indexOf(value) === -1) list.push(value)
  }
  const gallery = Array.isArray(info.gallery) ? info.gallery : String(info.gallery || '').split(',')
  push(info.picUrl)
  gallery.forEach(push)
  if (!list.length && products.length) push(products[0].url)
  return list
}

Page({
  data: {
    fuwang: false,
    goodsId: 0,
    loading: true,
    error: '',
    name: '',
    brief: '',
    gallery: [],
    galleryIndex: 0,
    products: [],
    productIndex: 0,
    current: null,
    memberPrice: '0.00',
    listPrice: '0.00',
    memberApplied: false,
    stock: 0,
    qty: 0,
    draftQuantity: 1,
    draftCut: '',
    cartCount: 0,
    detailBlocks: [],
    skuCartLines: [],
    chili: false,
    busy: false
  },

  onLoad(query) {
    const goodsId = Number(query.id || query.goodsId || 0)
    if (!goodsId) {
      this.setData({ loading: false, error: '缺少商品编号' })
      return
    }
    // 加载失败的图片地址：不进预览列表，渲染仍走占位图
    this.badGallery = {}
    this.setData({ goodsId })
  },

  onReady() {
    if (this.data.goodsId) wx.nextTick(() => this.load())
  },

  onShow() {
    syncTheme(this, wx, { native: true, lightNavigation: true, classic: '#FFFFFF' })
    if (this.hasShown && this.data.goodsId) this.refreshCart()
    this.hasShown = true
  },

  load() {
    this.setData({ loading: true, error: '' })
    Promise.all([
      api.get('/wx/goods/detail', { id: this.data.goodsId }),
      api.ensureLogin().then(() => api.get('/wx/cart/index', {}, { noRelogin: true })).catch(() => null)
    ])
      .then((results) => {
        const detailRes = results[0]
        const cartRes = results[1]
        if (!detailRes || detailRes.errno !== 0) {
          this.setData({ loading: false, error: (detailRes && detailRes.errmsg) || '商品加载失败' })
          return
        }
        const data = detailRes.data || {}
        const info = data.info || {}
        const products = data.productList || []
        if (!products.length) {
          this.setData({ loading: false, error: '该商品暂无可售规格' })
          return
        }
        const gallery = galleryOf(info, products)
        const next = {
          loading: false,
          name: info.name || '',
          chili: info.goodsSn === CHILI_GOODS_SN,
          cutEnabled: info.cutEnabled === true,
          brief: info.brief || '',
          gallery: gallery.length ? gallery : [PLACEHOLDER],
          galleryIndex: 0,
          detailBlocks: detailBlocksOf(info.detail || ''),
          products: products.map((p, i) => ({
            id: p.id,
            label: specLabel(p),
            price: money(p.price),
            memberPrice: money(p.memberPrice !== undefined ? p.memberPrice : p.price),
            listPrice: money(p.listPrice !== undefined ? p.listPrice : p.price),
            memberApplied: !!p.memberApplied,
            stock: Number(p.number || 0),
            index: i
          }))
        }
        const cartLines = (cartRes && cartRes.errno === 0 && cartRes.data && cartRes.data.cartList) || []
        next.cartCount = cartLines.reduce((sum, line) => sum + Number(line.number || 0), 0)
        this.setData(next)
        this.selectProduct(this.data.productIndex, cartLines)
      })
      .catch(() => {
        this.setData({ loading: false, error: '连不上后端，请确认服务已启动' })
      })
  },

  /** 选中规格后刷新价格、库存与当前购物车数量。 */
  selectProduct(index, cartLines) {
    const product = this.data.products[index]
    if (!product) return
    const apply = (lines) => {
      const skuCartLines = (lines || []).filter((item) => item.productId === product.id)
      this.setData({
        productIndex: index,
        current: product,
        memberPrice: product.memberPrice,
        listPrice: product.listPrice,
        memberApplied: product.memberApplied,
        stock: product.stock,
        qty: skuCartLines.reduce((sum, line) => sum + Number(line.number), 0),
        skuCartLines
      })
    }
    if (cartLines) {
      apply(cartLines)
      return
    }
    api.get('/wx/cart/index', {}, { noRelogin: true })
      .then((res) => apply((res && res.data && res.data.cartList) || []))
      .catch(() => apply([]))
  },

  onSpecChange(e) {
    this.selectProduct(Number(e.detail.value))
  },

  onSwiper(e) {
    this.setData({ galleryIndex: e.detail.current })
  },

  /** 点轮播图放大滑看：只包含当前可用的商品图，占位图与已失败图不纳入。 */
  async onDetailImageError(e) {
    const { index, src } = e.currentTarget.dataset
    const block = this.data.detailBlocks[index]
    if (src === PLACEHOLDER || !block || block.src !== src) return
    const local = await localizePreviewMedia(src, api.baseUrl()).catch(() => src)
    if (this.data.detailBlocks[index] === block) {
      this.setData({ ['detailBlocks[' + index + '].src']: local === src ? PLACEHOLDER : local })
    }
  },

  previewGallery(e) {
    const index = Number(e.currentTarget.dataset.index || 0)
    const gallery = this.data.gallery || []
    const bad = this.badGallery || (this.badGallery = {})
    const current = gallery[index]
    const urls = gallery.filter((url, position, all) =>
      url && url !== PLACEHOLDER && !bad[url] && all.indexOf(url) === position)
    if (!current || current === PLACEHOLDER || bad[current] || !urls.length) return
    wx.previewImage({ current, urls })
  },

  async onImageError(e) {
    const { index, src } = e.currentTarget.dataset
    const gallery = this.data.gallery
    if (src === PLACEHOLDER || gallery[index] !== src) return
    const local = await localizePreviewMedia(src, api.baseUrl()).catch(() => src)
    if (local === src) {
      // 局域网重试也失败：记为坏图，不再进预览列表
      const bad = this.badGallery || (this.badGallery = {})
      bad[src] = true
    }
    if (this.data.gallery === gallery || this.data.gallery[index] === src) {
      const next = this.data.gallery.slice()
      next[index] = local === src ? PLACEHOLDER : local
      this.setData({ gallery: next })
    }
  },

  onThemeSpec(e) {
    if (this.data.busy) return
    this.setData({ draftQuantity: 1, draftCut: '' })
    this.selectProduct(Number(e.currentTarget.dataset.index))
  },

  onThemeCut(e) {
    if (!this.data.busy) this.setData({ draftCut: e.currentTarget.dataset.cut })
  },

  onThemeQuantity(e) {
    const { draftQuantity, stock, qty, chili, busy } = this.data
    if (busy) return
    const limit = Math.max(1, Math.min(stock, chili ? CHILI_LIMIT : stock) - qty)
    const next = Math.max(1, Math.min(limit, draftQuantity + Number(e.currentTarget.dataset.delta)))
    this.setData({ draftQuantity: next })
  },

  async addThemeProduct() {
    const { current, goodsId, draftQuantity, draftCut, qty, chili, cutEnabled, busy } = this.data
    if (busy || !current) return
    if (qty + draftQuantity > current.stock || (chili && qty + draftQuantity > CHILI_LIMIT)) {
      wx.showToast({ title: chili ? '辣椒面每单最多 5 包' : '该规格库存不足', icon: 'none' })
      return
    }
    if (cutEnabled && !chili && !draftCut) {
      wx.showToast({ title: '请选择是否需要切开', icon: 'none' })
      return
    }
    this.setData({ busy: true })
    try {
      const option = await confirmAdd(wx, chili, false)
      if (!option) return
      if (cutEnabled && !chili) option.cutRequested = draftCut === 'yes'
      await api.ensureLogin()
      const res = await api.post('/wx/cart/add', { goodsId, productId: current.id, number: draftQuantity, ...option })
      if (res.errno !== 0) {
        wx.showToast({ title: res.errmsg || '加入失败', icon: 'none' })
        return
      }
      this.setData({ draftQuantity: 1, draftCut: '' })
      wx.showToast({ title: '已加入购物车', icon: 'success' })
    } catch (_) {
      wx.showToast({ title: '加入结果待确认，请查看购物车', icon: 'none' })
    } finally {
      await this.refreshCart()
      this.setData({ busy: false })
    }
  },

  async changeQty(e) {
    const delta = Number(e.currentTarget.dataset.delta)
    const product = this.data.current
    if (!product || this.data.busy || ![1, -1].includes(delta)) return
    if (delta < 0 && !this.data.qty) return
    if (delta > 0 && this.data.qty >= product.stock) {
      wx.showToast({ title: '该规格库存不足', icon: 'none' })
      return
    }
    if (delta > 0 && this.data.chili && this.data.qty >= CHILI_LIMIT) {
      wx.showToast({ title: '辣椒面每单最多 5 包', icon: 'none' })
      return
    }

    this.setData({ busy: true })
    let changed = false
    try {
      let res
      if (delta > 0) {
        const option = await confirmAdd(wx, this.data.chili, this.data.cutEnabled)
        if (!option) return
        await api.ensureLogin()
        changed = true
        res = await api.post('/wx/cart/add', { goodsId: this.data.goodsId, productId: product.id, number: 1, ...option })
      } else {
        const line = await selectCartLine(wx, this.data.skuCartLines)
        if (!line) return
        changed = true
        const number = Number(line.number) - 1
        res = number === 0
          ? await api.post('/wx/cart/delete', { cartIds: [line.id] })
          : await api.post('/wx/cart/update', { id: line.id, goodsId: this.data.goodsId, productId: product.id, number })
      }
      if (res.errno !== 0) wx.showToast({ title: res.errmsg || '操作失败', icon: 'none' })
    } catch (_) {
      wx.showToast({ title: '连不上后端', icon: 'none' })
    } finally {
      if (changed) await this.refreshCart()
      this.setData({ busy: false })
    }
  },

  refreshCart() {
    return api.get('/wx/cart/index', {}, { noRelogin: true })
      .then((res) => {
        const lines = (res && res.errno === 0 && res.data && res.data.cartList) || []
        const product = this.data.current
        const skuCartLines = product ? lines.filter((item) => item.productId === product.id) : []
        this.setData({
          qty: skuCartLines.reduce((sum, line) => sum + Number(line.number), 0),
          skuCartLines,
          cartCount: lines.reduce((sum, item) => sum + Number(item.number || 0), 0)
        })
      })
      .catch(() => {})
  },

  goHome() {
    wx.switchTab({ url: '/pages/home/index' })
  },

  goCart() {
    wx.switchTab({ url: '/pages/menu/index' })
  },

  goCheckout() {
    if (this.data.busy || this.openingCheckout) return
    const pending = wx.getStorageSync('jxc.pendingSubmit')
    if (!this.data.cartCount && !(pending && pending.submitKey)) {
      wx.showToast({ title: '请先选择商品', icon: 'none' })
      return
    }
    const pages = getCurrentPages()
    const menu = pages[pages.length - 2]
    const mode = menu && menu.route === 'pages/menu/index' ? menu.data.mode : 'pickup'
    this.openingCheckout = true
    wx.navigateTo({
      url: '/pages/checkout/index?mode=' + mode,
      fail: () => wx.showToast({ title: '打不开结算页，请重试', icon: 'none' }),
      complete: () => { this.openingCheckout = false }
    })
  },

  onShareAppMessage() {
    const product = this.data.current
    return {
      title: this.data.name || '津乡厨熟食·熏肉铺子',
      path: '/pages/product/index?id=' + this.data.goodsId,
      imageUrl: this.data.gallery[0] || ''
    }
  }
})
