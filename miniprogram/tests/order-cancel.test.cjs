const { test } = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const vm = require('node:vm')
const path = require('node:path')

const PAGE = path.join(__dirname, '../pages/orders/index.js')
const settle = () => new Promise(setImmediate)

/** orders 页夹具：api 可编程，wx 记录弹窗并支持存储。 */
function createOrders(options) {
  const opts = options || {}
  const storage = new Map()
  const log = { toast: [], modal: [], subscribe: [], listLoads: 0 }
  const requests = []
  let page
  vm.runInNewContext(fs.readFileSync(PAGE, 'utf8'), {
    require: (name) => {
      if (name.endsWith('/jxc-order-actions')) return require('../utils/jxc-order-actions')
      if (name.indexOf('config') >= 0) {
        return { notify: { pickupTemplateId: opts.templateId || '' } }
      }
      return {
        get: (requestPath, data) => {
          if (requestPath === '/wx/order/list') log.listLoads++
          const response = (opts.onGet && opts.onGet(requestPath, data)) || { errno: 0, data: { list: [] } }
          return Promise.resolve(response)
        },
        post: (requestPath, data) => {
          requests.push({ path: requestPath, data })
          const response = (opts.onPost && opts.onPost(requestPath, data)) || { errno: 0, data: {} }
          if (response && response.__reject) return Promise.reject(new Error('network lost'))
          return Promise.resolve(response)
        }
      }
    },
    Page: (value) => { page = value },
    wx: {
      getStorageSync: (key) => storage.get(key),
      setStorageSync: (key, value) => storage.set(key, value),
      removeStorageSync: (key) => storage.delete(key),
      showToast: (options2) => log.toast.push(options2),
      showModal: (options2) => log.modal.push(options2),
      requestSubscribeMessage: (options2) => {
        log.subscribe.push(options2)
        if (options2.complete) options2.complete({ [opts.templateId || 'tmpl']: 'accept' })
      }
    },
    console
  })
  page.setData = (patch) => {
    Object.keys(patch || {}).forEach((key) => {
      const match = /^orders\[(\d+)\]\.(\w+)$/.exec(key)
      if (match) {
        page.data.orders[Number(match[1])][match[2]] = patch[key]
        return
      }
      page.data[key] = patch[key]
    })
  }
  return { page, storage, log, requests }
}

const listResponse = (orders) => ({ errno: 0, data: { list: orders } })

test('取消口径完全来自服务端：已接单配送单（无取餐码）也能取消并提示审核', async () => {
  const fixture = createOrders({
    onGet: (requestPath) => requestPath === '/wx/order/list'
      ? listResponse([{
        id: 301, orderSn: 'S301', orderStatusText: '已付款', actualPrice: 12,
        canCancel: true, cancelMode: 'REVIEW', refundState: null,
        pickupState: 'ACCEPTED', pickupCode: null
      }])
      : listResponse([]),
    onPost: (requestPath) => requestPath === '/wx/order/cancel'
      ? { errno: 0, data: { action: 'REVIEW_PENDING' } }
      : { errno: 0, data: {} }
  })
  await fixture.page.load(true)
  await settle()
  const order = fixture.page.data.orders[0]
  assert.equal(order.canCancel, true, '已接单配送单必须可取消')
  assert.equal(order.cancelMode, 'REVIEW')

  fixture.page.onCancel({ currentTarget: { dataset: { index: 0 } } })
  assert.match(fixture.log.modal[0].content, /审核/)
  fixture.log.modal[0].success({ confirm: true })
  await settle()
  const cancel = fixture.requests.find((item) => item.path === '/wx/order/cancel')
  assert.ok(cancel, '应发出取消请求')
  assert.match(fixture.log.toast[0].title, /审核/)
  assert.equal(fixture.storage.has('jxc.cancelReq.301'), false, '明确回执后释放请求编号')
})

