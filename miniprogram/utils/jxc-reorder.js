async function reorderOrder(api, orderId) {
  const res = await api.post('/wx/cart/reorder', { orderId: orderId })
  if (res.errno !== 0) throw new Error(res.errmsg || '重新加购失败')
  const { added, skipped = [] } = res.data || {}
  wx.switchTab({
    url: '/pages/menu/index',
    success: () => {
      if (!skipped.length && added) return
      const title = !added ? '原单商品暂无法加入' : `已加入购物车，${skipped.length} 项未加入`
      wx.showToast({ title, icon: 'none' })
    },
    fail: () => wx.showToast({ title: '请打开点单页查看购物车', icon: 'none' })
  })
}

module.exports = { reorderOrder }
