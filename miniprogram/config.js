// 本地开发者工具与正式版共用同一个云托管服务。
module.exports = {
  version: '1.0.4',
  note: '2026-11-23 云托管真实支付版',
  // 保留空值：不再连接上游 API 工厂（apifm）演示环境
  subDomain: '',
  merchantId: 0,
  customerServiceType: 'QW',
  // 后端地址：微信云托管服务 springboot-y1m0（环境 prod-d0gxaqao2e667d762）。
  apiBaseUrl: 'https://springboot-y1m0-346826-8-1531473053.sh.run.tcloudbase.com',
  // 云托管内部链路（wx.cloud.callContainer）：走微信私有协议，不需要配合法域名。
  // 为什么必须用它：公众平台拒绝把云托管默认域名（*.sh.run.tcloudbase.com）加进正式环境的
  // request 合法域名，提示「云托管域名仅用作测试使用，不可用在正式环境下，请修改」。
  // 请求走向：callContainer 优先 → 失败自动回落 HTTPS（apiBaseUrl），保证开发版不会整体打不开。
  // fallbackToHttp=false 可关闭回落，用于确认云托管链路是否真的生效。
  cloud: {
    enabled: true,
    env: 'prod-d0gxaqao2e667d762',
    service: 'springboot-y1m0',
    fallbackToHttp: true
  },
  // 门店位置：只写地址文本时点单页只提示地址；核实 gcj02 坐标后补
  // latitude / longitude（number），才会用 wx.openLocation 打开微信地图。
  // 「可以取餐」一次性订阅提醒：模板 ID 由主 Codex/商家在微信公众平台核对后填入。
  // 为空时小程序不弹微信授权，仅登记服务端意向；正式发送由服务端配置决定（保持关闭）。
  notify: {
    pickupTemplateId: ''
  },
  shop: {
    name: '津乡厨熟食·熏肉铺子',
    address: '宝坻区政远路菜市场',
    latitude: 39.701217,
    longitude: 117.294094,
    hours: '09:30 - 18:00'
  }
}
