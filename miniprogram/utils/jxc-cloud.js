const { cloud } = require('../config.js')

let initialized = false

function ensureCloudInitialized() {
  if (!initialized) {
    wx.cloud.init({ env: cloud.env, traceUser: false })
    initialized = true
  }
}

module.exports = { ensureCloudInitialized }
