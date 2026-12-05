const { test } = require('node:test')
const assert = require('node:assert/strict')
const { createMenu, settle } = require('./helpers/menu-page.cjs')

const item = { cartId: 17, goodsName: '手枪大鸡腿', specifications: ['1 个'], number: 2, priceFen: 871, amountFen: 1742 }
const base = { lines: [item], goodsTotalFen: 1742 }
const address = { id: 207, name: '测试收货人', tel: '13800000000', addressDetail: '测试地址' }

function checkout(mode, api) {
  const fixture = createMenu({ api }, 'checkout')
  fixture.page.onLoad({ mode })
  return fixture
}

test('自取在页内核对服务端价格、校验手机号、确认后仅提交一次', async () => {
  let resolveSubmit
  const { page, log, requests } = checkout('pickup', (_, path) => {
    if (path === '/wx/order/submit') return new Promise((resolve) => { resolveSubmit = resolve })
    return { errno: 0, data: { ...base, payableFen: 1742 } }
  })
  await settle()
  assert.equal(page.data.payable, '17.42')
  assert.equal(page.data.lines[0].price, '8.71')
  page.submit()
  assert.equal(log.toast[0].title, '请输入正确的手机号')
  page.onPhone({ detail: { value: '13800000000' } })
  const sent = page.submit()
  page.submit()
  assert.equal(requests.filter((req) => req.path === '/wx/order/submit').length, 1)
  resolveSubmit({ errno: 0, data: { orderId: 391, orderSn: 'TEST' } })
  await sent
  assert.equal(log.navigate[0].url, '/pages/order-detail/index?orderId=391&payment=1')
  assert.equal(log.switchTab.length, 0)
  assert.equal(page.data.submitted, true)
})

test('跑腿使用无坐标的已填地址报价，允许修改联系电话再提交', async () => {
  let quoted = false
  const { page, log, requests } = checkout('delivery', (_, path, data) => {
    if (path === '/wx/order/delivery/quote') {
      quoted = true
      return { errno: 0, data: { quoteId: 'quote-1' } }
    }
    if (path === '/wx/order/submit') return { errno: 0, data: {} }
    if (data.mode === 'pickup') return { errno: 0, data: { ...base, payableFen: 1742 } }
    return { errno: 0, data: quoted ? { ...base, freightFen: 700, distanceMeters: 3100, payableFen: 2442, quoteId: 'quote-1' } : { ...base, needQuote: true } }
  })
  await settle()
  assert.equal(page.data.goodsTotal, '17.42')
  assert.equal(page.data.payable, '')
  assert.equal(log.navigate.length, 0)
  page.openAddressBook()
  assert.match(log.navigate[0].url, /jxc-address\/index\?mode=select$/)
  log.navigate[0].events.select(address)
  await settle()
  assert.equal(page.data.addressText, '测试地址')
  assert.equal(log.choose.length, 0)
  assert.equal(requests.find((req) => req.path === '/wx/order/delivery/quote').data.addressId, address.id)
  assert.equal(page.data.phone, address.tel)
  assert.equal(page.data.freight, '7.00')
  assert.equal(page.data.payable, '24.42')
  assert.equal(page.data.bicycleDistance, '3.1 公里')
  page.onPhone({ detail: { value: '13900000000' } })
  page.onMessage({ detail: { value: '  鸡腿单独装  ' } })
  await page.submit()
  const submit = requests.find((req) => req.path === '/wx/order/submit').data
  assert.equal(submit.addressId, address.id)
  assert.equal(submit.quoteId, 'quote-1')
  assert.equal(submit.contactPhone, '13900000000')
  assert.equal(submit.message, '鸡腿单独装')
  assert.deepEqual(Array.from(submit.cartIds), [17])
})

test('换地址时忽略旧报价，配送不可用时仍显示商品金额且禁止提交', async () => {
  let finishOldQuote
  const { page, requests } = checkout('delivery', (_, path, data) => {
    if (path === '/wx/order/delivery/quote') {
      if (data.addressId === address.id) return new Promise((resolve) => { finishOldQuote = resolve })
      return { errno: 9033 }
    }
    return { errno: 0, data: { ...base, needQuote: data.mode === 'delivery' } }
  })
  await settle()
  const old = page.selectAddress(address)
  await settle()
  await page.selectAddress({ ...address, id: 208, addressDetail: '新地址' })
  finishOldQuote({ errno: 0, data: { quoteId: 'old' } })
  await old
  assert.equal(page.data.addressText, '新地址')
  assert.match(page.data.quoteHint, /暂不可用/)
  assert.equal(page.data.goodsTotal, '17.42')
  assert.equal(page.data.payable, '')
  page.submit()
  assert.equal(requests.some((req) => req.path === '/wx/order/submit'), false)
})

test('配送报价过期后重新获取，点击一次不会按新报价直接下单', async () => {
  let quoted = false
  let deliveryReads = 0
  const { page, requests } = checkout('delivery', (_, path, data) => {
    if (path === '/wx/order/delivery/quote') {
      quoted = true
      return { errno: 0 }
    }
    if (data.mode === 'pickup') return { errno: 0, data: { ...base, payableFen: 1742 } }
    if (++deliveryReads > 1 && !quoted) return { errno: 0, data: { ...base, needQuote: true } }
    return { errno: 0, data: {
      ...base,
      quoteId: quoted ? 'new' : 'old',
      quoteExpiresAt: quoted ? '2099-01-01T00:00:00+08:00' : '2000-01-01T00:00:00+08:00',
      freightFen: quoted ? 600 : 500,
      payableFen: quoted ? 2342 : 2242,
      needQuote: false
    } }
  })
  await settle()
  await page.selectAddress(address)
  assert.equal(page.data.payable, '22.42')
  await page.submit()
  assert.equal(page.data.payable, '23.42')
  assert.equal(requests.some((req) => req.path === '/wx/order/submit'), false)
})
