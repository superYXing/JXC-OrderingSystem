// 本项目后端地址：本地开发指向隔离环境；正式环境改成云托管域名后再上传。
// 注意：正式域名必须 HTTPS 并在微信后台配置 request 合法域名；本地调试用 127.0.0.1 且关闭域名校验。
module.exports = {
  version: '1.0.2',
  note: 'XXing 1113 配置云托管，支持预览',
  // 保留空值：不再连接上游 API 工厂（apifm）演示环境
  subDomain: '',
  merchantId: 0,
  customerServiceType: 'QW',
  // 后端地址：微信云托管服务 springboot-y1m0（环境 prod-d0gxaqao2e667d762）。
  // 该域名由腾讯云持有、无需自行备案，已加入「request 合法域名」；
  // 本地调试时改回 http://127.0.0.1:18080 并在开发者工具里关闭域名校验。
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
    hours: '09:30 - 18:00'
  }
}
