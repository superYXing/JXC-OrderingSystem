const fs = require('node:fs')
const path = require('node:path')

const versionSource = path.join(__dirname, '../node_modules/@vant/weapp/dist/common/version.js')
const upstream = '        systemInfo = wx.getSystemInfoSync();'
const patched = [
  '        if (typeof wx.getAppBaseInfo === "function" &&',
  '            typeof wx.getDeviceInfo === "function" &&',
  '            typeof wx.getWindowInfo === "function") {',
  '            systemInfo = Object.assign({}, wx.getAppBaseInfo(), wx.getDeviceInfo(), wx.getWindowInfo());',
  '        } else {',
  '            systemInfo = wx.getSystemInfoSync();',
  '        }'
].join('\n')
const original = fs.readFileSync(versionSource, 'utf8')
if (!original.includes('typeof wx.getAppBaseInfo')) {
  if (!original.includes(upstream)) throw new Error('Unexpected Vant version.js. Recheck the compatibility patch.')
  fs.writeFileSync(versionSource, original.replace(upstream, patched))
}
