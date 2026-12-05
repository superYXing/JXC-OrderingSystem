const CHILI_GOODS_SN = 'JXC-COND-CHILI'
const CHILI_LIMIT = 5

function confirmAdd(wx, chili, cutEnabled) {
  if (!chili && !cutEnabled) return Promise.resolve({})
  return new Promise((resolve) => wx.showModal({
    title: chili ? '是否需要辣椒面（免费）' : '是否需要切开（免费服务）',
    content: chili ? '每单最多 5 包' : '',
    confirmText: chili ? '要' : '是',
    cancelText: chili ? '不要' : '否',
    success: ({ confirm, cancel }) => {
      if (chili) return resolve(confirm ? {} : null)
      resolve(confirm ? { cutRequested: true } : cancel ? { cutRequested: false } : null)
    },
    fail: () => resolve(null)
  }))
}

function cutLabel(line) {
  if (line.cutLabel) return line.cutLabel
  const specs = line.specifications || []
  return Array.isArray(specs) ? specs.find(spec => spec === '切开：是' || spec === '切开：否') || '' : ''
}

function selectOne(wx, items, labels) {
  if (items.length <= 1) return Promise.resolve(items[0] || null)
  return new Promise((resolve) => wx.showActionSheet({
    itemList: labels,
    success: ({ tapIndex }) => resolve(items[tapIndex] || null),
    fail: () => resolve(null)
  }))
}

function selectCartLine(wx, lines) {
  return selectOne(wx, lines, lines.map(line => (cutLabel(line) || '未选切开') + ' × ' + line.number))
}

module.exports = { CHILI_GOODS_SN, CHILI_LIMIT, confirmAdd, cutLabel, selectOne, selectCartLine }
