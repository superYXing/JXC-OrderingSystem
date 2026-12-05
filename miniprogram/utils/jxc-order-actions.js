function contactShop(wx, phone = '13211198988') {
  wx.showActionSheet({
    alertText: '商家电话 ' + phone,
    itemList: ['拨打电话', '复制号码', '返回'],
    success: ({ tapIndex }) => {
      if (tapIndex === 0) {
        wx.makePhoneCall({
          phoneNumber: phone,
          fail: (error) => {
            if (!/cancel/i.test(error.errMsg || '')) {
              wx.showToast({ title: '无法打开拨号，可复制号码', icon: 'none' })
            }
          }
        })
      } else if (tapIndex === 1) {
        wx.setClipboardData({
          data: phone,
          fail: () => wx.showToast({ title: '复制失败，请重试', icon: 'none' })
        })
      }
    }
  })
}

function confirmFulfillment(wx, api, orderId, delivery, onStart, onFinish) {
  wx.showModal({
    title: delivery ? '确认已送达' : '确认已取餐',
    content: delivery ? '请在收到商品后确认。' : '请在店员交付商品后确认。',
    confirmText: delivery ? '已送达' : '已取餐',
    success: ({ confirm }) => {
      if (!confirm || !onStart()) return
      api.post(delivery ? '/wx/order/delivery/confirm' : '/wx/order/pickup/confirm', { orderId })
        .then(res => wx.showToast({
          title: res.errno === 0 ? (delivery ? '已确认送达' : '已确认取餐') : (res.errmsg || '确认失败'),
          icon: 'none'
        }))
        .catch(() => wx.showToast({ title: '结果待确认，请刷新订单', icon: 'none' }))
        .finally(onFinish)
    }
  })
}

module.exports = { contactShop, confirmFulfillment }
