import http from 'k6/http'
import { check, fail } from 'k6'
import { textSummary } from 'https://jslib.k6.io/k6-summary/0.1.0/index.js'

const base = 'http://jxc-k6-a-1119:18080'
export const options = {
  vus: 1,
  iterations: 1,
  thresholds: { checks: ['rate==1'] },
  summaryTrendStats: ['med', 'p(95)', 'max']
}

function request(name, path, payload, token, validate, admin = false) {
  const headers = { 'content-type': 'application/json' }
  if (token) headers[admin ? 'X-Litemall-Admin-Token' : 'X-Litemall-Token'] = token
  const params = { headers, tags: { name }, timeout: '10s' }
  const response = payload === null
    ? http.get(base + path, params)
    : http.post(base + path, JSON.stringify(payload), params)
  let body = {}
  try { body = response.json() || {} } catch (_) { /* The check below reports invalid JSON. */ }
  const passed = check(response, { [name]: () => response.status === 200 && validate(body) })
  if (!passed) fail(name + ' returned HTTP ' + response.status + ', errno ' + body.errno)
  return body.data
}

const ok = (body) => body.errno === 0
const withData = (valid) => (body) => ok(body) && !!body.data && valid(body.data)

export default function () {
  const run = 'k6-' + Date.now()
  request('Guest order list requires login', '/wx/order/list', null, '', (body) => body.errno === 501)
  request('Categories have data', '/wx/catalog/getfirstcategory', null, '', withData((data) => data.length > 0))
  request('Menu has listings', '/wx/goods/list?limit=50', null, '', withData((data) => data.list.length > 0))
  request('Product has the expected SKU', '/wx/goods/detail?id=2100001', null, '',
    withData((data) => data.productList.some((sku) => sku.id === 2200001 && sku.number > 0)))
  const user = request('Local customer login', '/wx/auth/login_by_weixin', {
    code: 'isolated-k6',
    userInfo: { nickName: 'k6 fixture', avatarUrl: '', gender: 0 }
  }, '', withData((data) => !!data.token)).token
  const admin = request('Local shop owner login', '/admin/auth/login', {
    username: __ENV.TEST_ADMIN_USER, password: __ENV.TEST_ADMIN_PASSWORD
  }, '', withData((data) => !!data.token)).token

  function submit(label, mode = 'pickup') {
    request(label + ': add to cart', '/wx/cart/add', { goodsId: 2100001, productId: 2200001, number: 1 }, user, ok)
    const checkout = request(label + ': checkout totals', '/wx/order/checkout?mode=pickup', null, user,
      withData((data) => data.lines.length === 1 && data.payableFen === 3290 && data.freightFen === 0))
    const command = {
      submitKey: run + '-' + label, mode, contactPhone: '13000000000',
      cartIds: checkout.lines.map((line) => line.cartId)
    }
    if (mode === 'delivery') {
      command.addressId = request('Save delivery address', '/wx/address/save', {
        name: 'k6 fixture', tel: '13000000000', province: '天津市', city: '天津市', county: '宝坻区',
        areaCode: '120115', addressDetail: '测试路1号', isDefault: true
      }, user, (body) => ok(body) && Number(body.data) > 0)
      command.quoteId = request('Delivery quote', '/wx/order/delivery/quote', {
        addressId: command.addressId, cartIds: command.cartIds
      }, user, withData((data) => typeof data.quoteId === 'string' && data.quoteId.length > 0 && data.freightFen > 0)).quoteId
    }
    const order = request(label + ': submit', '/wx/order/submit', command, user,
      withData((data) => data.orderId > 0)).orderId
    if (label === 'pickup') {
      request('Resubmit returns the same order', '/wx/order/submit', command, user,
        withData((data) => data.orderId === order))
    }
    return order
  }

  function pay(label, orderId) {
    const intent = request(label + ': payment intent', '/wx/order/pay/intent', { orderId }, user,
      withData((data) => !!data.paySn))
    request(label + ': simulated payment', '/wx/order/pay/confirm', {
      paySn: intent.paySn, requestId: run + '-pay-' + orderId
    }, user, ok)
  }

  function accept(label, orderId) {
    return request(label + ': shop accepts', '/admin/jxc/order/accept', { orderId, requestId: run + '-accept-' + orderId },
      admin, withData((data) => data.version >= 0 && (label === 'delivery' || /^\d{6}$/.test(data.pickupCode))), true)
  }

  function cancel(label, orderId, action) {
    request(label + ': cancel', '/wx/order/cancel', {
      orderId, requestId: run + '-cancel-' + orderId, reason: 'k6 isolated fixture'
    }, user, withData((data) => data.action === action))
  }

  const pickup = submit('pickup')
  pay('pickup', pickup)
  const accepted = accept('pickup', pickup)
  request('Pickup marked ready', '/admin/jxc/order/ready', {
    orderId: pickup, version: accepted.version, requestId: run + '-ready'
  }, admin, ok, true)
  request('Customer confirms pickup', '/wx/order/pickup/confirm', { orderId: pickup }, user, ok)
  request('Completed pickup cannot be canceled online', '/wx/order/cancel', {
    orderId: pickup, requestId: run + '-completed'
  }, user, (body) => Number.isInteger(body.errno) && body.errno !== 0)

  const unpaid = submit('unpaid')
  cancel('unpaid', unpaid, 'CANCELLED_UNPAID')

  const auto = submit('automatic refund')
  pay('automatic refund', auto)
  cancel('automatic refund', auto, 'AUTO_REFUND_FULL')

  const delivery = submit('delivery', 'delivery')
  pay('delivery', delivery)
  const deliveryAccepted = accept('delivery', delivery)
  request('Delivery marked ready', '/admin/jxc/order/ready', {
    orderId: delivery, version: deliveryAccepted.version, requestId: run + '-delivery-ready'
  }, admin, ok, true)
  cancel('accepted delivery', delivery, 'REVIEW_PENDING')
  request('Shop owner approves a partial refund and keeps delivery', '/admin/jxc/order/refund-review', {
    orderId: delivery, approve: true, keepFulfillment: true, amountFen: 100,
    requestId: run + '-review', reason: 'k6 isolated fixture'
  }, admin, withData((data) => data.action === 'REFUND_SUBMITTED'), true)
  request('Shop marks the delivery complete', '/admin/jxc/order/complete-delivery', {
    orderId: delivery
  }, admin, ok, true)
}

export function handleSummary(data) {
  return { stdout: textSummary(data, { enableColors: false }), '/results/api.json': JSON.stringify(data, null, 2) }
}
