const primaryShop = require('../config').shop

const DEFAULT_STORE = 'zhengyuan'
const AUTO_SWITCH_BY_LOCATION = false

const stores = [
  { ...primaryShop, code: DEFAULT_STORE, branchName: '宝坻政远路店', shortName: '政远路店' },
  {
    code: 'haibin',
    name: primaryShop.name,
    branchName: '海滨便民菜市场店',
    shortName: '海滨路店',
    latitude: 39.731051,
    longitude: 117.325968,
    address: '宝坻区城关镇（一中十字路口）海滨便民菜市场'
  }
]

function getStore(code) {
  return stores.find(store => store.code === code) || stores[0]
}

function validPosition(point) {
  return !!point && Number.isFinite(point.latitude) && Number.isFinite(point.longitude)
    && Math.abs(point.latitude) <= 90 && Math.abs(point.longitude) <= 180
    && (point.latitude !== 0 || point.longitude !== 0)
}

function straightLineDistance(from, to) {
  const radians = Math.PI / 180
  const deltaLatitude = (to.latitude - from.latitude) * radians
  const deltaLongitude = (to.longitude - from.longitude) * radians
  const haversine = Math.sin(deltaLatitude / 2) ** 2
    + Math.cos(from.latitude * radians) * Math.cos(to.latitude * radians)
    * Math.sin(deltaLongitude / 2) ** 2
  return 6371000 * 2 * Math.asin(Math.sqrt(Math.min(1, haversine)))
}

async function selectedStore(positionProvider) {
  if (!AUTO_SWITCH_BY_LOCATION || !stores.every(validPosition)) return getStore(DEFAULT_STORE)
  const position = await positionProvider()
  if (!validPosition(position)) return stores[0]
  return stores.reduce((nearest, candidate) =>
    straightLineDistance(position, candidate) < straightLineDistance(position, nearest) ? candidate : nearest)
}

function openStoreMap(wx, shop) {
  if (!validPosition(shop)) {
    wx.showModal({
      title: shop.branchName,
      content: shop.address,
      confirmText: '复制地址',
      success: result => {
        if (result.confirm) wx.setClipboardData({ data: shop.address })
      }
    })
    return
  }
  wx.openLocation({
    latitude: shop.latitude,
    longitude: shop.longitude,
    name: shop.branchName,
    address: shop.address,
    scale: 18,
    fail: () => wx.showToast({ title: '暂时无法打开微信地图', icon: 'none' })
  })
}

module.exports = { DEFAULT_STORE, stores, getStore, selectedStore, openStoreMap, validPosition, straightLineDistance }
