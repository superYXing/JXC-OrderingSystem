Component({
  properties: {
    title: String,
    styleMode: String,
    back: { type: Boolean, value: true },
    fallback: { type: String, value: '/pages/home/index' }
  },

  data: { statusHeight: 20, barHeight: 44 },

  lifetimes: {
    attached() {
      const rect = wx.getMenuButtonBoundingClientRect()
      const window = typeof wx.getWindowInfo === 'function' ? wx.getWindowInfo() : wx.getSystemInfoSync()
      const statusHeight = window.statusBarHeight || 20
      const spacing = Math.max(0, rect.top - statusHeight)
      const barHeight = rect.height > 0 ? rect.height + spacing * 2 + 3 : 44
      this.setData({ statusHeight, barHeight })
    }
  },

  methods: {
    goBack() {
      const fallback = () => wx.switchTab({ url: this.properties.fallback })
      if (getCurrentPages().length > 1) wx.navigateBack({ fail: fallback })
      else fallback()
    }
  }
})
