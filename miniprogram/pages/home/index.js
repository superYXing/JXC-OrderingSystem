const { syncTheme, setTheme } = require('../../utils/jxc-theme')
/**
 * 首页：沿用原型米黄品牌海报，热区位置与 docs/prototype/小程序原型.html 的 #hs-* 一致。
 * 海报整图铺满，点单方式通过 storage 传给点单页（tab 页之间不能带 query）。
 */
const api = require('../../utils/jxc-api')
const { apiBaseUrl } = require('../../config')
const { localizePreviewMedia } = require('../../utils/jxc-media')

Page({
  data: {
    fuwang: false,
    posterError: false,
    themeMenuOpen: false,
    switchTop: 72,
    featured: []
  },

  onLoad() {
    const capsule = wx.getMenuButtonBoundingClientRect()
    if (capsule.bottom > 0) this.setData({ switchTop: capsule.bottom + 8 })
  },

  onShow() {
    if (syncTheme(this, wx, { tab: true })) this.loadFeatured()
  },

  onHide() {
    this.closeThemeMenu()
  },

  onThemeMenuToggle() {
    this.setData({ themeMenuOpen: !this.data.themeMenuOpen })
  },

  closeThemeMenu() {
    if (this.data.themeMenuOpen) this.setData({ themeMenuOpen: false })
  },

  onThemeSelect(e) {
    this.closeThemeMenu()
    const fuwang = e.currentTarget.dataset.theme === 'fuwang'
    if (fuwang === this.data.fuwang) return
    if (setTheme(this, wx, fuwang)) this.loadFeatured()
  },

  async loadFeatured() {
    if (this.loadingFeatured) return
    this.loadingFeatured = true
    try {
      const catalog = await api.get('/wx/catalog/getfirstcategory')
      const categories = Array.isArray(catalog.data) ? catalog.data : (catalog.data?.list || [])
      const featuredCategory = categories.find(item => item.name === '招牌热销')
      const selection = featuredCategory ? { categoryId: featuredCategory.id } : { isHot: true }
      const res = await api.get('/wx/goods/list', { ...selection, page: 1, limit: 2 })
      if (res.errno !== 0) return
      const goods = res.data?.list || []
      const featured = goods.slice(0, 2).map(item => ({
        ...item,
        displayPrice: Number(item.memberApplied ? item.memberPrice : (item.listPrice ?? item.retailPrice)).toFixed(2)
      }))
      this.setData({ featured: await localizePreviewMedia(featured, apiBaseUrl) })
    } catch (_) {
      // 商品加载失败时仍可通过首页进入点单。
    } finally {
      this.loadingFeatured = false
    }
  },

  onFeaturedTap(e) {
    wx.navigateTo({ url: '/pages/product/index?id=' + e.currentTarget.dataset.id })
  },

  onFeaturedImageError(e) {
    this.setData({ ['featured[' + e.currentTarget.dataset.index + '].picUrl']: '' })
  },

  onPickup() {
    wx.setStorageSync('jxc.orderMode', 'pickup')
    wx.switchTab({ url: '/pages/menu/index' })
  },

  onDelivery() {
    wx.setStorageSync('jxc.orderMode', 'delivery')
    wx.switchTab({ url: '/pages/menu/index' })
  },

  onService() {
    wx.navigateTo({ url: '/pages/service/index' })
  },

  onPosterError() {
    this.setData({ posterError: true })
  }
})
