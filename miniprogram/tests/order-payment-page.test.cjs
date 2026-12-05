const { test } = require('node:test')
const assert = require('node:assert/strict')
const { createMenu, settle } = require('./helpers/menu-page.cjs')

async function paymentPage(handler) {
  const fixture = createMenu({ api: handler }, 'order-detail')
  fixture.page.onLoad({ orderId: '391', payment: '1' })
  fixture.page.visible = true
  await fixture.page.load()
  return fixture
}

function unpaid() {
  return { errno: 0, data: { orderInfo: {
    orderStatusText: '未付款', actualPrice: '17.42',
    payDeadline: new Date(Date.now() + 299900).toISOString()
  } } }
}

test('取消微信支付后停留在待付款详情，复用原截止时间', async () => {
  const { page, wx, log, requests } = await paymentPage((method, path) => {
    if (path === '/wx/order/detail') return unpaid()
    if (path === '/wx/order/pay/intent') return { errno: 0, data: { paySn: 'P391', wechatPayment: {} } }
    return { errno: 0 }
  })
  assert.equal(page.data.order.status, '待付款')
  assert.match(page.data.countdown, /^[45]分\d\d秒$/)
  const deadline = page.data.order.payDeadline
  wx.requestPayment = options => options.fail({ errMsg: 'requestPayment:fail cancel' })
  await page.onPay()
  assert.equal(page.data.order.payDeadline, deadline)
  assert.equal(page.data.paying, false)
  assert.equal(log.switchTab.length, 0)
  assert.equal(requests.filter(r => r.path === '/wx/order/pay/status').length, 0)
})

test('微信弹窗成功后，等服务端确认收款才跳订单', async () => {
  let confirmed = false
  const { page, wx, log } = await paymentPage((method, path) => {
    if (path === '/wx/order/detail') return unpaid()
    if (path === '/wx/order/pay/intent') return { errno: 0, data: { paySn: 'P391', wechatPayment: {} } }
    if (path === '/wx/order/pay/status') return { errno: 0, data: { status: confirmed ? 'SUCCESS' : 'WAIT_PAY' } }
    return { errno: 0 }
  })
  wx.requestPayment = options => options.success()
  await page.onPay()
  assert.equal(page.data.checkingPayment, true)
  assert.equal(log.switchTab.length, 0)
  confirmed = true
  page.nextCheckAt = 0
  page.tick()
  await settle()
  assert.equal(log.switchTab[0].url, '/pages/orders/index')
})

test('到期后停止付款并回读后端关单结果', async () => {
  let closed = false
  const { page, requests, log } = await paymentPage((method, path) => {
    if (path === '/wx/order/detail') {
      return closed ? { errno: 0, data: { orderInfo: { orderStatusText: '已取消(系统)' } } } : unpaid()
    }
    return { errno: 0 }
  })
  page.data.order.payDeadline = Date.now() - 1
  page.updateCountdown(page.data.order)
  assert.equal(page.data.countdown, '0分00秒')
  await page.onPay()
  assert.equal(requests.filter(r => r.path === '/wx/order/pay/intent').length, 0)
  closed = true
  page.tick()
  await settle()
  assert.equal(page.data.order.status, '已取消(系统)')
  assert.equal(log.switchTab.length, 0)
})

test('待付款页主动取消只允许关闭未付款订单', async () => {
  let closed = false
  const { page, requests, log } = await paymentPage((method, path) => {
    if (path === '/wx/order/detail') {
      return closed ? { errno: 0, data: { orderInfo: { orderStatusText: '已取消' } } } : unpaid()
    }
    if (path === '/wx/order/cancel') {
      closed = true
      return { errno: 0, data: { action: 'CANCELLED_UNPAID' } }
    }
    return { errno: 0 }
  })
  await page.cancelUnpaid()
  assert.equal(requests.find(r => r.path === '/wx/order/cancel').data.unpaidOnly, true)
  assert.equal(page.data.order.status, '已取消')
  assert.equal(log.switchTab.length, 0)
})
