Page({
  data: {
    // 本地预览开关：本页只在 local-preview 模式注册，production 不注册
    icons: ['shop-o', 'goods-collect-o', 'location-o', 'phone-o', 'clock-o', 'passed'],
    okImage: '/images/nav/home-on.png',
    brokenImage: '/images/not-exist-placeholder.png',
    longText: '老汤慢卤古法熏制的熟食在当天现做现卖，配送范围限宝坻城区，超出范围请联系门店确认。'
  },

  onLoad() {
    // 仅用于本地资源与组件能力确认，不发起任何网络请求
    console.log('[dev-preview] 组件资源预览页已加载')
  },

  onImageError(e) {
    console.log('[dev-preview] 图片加载失败（预期用于验证占位）：', e.detail)
  }
})
