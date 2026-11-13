/**
 * 添加客服页：整图还原设计稿。
 * 图中二维码位目前是设计稿占位，没有真实客服二维码，所以点击只做说明，不提示“长按识别已可用”。
 */
Page({
  data: {
    artError: false
  },

  onArtError() {
    this.setData({ artError: true })
  },

  onTapQr() {
    wx.showModal({
      title: '客服二维码待补充',
      content: '设计稿中的二维码是占位图，商家补充后可直接长按识别。当前可到店咨询政远路菜市场门店。',
      showCancel: false,
      confirmText: '知道了'
    })
  }
})
