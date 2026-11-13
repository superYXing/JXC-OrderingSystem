const { test } = require('node:test')
const assert = require('node:assert/strict')
const { createMenu, settle } = require('./helpers/menu-page.cjs')

test('切换自取/配送只更新选中态，不再重复弹 Toast', () => {
  const { page, log } = createMenu()
  page.onMode({ currentTarget: { dataset: { mode: 'delivery' } } })
  assert.equal(page.data.mode, 'delivery')
  page.onMode({ currentTarget: { dataset: { mode: 'delivery' } } })
  assert.equal(log.toast.length, 0)
  assert.equal(log.modal.length, 0)
})

test('清空购物车先确认，取消后不发删除请求', async () => {
  const { page, log, requests } = createMenu()
  page.data.cartList = [{ id: 11, productId: 101 }, { id: 12, productId: 102 }]

  page.clearCart()
  assert.equal(log.modal.length, 1)
  assert.equal(log.modal[0].title, '清空购物车')
  assert.equal(requests.length, 0, '确认前不能动购物车')

  log.modal[0].success({ confirm: false })
  await settle()
  assert.equal(requests.length, 0)
  assert.equal(page.data.cartVisible, false)

  page.clearCart()
  log.modal[1].success({ confirm: true })
  await settle()
  assert.equal(requests[0].path, '/wx/cart/delete')
  assert.deepEqual(Array.from(requests[0].data.productIds), [101, 102])
})

test('门店没有可信坐标时只提示地址，不伪造位置', () => {
  const { page, log } = createMenu()
  page.onLocate()
  assert.equal(log.location.length, 0)
  assert.equal(log.toast.length, 1)
  assert.match(log.toast[0].title, /政远路菜市场/)
})

test('门店坐标核实后才用微信地图打开', () => {
  const { page, log } = createMenu({
    shop: { name: '津乡厨熟食·熏肉铺子', address: '宝坻区政远路菜市场', latitude: 39.7186, longitude: 117.3098 }
  })
  page.onLocate()
  assert.equal(log.toast.length, 0)
  assert.equal(log.location.length, 1)
  assert.equal(log.location[0].latitude, 39.7186)
  assert.equal(log.location[0].longitude, 117.3098)
  assert.equal(log.location[0].address, '宝坻区政远路菜市场')
})

test('商品封面和名称使用同一个详情入口', () => {
  const { page, log } = createMenu()
  page.data.goods = [{ id: 3, picUrl: 'https://cdn.test/c.jpg' }]
  page.openGoods({ currentTarget: { dataset: { index: 0 } } })
  assert.equal(log.navigate[0].url, '/pages/product/index?id=3')
  assert.equal(log.preview.length, 0)
})

test('封面没有可用图片时仍然进入商品详情，不丢原入口', () => {
  const { page, log } = createMenu()
  page.data.goods = [{ id: 9, picUrl: '/images/goods-placeholder.png' }]
  page.openGoods({ currentTarget: { dataset: { index: 0 } } })
  assert.equal(log.preview.length, 0)
  assert.equal(log.navigate.length, 1)
  assert.equal(log.navigate[0].url, '/pages/product/index?id=9')
})

test('加载失败的图片换成占位图', async () => {
  const { page } = createMenu()
  page.data.goods = [
    { id: 1, picUrl: 'https://cdn.test/broken.jpg' },
    { id: 2, picUrl: 'https://cdn.test/ok.jpg' }
  ]
  await page.onImageError({
    currentTarget: { dataset: { index: 0, src: 'https://cdn.test/broken.jpg' } },
    detail: { errMsg: 'load failed' }
  })
  assert.equal(page.data.goods[0].picUrl, '/images/goods-placeholder.png')
})

test('自取与跑腿从点单直接进入同一个确认页', () => {
  for (const mode of ['pickup', 'delivery']) {
    const { page, log, requests } = createMenu()
    Object.assign(page.data, { mode, cartCount: 1, cartVisible: true })
    page.onCheckout()
    page.onCheckout()
    assert.equal(page.data.cartVisible, false)
    assert.equal(log.navigate.length, 1)
    assert.equal(log.navigate[0].url, '/pages/checkout/index?mode=' + mode)
    assert.equal(log.modal.length, 0)
    assert.equal(requests.length, 0)
  }
})

test('最后一件立即显示零，删除接口接收规格 ID', async () => {
  const { page, requests } = createMenu()
  page.data.goods = [{ id: 2, qty: 1 }]
  page.data.cartList = [{ id: 11, goodsId: 2, productId: 101, number: 1 }]
  const pending = page.changeQty({ currentTarget: { dataset: { index: 0, delta: -1 } } })
  assert.equal(page.data.goods[0].qty, 0)
  await pending
  assert.deepEqual(Array.from(requests[0].data.productIds), [101])
  assert.equal(page.data.goods[0].qty, 0)
})

test('加购先显示数量，服务端拒绝时恢复', async () => {
  const { page, log } = createMenu({
    api: (_, url) => url === '/wx/cart/add'
      ? { errno: 401, errmsg: '商品已下架' }
      : { errno: 0, data: { list: [{ id: 2, retailPrice: 10 }] } }
  })
  page.skuCache = { 2: [{ id: 101, number: 5 }] }
  page.data.goods = [{ id: 2, qty: 0 }]
  const pending = page.changeQty({ currentTarget: { dataset: { index: 0, delta: 1 } } })
  assert.equal(page.data.goods[0].qty, 1)
  await pending
  assert.equal(page.data.goods[0].qty, 0)
  assert.equal(log.toast[0].title, '商品已下架')
})
