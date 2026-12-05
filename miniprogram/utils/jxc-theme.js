const storageKey = 'jxc.fuwang'
const tabIcons = ['home', 'menu', 'orders', 'mine']
let appliedTabTheme
let ordersTabLabel

function syncTheme(page, wx, options = {}) {
  const fuwang = wx.getStorageSync(storageKey) === true
  if (!!page.data.fuwang !== fuwang) page.setData({ fuwang })
  if (options.native && typeof wx.setNavigationBarColor === 'function') {
    wx.setNavigationBarColor({
      frontColor: fuwang && !options.lightNavigation ? '#ffffff' : '#000000',
      backgroundColor: fuwang ? (options.lightNavigation ? '#faf5eb' : '#8e2017') : (options.classic || '#ffffff')
    })
  }
  if (options.title && typeof wx.setNavigationBarTitle === 'function') {
    wx.setNavigationBarTitle({ title: options.title[fuwang ? 0 : 1] })
  }
  if (options.tab && typeof wx.setTabBarStyle === 'function') {
    wx.setTabBarStyle({
      color: fuwang ? '#765e4c' : '#AAAAAA',
      selectedColor: fuwang ? '#9f2118' : '#111111',
      backgroundColor: fuwang ? '#fffbf3' : '#FFFFFF'
    })
  }
  if (options.tab && typeof wx.setTabBarItem === 'function') {
    if (appliedTabTheme !== fuwang) {
      appliedTabTheme = fuwang
      const folder = fuwang ? 'fuwang' : 'tab'
      tabIcons.forEach((name, index) => wx.setTabBarItem({
        index,
        iconPath: 'images/' + folder + '/' + name + '-off.png',
        selectedIconPath: 'images/' + folder + '/' + name + '-on.png'
      }))
    }
    const label = fuwang && page.route === 'pages/orders/index' ? '我的订单' : '订单'
    if (label !== ordersTabLabel) {
      ordersTabLabel = label
      wx.setTabBarItem({ index: 2, text: label })
    }
  }
  return fuwang
}

function setTheme(page, wx, fuwang) {
  wx.setStorageSync(storageKey, fuwang)
  return syncTheme(page, wx, { tab: true })
}

module.exports = { syncTheme, setTheme }