test('结果未知沿用原请求编号，明确拒绝后允许新编号（审核驳回后再申请）', async () => {
  let mode = 'network'
  const fixture = createOrders({
    onPost: (requestPath, data) => {
      if (requestPath !== '/wx/order/cancel') return { errno: 0, data: {} }
      if (mode === 'network') return { __reject: true }
      if (mode === 'reject') return { errno: 9022, errmsg: '订单状态已变化' }
      return { errno: 0, data: { action: 'AUTO_REFUND_FULL' } }
    }
  })
  const order = { id: 402, orderSn: 'S402', canCancel: true, cancelMode: 'AUTO_REFUND_FULL' }
  fixture.page.data.orders = [order]
  fixture.page.data.canceling = false

  fixture.page.doCancel(order)
  await settle()
  assert.equal(fixture.storage.get('jxc.cancelReq.402'), fixture.requests[0].data.requestId,
    '断网后必须保留原请求编号')
  assert.match(fixture.log.modal[0].title, /取消结果未知/)

  // 重试：沿用同一编号
  mode = 'ok'
  fixture.page.doCancel(order)
  await settle()
  assert.equal(fixture.requests[1].data.requestId, fixture.requests[0].data.requestId)
  assert.equal(fixture.storage.has('jxc.cancelReq.402'), false)

  // 新的合法操作（如审核驳回后）：旧编号已释放，必须换新编号
  fixture.page.doCancel(order)
  await settle()
  assert.notEqual(fixture.requests[2].data.requestId, fixture.requests[1].data.requestId)

  // 明确拒绝同样释放编号
  mode = 'reject'
  fixture.page.doCancel(order)
  await settle()
  assert.equal(fixture.storage.has('jxc.cancelReq.402'), false)
})

test('取消进行中重复点击不再发请求', async () => {
  let release
  const fixture = createOrders({
    onPost: (requestPath) => requestPath === '/wx/order/cancel'
      ? new Promise((resolve) => { release = resolve })
      : { errno: 0, data: {} }
  })
  const order = { id: 403, orderSn: 'S403', canCancel: true, cancelMode: 'UNPAID_CLOSE' }
  fixture.page.data.orders = [order]
  fixture.page.data.canceling = false

  fixture.page.doCancel(order)
  fixture.page.doCancel(order)
  release({ errno: 0, data: { action: 'CANCELLED_UNPAID' } })
  await settle()
  const cancels = fixture.requests.filter((item) => item.path === '/wx/order/cancel')
  assert.equal(cancels.length, 1)
})

test('待付款取消文案区分关单语义', () => {
  const fixture = createOrders()
  const order = { id: 404, orderSn: 'S404', canCancel: true, cancelMode: 'UNPAID_CLOSE' }
  fixture.page.data.orders = [order]
  fixture.page.onCancel({ currentTarget: { dataset: { index: 0 } } })
  assert.match(fixture.log.modal[0].content, /关闭/)
})

test('备餐中订单可登记取餐提醒，服务端确认后显示已订阅', async () => {
  const fixture = createOrders({
    onPost: (requestPath) => requestPath === '/wx/order/pickup-notify/subscribe'
      ? { errno: 0, data: { subscribed: true, duplicate: false, pickupState: 'ACCEPTED', notifyEnabled: true } }
      : { errno: 0, data: {} }
  })
  fixture.page.data.orders = [{ id: 501, orderSn: 'S501', pickupState: 'ACCEPTED', noticeState: '' }]
  fixture.page.onSubscribeNotice({ currentTarget: { dataset: { index: 0 } } })
  await settle()
  const register = fixture.requests.find((item) => item.path === '/wx/order/pickup-notify/subscribe')
  assert.ok(register, '应发出登记请求')
  assert.equal(fixture.log.subscribe.length, 0, '模板未配置时不弹微信授权')
  assert.equal(fixture.page.data.orders[0].noticeState, 'SUBSCRIBED')
})

