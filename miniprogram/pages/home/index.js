/**
 * 首页：沿用原型米黄品牌海报，热区位置与 docs/prototype/小程序原型.html 的 #hs-* 一致。
 * 海报整图铺满，点单方式通过 storage 传给点单页（tab 页之间不能带 query）。
 */
Page({
  data: {
    posterError: false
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
