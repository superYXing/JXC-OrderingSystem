import request from '@/utils/request'

export const PENDING_ORDER_CODES = [201, 301]
export const ORDER_REFRESH = Symbol('order refresh')

export async function orderWorkQueue(params) {
  try {
    return await request.get('/order/work-queue', { params })
  } catch (error) {
    if (error.status !== 404 && error.code !== 502) throw error
    const data = await listOrders({ ...params, page: 1, limit: 1, orderStatusArray: PENDING_ORDER_CODES })
    return { pending: data.total || 0 }
  }
}

/** 订单列表：orderStatusArray 由页面把页签映射成真实状态码后传入。 */
export function listOrders(params) {
  return request({ url: '/order/list', method: 'get', params })
}

export function orderDetail(id) {
  return request({ url: '/order/detail', method: 'get', params: { id } })
}

export function refundOrder(data) {
  return request({ url: '/order/refund', method: 'post', data })
}

// ---------------- O4/O5 商家履约与资金动作（/admin/jxc/order/*） ----------------

export function jxcDetail(orderId) {
  return request({ url: '/jxc/order/detail', method: 'get', params: { orderId } })
}

export function jxcAccept(data) {
  return request({ url: '/jxc/order/accept', method: 'post', data })
}

export function jxcReady(data) {
  return request({ url: '/jxc/order/ready', method: 'post', data })
}

export function jxcCompletePickup(data) {
  return request({ url: '/jxc/order/completePickup', method: 'post', data })
}

export function jxcCompleteDelivery(data) {
  return request({ url: '/jxc/order/complete-delivery', method: 'post', data })
}

export function jxcReject(data) {
  return request({ url: '/jxc/order/reject', method: 'post', data })
}

export function jxcRefundReview(data) {
  return request({ url: '/jxc/order/refund-review', method: 'post', data })
}

export function jxcConvertPickup(data) {
  return request({ url: '/jxc/order/convert-pickup', method: 'post', data })
}

export function jxcReprint(data) {
  return request({ url: '/jxc/order/reprint', method: 'post', data })
}

export function jxcResolveUnknownPrint(data) {
  return request({ url: '/jxc/order/resolve-unknown-print', method: 'post', data })
}