test('备好先于登记完成时提示刷新并回读列表', async () => {
  const fixture = createOrders({
    onPost: (requestPath) => requestPath === '/wx/order/pickup-notify/subscribe'
      ? { errno: 0, data: { subscribed: false, pickupState: 'READY', notifyEnabled: true } }
      : { errno: 0, data: {} }
  })
  fixture.page.data.orders = [{ id: 502, orderSn: 'S502', pickupState: 'ACCEPTED', noticeState: '' }]
  fixture.page.onSubscribeNotice({ currentTarget: { dataset: { index: 0 } } })
  await settle()
  assert.match(fixture.log.toast[0].title, /备好/)
  assert.ok(fixture.log.listLoads >= 1, '登记返回 READY 后必须回读服务端状态')
  assert.equal(fixture.page.data.orders.length, 0, '回读后订单列表被服务端数据刷新')
})

test('登记失败回到未订阅态，可重试且不重复请求授权', async () => {
  let fail = true
  const fixture = createOrders({
    onPost: (requestPath) => requestPath === '/wx/order/pickup-notify/subscribe'
      ? (fail ? { errno: 9022, errmsg: '商家尚未接单' } : { errno: 0, data: { subscribed: true, pickupState: 'ACCEPTED' } })
      : { errno: 0, data: {} }
  })
  fixture.page.data.orders = [{ id: 503, orderSn: 'S503', pickupState: 'ACCEPTED', noticeState: '' }]
  fixture.page.onSubscribeNotice({ currentTarget: { dataset: { index: 0 } } })
  await settle()
  assert.equal(fixture.page.data.orders[0].noticeState, '')

  fail = false
  fixture.page.onSubscribeNotice({ currentTarget: { dataset: { index: 0 } } })
  await settle()
  assert.equal(fixture.page.data.orders[0].noticeState, 'SUBSCRIBED')
  assert.equal(fixture.log.subscribe.length, 0, '重试登记不得重复请求微信授权')
})

test('配置模板后会请求微信一次性订阅授权', async () => {
  const fixture = createOrders({
    templateId: 'TMPL-X',
    onPost: (requestPath) => requestPath === '/wx/order/pickup-notify/subscribe'
      ? { errno: 0, data: { subscribed: true, pickupState: 'ACCEPTED' } }
      : { errno: 0, data: {} }
  })
  fixture.page.data.orders = [{ id: 504, orderSn: 'S504', pickupState: 'ACCEPTED', noticeState: '' }]
  fixture.page.onSubscribeNotice({ currentTarget: { dataset: { index: 0 } } })
  await settle()
  assert.equal(fixture.log.subscribe.length, 1)
  assert.equal(fixture.log.subscribe[0].tmplIds[0], 'TMPL-X')
  assert.equal(fixture.page.data.orders[0].noticeState, 'SUBSCRIBED')
})

test('取餐提醒入口只出现在已接单未备好且无退款流程的订单上', async () => {
  const fixture = createOrders({
    onGet: (requestPath) => requestPath === '/wx/order/list'
      ? listResponse([
        // 备餐中：正常可订阅
        { id: 601, orderSn: 'S601', orderStatusText: '已付款', canCancel: true, cancelMode: 'REVIEW',
          pickupState: 'ACCEPTED', pickupCode: '111111', refundState: null },
        // 已接单后申请取消：履约记录仍是 ACCEPTED，但已进入退款流程，不得再登记
        { id: 602, orderSn: 'S602', orderStatusText: '订单取消，退款中', canCancel: false, cancelMode: null,
          pickupState: 'ACCEPTED', pickupCode: '222222', refundState: 'REVIEW_PENDING' },
        // 已退款：不得再出现入口
        { id: 603, orderSn: 'S603', orderStatusText: '已退款', canCancel: false,
          pickupState: 'ACCEPTED', refundState: 'REFUNDED' },
        // 备好：登记已截止
        { id: 604, orderSn: 'S604', orderStatusText: '已付款', canCancel: true,
          pickupState: 'READY', pickupCode: '333333', refundState: null },
        // 待付款：不得提示可以取餐，也不给订阅入口
        { id: 605, orderSn: 'S605', orderStatusText: '未付款', canCancel: true,
          pickupState: null, refundState: null }
      ])
      : listResponse([])
  })
  await fixture.page.load(true)
  await settle()
  const byId = {}
  fixture.page.data.orders.forEach((order) => { byId[order.id] = order })

  assert.equal(byId[601].canSubscribe, true, '备餐中可登记取餐提醒')
  assert.equal(byId[602].canSubscribe, false, '已申请取消的订单不得再显示提醒入口')
  assert.equal(byId[603].canSubscribe, false, '已退款订单不得显示提醒入口')
  assert.equal(byId[604].canSubscribe, false, '备好后不再接受登记')
  assert.equal(byId[605].canSubscribe, false, '待付款订单不得出现取餐相关入口')
  assert.equal(byId[605].pickupState, '', '待付款订单不提示可以取餐')
})

