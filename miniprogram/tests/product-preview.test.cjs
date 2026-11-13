const { test } = require('node:test')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const vm = require('node:vm')
const path = require('node:path')

const PAGE = path.join(__dirname, '../pages/product/index.js')
const PLACEHOLDER = '/images/goods-placeholder.png'

function fixture() {
  let page
  const log = { preview: [] }
  const context = vm.createContext({
    require: (name) => (name.indexOf('jxc-api') >= 0
      ? {
        baseUrl: () => 'http://127.0.0.1:18080',
        get: () => Promise.resolve({ errno: 0, data: {} }),
        post: () => Promise.resolve({ errno: 0, data: {} }),
        ensureLogin: () => Promise.resolve('token')
      }
      : { localizePreviewMedia: async (value) => value }),
    Page: (value) => { page = value },
    wx: { previewImage: (options) => log.preview.push(options) }
  })
  vm.runInContext(fs.readFileSync(PAGE, 'utf8'), context)
  page.setData = (value) => Object.assign(page.data, value)
  page.badGallery = {}
  return { page, log }
}

test('点轮播图打开当前图片，并可滑看其它可用图片', () => {
  const { page, log } = fixture()
  page.data.gallery = ['https://cdn.test/a.jpg', PLACEHOLDER, 'https://cdn.test/b.jpg']
  page.previewGallery({ currentTarget: { dataset: { index: 2 } } })
  assert.equal(log.preview.length, 1)
  assert.equal(log.preview[0].current, 'https://cdn.test/b.jpg')
  assert.deepEqual(Array.from(log.preview[0].urls), ['https://cdn.test/a.jpg', 'https://cdn.test/b.jpg'])
})

test('单击单图详情也能放大，占位图不参与预览', () => {
  const { page, log } = fixture()
  page.data.gallery = ['https://cdn.test/only.jpg']
  page.previewGallery({ currentTarget: { dataset: { index: 0 } } })
  assert.equal(log.preview.length, 1)
  assert.deepEqual(Array.from(log.preview[0].urls), ['https://cdn.test/only.jpg'])
})

test('当前图就是占位图时不弹查看器', () => {
  const { page, log } = fixture()
  page.data.gallery = [PLACEHOLDER]
  page.previewGallery({ currentTarget: { dataset: { index: 0 } } })
  assert.equal(log.preview.length, 0)
})

test('已知失败的图片从预览列表排除', () => {
  const { page, log } = fixture()
  page.data.gallery = ['https://cdn.test/a.jpg', 'https://cdn.test/broken.jpg']
  page.badGallery['https://cdn.test/broken.jpg'] = true
  page.previewGallery({ currentTarget: { dataset: { index: 0 } } })
  assert.deepEqual(Array.from(log.preview[0].urls), ['https://cdn.test/a.jpg'])
})
