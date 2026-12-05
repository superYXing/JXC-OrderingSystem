const { test } = require('node:test')
const assert = require('node:assert/strict')
const { createMenu, settle } = require('./helpers/menu-page.cjs')

test('配送范围内切换模式不弹 Toast', async () => {
  const { page, log } = createMenu()
  await page.onMode({ currentTarget: { dataset: { mode: 'delivery' } } })
  assert.equal(page.data.mode, 'delivery')
  await page.onMode({ currentTarget: { dataset: { mode: 'delivery' } } })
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
  const { page, log } = createMenu({ shop: { branchName: '海滨店', address: '海滨便民菜市场' } })
  page.onLocate()
  assert.equal(log.location.length, 0)
  assert.match(log.modal[0].content, /海滨便民菜市场/)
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

test('点单页格式化直线距离，定位不可用时仍能查看门店地图', async () => {
  const shop = { latitude: 39.7186, longitude: 117.3098, name: '测试门店' }
  const { page, log, api } = createMenu({ shop })
  api.currentPosition = async () => ({ latitude: 39.7236, longitude: 117.3098 })
  await page.refreshShopDistance()
  assert.equal(page.data.shopDistance, '556 米')

  api.currentPosition = async () => ({ latitude: 39.7286, longitude: 117.3098 })
  await page.refreshShopDistance()
  assert.equal(page.data.shopDistance, '1.1 公里')

  api.currentPosition = async () => null
  await page.refreshShopDistance()
  assert.equal(page.data.shopDistance, '')
  page.onLocate()
  assert.equal(log.location[0].latitude, shop.latitude)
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

test('最后一件立即显示零，删除接口只接收当前行 ID', async () => {
  const { page, requests } = createMenu()
  page.data.goods = [{ id: 2, qty: 1 }]
  page.data.cartList = [{ id: 11, goodsId: 2, productId: 101, number: 1 }]
  const pending = page.changeQty({ currentTarget: { dataset: { index: 0, delta: -1 } } })
  assert.equal(page.data.goods[0].qty, 0)
  await pending
  assert.deepEqual(Array.from(requests[0].data.cartIds), [11])
  assert.equal(page.data.goods[0].qty, 0)
})

test('购物车分别调整同一规格的切开与不切开行', async () => {
  const { page, requests } = createMenu()
  const lines = [
    { id: 11, goodsId: 2, productId: 101, number: 1, cutLabel: '切开：是' },
    { id: 12, goodsId: 2, productId: 101, number: 2, cutLabel: '切开：否' }
  ]
  page.data.cartList = lines
  await page.changeCartLine({ currentTarget: { dataset: { id: 12, delta: 1 } } })
  assert.equal(requests[0].path, '/wx/cart/update')
  assert.equal(requests[0].data.id, 12)
  assert.equal(requests[0].data.number, 3)
  assert.equal(requests[0].data.productId, 101)
  page.data.cartList = lines
  await page.changeCartLine({ currentTarget: { dataset: { id: 11, delta: -1 } } })
  assert.deepEqual(Array.from(requests.find(r => r.path === '/wx/cart/delete').data.cartIds), [11])
})

test('加购先显示数量，服务端拒绝时恢复', async () => {
  const { page, log } = createMenu({
    api: (_, url) => url === '/wx/cart/add'
      ? { errno: 401, errmsg: '商品已下架' }
      : { errno: 0, data: { list: [{ id: 2, retailPrice: 10 }] } }
  })
  page.skuCache = { 2: [{ id: 101, number: 5 }] }
  page.data.goods = [{ id: 2, qty: 0, cutEnabled: true }]
  const pending = page.changeQty({ currentTarget: { dataset: { index: 0, delta: 1 } } })
  await settle()
  assert.equal(log.modal[0].title, '是否需要切开（免费服务）')
  assert.equal(page.data.goods[0].qty, 0)
  log.modal[0].success({ confirm: true })
  await pending
  assert.equal(page.data.goods[0].qty, 0)
  assert.equal(log.toast[0].title, '商品已下架')
})

test('商品关闭免费切开时直接加购', async () => {
  const { page, log, requests } = createMenu()
  page.skuCache = { 2: [{ id: 101, number: 5 }] }
  page.data.goods = [{ id: 2, qty: 0, cutEnabled: false }]
  await page.changeQty({ currentTarget: { dataset: { index: 0, delta: 1 } } })
  assert.equal(log.modal.length, 0)
  const add = requests.find(request => request.path === '/wx/cart/add')
  assert.equal(add.data.productId, 101)
  assert.equal(add.data.cutRequested, undefined)
})

test('选择不切开仍加购，免费调料选择不要则不加购', async () => {
  const { page, log, requests } = createMenu()
  page.skuCache = { 2: [{ id: 101, number: 9 }], 3: [{ id: 102, number: 9 }] }
  page.data.goods = [{ id: 2, qty: 0, cutEnabled: true }, { id: 3, qty: 0, chili: true }]
  let action = page.changeQty({ currentTarget: { dataset: { index: 0, delta: 1 } } })
  await settle()
  log.modal[0].success({ cancel: true })
  await action
  action = page.changeQty({ currentTarget: { dataset: { index: 1, delta: 1 } } })
  await settle()
  log.modal[1].success({ cancel: true })
  await action
  const adds = requests.filter(request => request.path === '/wx/cart/add')
  assert.equal(adds.length, 1)
  assert.equal(adds[0].data.cutRequested, false)
  assert.equal(adds[0].data.number, 1)
})

test('结算默认复用地址，并可切换联系人', async () => {
  const addresses = [
    { id: 4, name: '甲', tel: '13800000000' },
    { id: 5, name: '乙', tel: '13900000000', isDefault: true }
  ]
  const { page, requests } = createMenu({ api: (_method, url) => {
    if (url === '/wx/address/list') return { errno: 0, data: { list: addresses } }
    return { errno: 0, data: { lines: [], goodsTotalFen: 3000, payableFen: 3000 } }
  } }, 'checkout')
  await page.onLoad({ mode: 'pickup' })
  assert.equal(page.data.address.id, 5)
  assert.equal(page.data.phone, '13900000000')
  page.onSavedAddressChange({ detail: { value: '0' } })
  assert.equal(page.data.phone, '13800000000')
  assert.equal(requests.find(request => request.path === '/wx/order/checkout').data.addressId, undefined)
})

test('无地址时复用已授权微信手机号，授权后也可回填', async () => {
  const { page, requests } = createMenu({ api: (_method, url) => {
    if (url === '/wx/address/list') return { errno: 0, data: { list: [] } }
    if (url === '/wx/auth/info') return { errno: 0, data: { mobile: '13800000000' } }
    if (url === '/wx/auth/bindPhone') return { errno: 0, data: { mobile: '13900000000' } }
    return { errno: 0, data: { lines: [], goodsTotalFen: 3000, payableFen: 3000 } }
  } }, 'checkout')
  await page.onLoad({ mode: 'delivery' })
  assert.equal(page.data.phone, '13800000000')
  assert.equal(page.data.address, null)
  await page.onWechatPhone({ detail: { code: 'one-use-code' } })
  assert.equal(requests.find(request => request.path === '/wx/auth/bindPhone').data.code, 'one-use-code')
  assert.equal(page.data.phone, '13900000000')
})

test('切换海滨店后保留购物车，配送结算仍带上门店编码', () => {
  const { page, log, storage } = createMenu()
  page.data.mode = 'delivery'
  page.data.cartCount = 1
  page.onSwitchStore()
  log.actionSheet[0].success({ tapIndex: 1 })
  assert.equal(page.data.shop.code, 'haibin')
  assert.equal(storage.has('jxc.storeCode'), false)
  assert.equal(page.data.cartCount, 1)
  assert.equal(page.data.mode, 'delivery')
  page.onCheckout()
  assert.equal(log.navigate[0].url, '/pages/checkout/index?mode=delivery&storeCode=haibin')
})