test('订单类型筛选向服务端请求，切换后忽略迟到响应并重新分页', async () => {
  const queries = []
  let resolvePickup
  const { page } = createOrders({
    onGet: (_path, query) => {
      queries.push(query)
      if (query.mode === 'pickup') return new Promise((resolve) => { resolvePickup = resolve })
      if (query.mode === 'delivery') {
        return { errno: 0, data: { list: [{ id: 20 + query.page }], pages: 2 } }
      }
      return listResponse([{ id: 10 }])
    }
  })
  const tap = (index) => page.switchTab({ detail: { name: page.data.tabs[index].id, index } })
  const pickup = tap(1)
  await tap(2)
  resolvePickup(listResponse([{ id: 11 }]))
  await pickup
  assert.equal(page.data.activeTab, 'delivery')
  assert.equal(page.data.orders[0].id, 21)
  page.onReachBottom()
  await settle()
  assert.deepEqual(Array.from(page.data.orders, (order) => order.id), [21, 22])
  assert.equal(page.data.finished, true)
  await tap(0)
  assert.equal(page.data.orders[0].id, 10)
  assert.deepEqual(queries.map(({ mode, page }) => [mode, page]), [
    ['pickup', 1], ['delivery', 1], ['delivery', 2], [undefined, 1]
  ])
})

test('自取码跟随履约，部分退款后仍可展示并确认取餐', async () => {
  const { page, log, requests } = createOrders({
    onGet: () => listResponse([
      { id: 81, pickupState: 'READY', pickupCode: '010001', showPickupCode: true, canConfirmPickup: true, refundState: 'REFUNDED' },
      { id: 82, pickupState: 'READY', pickupCode: '010002', showPickupCode: false, refundState: 'REFUNDED' },
      { id: 83, orderStatusText: '配送中' }
    ])
  })
  await page.load(true)
  assert.equal(page.data.orders[0].pickupCode, '010001')
  assert.equal(page.data.orders[0].showPickupCode, true)
  assert.equal(page.data.orders[1].showPickupCode, false)
  assert.equal(page.data.orders[2].showPickupCode, false)

  page.onConfirmPickup({ currentTarget: { dataset: { index: 1 } } })
  assert.equal(log.modal.length, 0)
  page.onConfirmPickup({ currentTarget: { dataset: { index: 0 } } })
  log.modal[0].success({ confirm: true })
  await settle()
  assert.equal(requests[0].path, '/wx/order/pickup/confirm')
  assert.equal(requests[0].data.orderId, 81)
})

test('操作面板在订单刷新后仍按原订单及最新权限处理', () => {
  const { page, log } = createOrders()
  const order = { id: 31, canCancel: true, cancelMode: 'REVIEW' }
  page.setData({ orders: [order] })
  page.showMore({ currentTarget: { dataset: { id: 31 } } })
  assert.equal(page.data.moreActions[0].name, '申请退款')
  page.setData({ orders: [{ id: 32, canCancel: true }, order] })
  page.selectMore({ detail: { key: 'cancel' } })
  assert.equal(log.modal[0].title, '申请退款')
  order.canCancel = false
  page.selectMore({ detail: { key: 'cancel' } })
  assert.equal(log.modal.length, 1)
  page.closeMore()
  assert.equal(page.data.moreOrderId, null)
})
