const { localizePreviewMedia } = require('../../utils/jxc-media')
const api = require('../../utils/jxc-api')
const CONFIG = require('../../config.js')

/** 分类栏图标：原型用单字圆形图标，这里取分类名的第一个字。 */
function iconOf(name) {
  return String(name || '全').slice(0, 1)
}

/** 后端返回的金额是 number（如 12.5），统一按两位小数展示。 */
function money(value) {
  const num = Number(value)
  if (!isFinite(num)) return '0.00'
  return num.toFixed(2)
}

const PLACEHOLDER = '/images/goods-placeholder.png'

/**
 * 点单页：结构、价格组、数量按钮沿用原型 #page-menu 与 customer-review.css 的最终覆盖样式，
 * 价格与库存来自服务端（/wx/goods/list、/wx/goods/detail、/wx/cart/index）。
 */
Page({
  data: {
    shop: CONFIG.shop,
    mode: 'pickup',
    categories: [],
    activeCategoryId: 0,
    activeCategoryName: '全部商品',
    goods: [],
    loading: true,
    error: '',
    cartCount: 0,
    cartTotal: '0.00',
    cartVisible: false,
    cartList: [],
    hasPendingOrder: false
  },

  onLoad() {
    this.skuCache = {}
    // 加载失败的图片地址：既不进预览列表，也能保住原有占位图
    this.badMedia = {}
  },

  onReady() {
    this.loadCategories()
  },

  onShow() {
    const pending = wx.getStorageSync('jxc.pendingSubmit')
    this.setData({ hasPendingOrder: !!(pending && pending.submitKey) })
    // 首页热区把点单方式写进 storage，这里取一次就清掉，避免下次进来还生效
    const mode = wx.getStorageSync('jxc.orderMode')
    if (mode === 'pickup' || mode === 'delivery') {
      this.setData({ mode })
      wx.removeStorageSync('jxc.orderMode')
    }
    if (this.hasShown) this.loadGoods(this.data.activeCategoryId)
    this.hasShown = true
    api.ensureLogin()
      .catch(() => {})
      .then(() => this.refreshCart())
  },

  onPullDownRefresh() {
    this.loadCategories(() => wx.stopPullDownRefresh())
  },

  // ------------------------------------------------------------------ 分类与商品

  loadCategories(done) {
    this.setData({ loading: true, error: '' })
    api.get('/wx/catalog/getfirstcategory')
      .then((res) => {
        if (res.errno !== 0) {
          this.setData({ loading: false, error: res.errmsg || '分类加载失败' })
          if (done) done()
          return
        }
        // 后端直接返回数组；兼容 { list: [] } 写法
        const raw = res.data
        const levels = Array.isArray(raw) ? raw : ((raw && raw.list) || [])
        const categories = [{ id: 0, name: '全部', icon: '全' }].concat(
          levels.map((item) => ({ id: item.id, name: item.name, icon: iconOf(item.name) }))
        )
        this.setData({
          categories,
          activeCategoryId: 0,
          activeCategoryName: '全部商品'
        })
        this.loadGoods(0, done)
      })
      .catch(() => {
        this.setData({ loading: false, error: '连不上后端，请确认服务已启动' })
        if (done) done()
      })
  },

  /**
   * 取某个分类下的商品。
   *
   * 上游种子数据是两级分类、商品挂在二级上，所以选一级分类时要先拿到它的二级子类，
   * 再逐个取商品后合并；否则会得到空列表。
   */
  loadGoods(categoryId, done) {
    this.setData({ loading: true, error: '' })
    const load = this.goodsLoad = (this.goodsLoad || 0) + 1
    const finish = (list) => {
      if (load !== this.goodsLoad) return
      const goods = list.map((item) => {
        const listPrice = Number(item.listPrice !== undefined ? item.listPrice : item.retailPrice)
        const memberPrice = Number(item.memberPrice !== undefined ? item.memberPrice : listPrice * 0.88)
        return {
          id: item.id,
          name: item.name,
          brief: item.brief || '',
          picUrl: item.picUrl || '',
          unit: item.unit || '份',
          listPrice: money(listPrice),
          memberPrice: money(memberPrice),
          memberApplied: !!item.memberApplied,
          qty: 0,
          lines: 0,
          specCount: 1
        }
      })
      this.setData({ goods, loading: false }, () => this.syncCartToGoods())
      if (done) done()
    }

    if (!categoryId) {
      api.get('/wx/goods/list', { page: 1, limit: 50 })
        .then((res) => {
          if (res.errno !== 0) {
            this.setData({ loading: false, error: res.errmsg || '商品加载失败' })
            if (done) done()
            return
          }
          finish((res.data && res.data.list) || [])
        })
        .catch(() => {
          this.setData({ loading: false, error: '连不上后端，请确认服务已启动' })
          if (done) done()
        })
      return
    }

    api.get('/wx/goods/category', { id: categoryId })
      .then((res) => {
        if (res.errno !== 0) return []
        const data = res.data || {}
        const current = data.currentCategory || {}
        const brothers = data.brotherCategory || []
        // 一级分类：brotherCategory 就是它的二级子类；二级分类：直接查自己
        const childIds = current.pid === 0
          ? brothers.map((c) => c.id)
          : [current.id]
        // 单个一级分类的子类最多 20 个，避免漏掉尾部子类
        const ids = (childIds.length ? childIds : [categoryId]).slice(0, 20)
        return Promise.all(ids.map((id) =>
          api.get('/wx/goods/list', { categoryId: id, page: 1, limit: 50 })
            .then((r) => (r.errno === 0 && r.data && r.data.list) ? r.data.list : [])
            .catch(() => [])
        ))
      })
      .then((groups) => {
        const merged = []
        const seen = {}
        ;(groups || []).forEach((list) => {
          list.forEach((item) => {
            if (!seen[item.id]) {
              seen[item.id] = true
              merged.push(item)
            }
          })
        })
        finish(merged)
      })
      .catch(() => {
        this.setData({ loading: false, error: '连不上后端，请确认服务已启动' })
        if (done) done()
      })
  },

  switchCategory(e) {
    const id = e.currentTarget.dataset.id
    const name = e.currentTarget.dataset.name
    if (id === this.data.activeCategoryId) return
    this.setData({ activeCategoryId: id, activeCategoryName: name || '全部商品' })
    this.loadGoods(id)
  },

  reload() {
    if (this.data.activeCategoryId) {
      this.loadGoods(this.data.activeCategoryId)
    } else {
      this.loadCategories()
    }
  },

  // ------------------------------------------------------------------ 顶部交互

  /** 自取/配送切换：选中态本身就是反馈，不再叠加 Toast。 */
  onMode(e) {
    const mode = e.currentTarget.dataset.mode
    if (mode === this.data.mode) return
    this.setData({ mode })
  },

  /** 门店位置：有可信坐标才开微信地图，否则只说明地址，不伪造坐标。 */
  onLocate() {
    const shop = this.data.shop || {}
    const latitude = Number(shop.latitude)
    const longitude = Number(shop.longitude)
    if (isFinite(latitude) && isFinite(longitude) && latitude !== 0 && longitude !== 0) {
      wx.openLocation({
        latitude,
        longitude,
        name: shop.name || '',
        address: shop.address || '',
        scale: 18
      })
      return
    }
    wx.showToast({ title: '门店地址：' + (shop.address || ''), icon: 'none' })
  },

  onNotice() {
    wx.showModal({
      title: '商家公告',
      content: '老汤慢卤，每日现卤现卖；售完商品次日补货',
      showCancel: false,
      confirmText: '知道了'
    })
  },

  /** 点商品图/名称进入详情页（规格、图文、数量都在详情页）。 */
  openGoods(e) {
    const item = this.data.goods[e.currentTarget.dataset.index]
    if (!item) return
    wx.navigateTo({ url: '/pages/product/index?id=' + item.id })
  },

  async onImageError(e) {
    const { index, src } = e.currentTarget.dataset
    const item = this.data.goods[index]
    if (!item || item.picUrl !== src || src === PLACEHOLDER) return
    console.warn('[jxc-media] menu image failed', e.detail && e.detail.errMsg)
    const local = await localizePreviewMedia(src, api.baseUrl()).catch(() => src)
    if (local === src) {
      // 局域网重试也失败的图不再进预览列表
      const bad = this.badMedia || (this.badMedia = {})
      bad[src] = true
    }
    if (this.data.goods[index] === item || (this.data.goods[index] && this.data.goods[index].id === item.id && this.data.goods[index].picUrl === src)) {
      this.setData({ ['goods[' + index + '].picUrl']: local !== src ? local : PLACEHOLDER })
    }
  },

  // ------------------------------------------------------------------ 数量与购物车

  /** 列表上的数量：同一商品多规格时合计，减号回详情页选规格。 */
  async changeQty(e) {
    const { index, delta } = e.currentTarget.dataset
    const item = this.data.goods[index]
    const change = Number(delta)
    if (!item || this.cartChange || ![1, -1].includes(change)) return

    const lines = (this.data.cartList || []).filter(line => line.goodsId === item.id)
    const line = lines[0]
    if (change < 0 && !line) return
    if (lines.length > 1) {
      this.openGoods(e)
      return
    }

    const number = (line ? line.number : 0) + change
    this.cartChange = { goodsId: item.id, number }
    this.syncCartToGoods()
    try {
      if (change > 0) {
        await api.ensureLogin()
        const products = await this.skuOf(item.id)
        if (!products.length) throw new Error('该商品暂无可售规格')
        if (products.length > 1) {
          wx.navigateTo({ url: '/pages/product/index?id=' + item.id })
          return
        }
        if (number > Number(products[0].number)) throw new Error('该规格库存不足')
        if (line && line.productId !== products[0].id) throw new Error('商品规格已变化，请重试')
        const payload = { goodsId: item.id, productId: products[0].id, number }
        const res = line
          ? await api.post('/wx/cart/update', { ...payload, id: line.id })
          : await api.post('/wx/cart/add', payload)
        if (res.errno !== 0) throw new Error(res.errmsg || '加入失败')
      } else {
        const res = number === 0
          ? await api.post('/wx/cart/delete', { productIds: [line.productId] })
          : await api.post('/wx/cart/update', { id: line.id, goodsId: item.id, productId: line.productId, number })
        if (res.errno !== 0) throw new Error(res.errmsg || '操作失败')
      }
    } catch (error) {
      this.cartChange.number = line ? line.number : 0
      this.syncCartToGoods()
      delete this.skuCache[item.id]
      this.loadGoods(this.data.activeCategoryId)
      wx.showToast({ title: error.message || '操作失败', icon: 'none' })
    } finally {
      await this.refreshCart()
      this.cartChange = null
      this.syncCartToGoods()
    }
  },

  /** 规格缓存：一次详情请求就能决定「单规格直接加购 / 多规格进详情」。 */
  skuOf(goodsId) {
    if (this.skuCache[goodsId]) return Promise.resolve(this.skuCache[goodsId])
    return api.get('/wx/goods/detail', { id: goodsId }).then((res) => {
      const products = (res && res.errno === 0 && res.data && res.data.productList) || []
      this.skuCache[goodsId] = products
      return products
    })
  },

  refreshCart() {
    const revision = this.cartRead = (this.cartRead || 0) + 1
    return api.get('/wx/cart/index', {}, { noRelogin: true })
      .then((res) => {
        if (revision !== this.cartRead) return
        if (res.errno !== 0) {
          if (this.cartChange) return
          this.setData({ cartCount: 0, cartTotal: '0.00', cartList: [], cartVisible: false })
          this.syncCartToGoods()
          return
        }
        const data = res.data || {}
        const total = data.cartTotal || {}
        const cartList = (data.cartList || []).map((line) => ({
          id: line.id,
          goodsId: line.goodsId,
          productId: line.productId,
          goodsName: line.goodsName,
          number: Number(line.number || 0),
          amount: money(line.amount !== undefined ? line.amount : (line.price * line.number))
        }))
        this.setData({
          cartCount: Number(total.checkedGoodsCount || total.goodsCount || 0),
          cartTotal: money(total.checkedGoodsAmount !== undefined ? total.checkedGoodsAmount : total.goodsAmount),
          cartList
        })
        this.syncCartToGoods()
      })
      .catch(() => {
        if (revision !== this.cartRead || this.cartChange) return
        this.setData({ cartCount: 0, cartTotal: '0.00', cartList: [] })
        this.syncCartToGoods()
      })
  },

  /** 把购物车数量摊回商品行，数量按钮才能显示当前已选数量。 */
  syncCartToGoods() {
    const lines = this.data.cartList || []
    const goods = this.data.goods.map((item) => {
      const mine = lines.filter((line) => line.goodsId === item.id)
      return Object.assign({}, item, {
        qty: this.cartChange && this.cartChange.goodsId === item.id
          ? this.cartChange.number : mine.reduce((sum, line) => sum + line.number, 0),
        lines: mine.length
      })
    })
    this.setData({ goods })
  },

  toggleCart() {
    if (!this.data.cartVisible && !this.data.cartList.length) {
      this.refreshCart()
    }
    this.setData({ cartVisible: !this.data.cartVisible })
  },

  /** 清空是不可撤销的决策动作，先让顾客确认。 */
  clearCart() {
    if (this.cartChange) return
    const ids = this.data.cartList.map((line) => line.productId)
    if (!ids.length) {
      this.setData({ cartVisible: false })
      return
    }
    wx.showModal({
      title: '清空购物车',
      content: '会移除已选的全部商品，确定清空？',
      confirmText: '清空',
      success: (res) => {
        if (!res.confirm || this.cartChange) return
        api.post('/wx/cart/delete', { productIds: ids })
          .then((result) => {
            if (result.errno !== 0) throw new Error(result.errmsg)
            this.setData({ cartVisible: false })
            this.refreshCart()
          })
          .catch(() => wx.showToast({ title: '清空失败，请重试', icon: 'none' }))
      }
    })
  },

  onCheckout() {
    if (this.cartChange || this.openingCheckout) return
    const pending = wx.getStorageSync('jxc.pendingSubmit')
    if (!this.data.cartCount && !(pending && pending.submitKey)) {
      wx.showToast({ title: '购物车还是空的', icon: 'none' })
      return
    }
    this.openingCheckout = true
    this.setData({ cartVisible: false })
    wx.navigateTo({
      url: '/pages/checkout/index?mode=' + this.data.mode,
      fail: () => wx.showToast({ title: '打不开结算页，请重试', icon: 'none' }),
      complete: () => { this.openingCheckout = false }
    })
  }
})
