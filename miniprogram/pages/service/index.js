const { syncTheme } = require('../../utils/jxc-theme')
Page({
  data: {
    fuwang: false,
    backTop: 28,
    headerHeight: 68,
    qrVisible: false,
    qrUrl: '/images/service-qr.png'
  },

  onShow() {
    syncTheme(this, wx)
  },
  onLoad() {
    const capsule = wx.getMenuButtonBoundingClientRect()
    if (capsule.top > 0 && capsule.height > 0) {
      const backTop = capsule.top + (capsule.height - 36) / 2
      this.setData({ backTop, headerHeight: backTop + 42 })
    }
  },
  onTapBack() {
    if (getCurrentPages().length > 1) {
      wx.navigateBack()
    } else {
      wx.switchTab({ url: '/pages/home/index' })
    }
  },

  onTapQr() {
    this.setData({ qrVisible: true })
  },

  closeQr() {
    this.setData({ qrVisible: false })
  }
})
