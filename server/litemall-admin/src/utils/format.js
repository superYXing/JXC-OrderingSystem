/** 展示层格式化：金额、时间、订单状态文案。状态码与 OrderUtil 一致，文案按本店业务口径。 */

export function money(value) {
  const num = Number(value)
  return isFinite(num) ? num.toFixed(2) : '0.00'
}

export function dateTime(value) {
  if (!value) return ''
  const text = String(value).replace('T', ' ')
  return text.slice(0, 16)
}

export function timeOnly(value) {
  const text = dateTime(value)
  return text.slice(11, 16)
}

/** 订单状态码与历史订单的通用文案。 */
const STATUS = {
  101: { label: '未付款', tone: 'unpaid' },
  102: { label: '已取消', tone: 'cancel' },
  103: { label: '已取消', tone: 'cancel' },
  201: { label: '已付款', tone: 'pending' },
  202: { label: '退款中', tone: 'issue' },
  203: { label: '已退款', tone: 'cancel' },
  301: { label: '配送中', tone: 'shipping' },
  401: { label: '已完成', tone: 'done' },
  402: { label: '已完成', tone: 'done' }
}

export function orderStatus(code, mode, state) {
  if (code === 201) {
    if (state === 'ACCEPTED') return { label: '备餐中', tone: 'pending' }
    if (mode === 'PICKUP' && state === 'READY') return { label: '待取餐', tone: 'pending' }
    if (mode === 'DELIVERY') {
      return state === 'READY'
        ? { label: '待送达', tone: 'shipping' }
        : { label: '待安排配送', tone: 'pending' }
    }
  }
  return STATUS[code] || { label: '未知状态(' + code + ')', tone: 'issue' }
}

/** 会员状态文案 */
export const MEMBER_STATUS = {
  NORMAL: '普通用户',
  ACTIVE: '有效会员',
  DISABLED: '已停用',
  EXPIRED: '已到期'
}

export const MEMBER_SOURCE = {
  ADMIN: '后台开通',
  CODE: '激活码',
  SHARED: '共享码'
}
