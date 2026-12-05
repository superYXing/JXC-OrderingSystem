#!/usr/bin/env node
/**
 * 小程序配置与页面静态检查（不启动微信开发者工具）。
 *
 * 用途：在没有模拟器/真机的环境里，至少保证
 *   1) 底部四入口（首页 / 点单 / 订单 / 我的）顺序、页面注册与图标文件都在；
 *   2) 每个注册页面的 js/json/wxml/wxss 齐全；
 *   3) WXML 标签闭合、事件处理函数在页面 JS 里存在、用到的 vant 组件已声明；
 *   4) 页面引用的本地图片存在；
 *   5) 估算主包体积（注册页 + 引用资源 + 用到的 vant 组件）。
 *
 * 用法：node scripts/dev/check-miniprogram.js
 * 注意：通过只说明配置与静态引用正确，不代表视觉、真机或业务联调通过。
 */
const fs = require('fs')
const path = require('path')

const ROOT = path.join(__dirname, '..', '..', 'miniprogram')
const errors = []
const notes = []

const app = JSON.parse(fs.readFileSync(path.join(ROOT, 'app.json'), 'utf8'))
const base = JSON.parse(fs.readFileSync(path.join(ROOT, 'app.base.json'), 'utf8'))

for (const [name, config] of [['app.json', app], ['app.base.json', base]]) {
  if (config.lazyCodeLoading !== 'requiredComponents') errors.push(`${name}: 未启用组件按需注入`)
  if (Object.keys(config.usingComponents || {}).length) errors.push(`${name}: 请在具体页面声明组件，避免全局引入未使用组件`)
}

const EXPECTED_TABS = ['首页', '点单', '订单', '我的']
const tabs = (app.tabBar && app.tabBar.list) || []
if (tabs.map((t) => t.text).join('/') !== EXPECTED_TABS.join('/')) {
  errors.push(`tabBar 入口应为 ${EXPECTED_TABS.join('/')}，实际 ${tabs.map((t) => t.text).join('/')}`)
}
// 生成流程一致：从 app.base.json 重新生成时也必须带同样四入口
const baseTabs = (base.tabBar && base.tabBar.list) || []
if (baseTabs.map((t) => t.text).join('/') !== EXPECTED_TABS.join('/')) {
  errors.push('app.base.json 的 tabBar 与实际四入口不一致，重新生成会丢失入口')
}
for (const tab of tabs) {
  if (!app.pages.includes(tab.pagePath)) errors.push(`tabBar 页面未注册: ${tab.pagePath}`)
  if (!base.pages.includes(tab.pagePath)) errors.push(`app.base.json 未包含页面: ${tab.pagePath}`)
  for (const key of ['iconPath', 'selectedIconPath']) {
    if (!tab[key] || !fs.existsSync(path.join(ROOT, tab[key]))) {
      errors.push(`tabBar 图标缺失 ${tab.text}.${key}`)
    }
  }
}
if (app.pages[0] !== tabs[0].pagePath) errors.push(`启动页不是首页: ${app.pages[0]}`)

for (const page of app.pages) {
  for (const ext of ['.js', '.json', '.wxml', '.wxss']) {
    if (!fs.existsSync(path.join(ROOT, page + ext))) errors.push(`缺少文件 ${page}${ext}`)
  }
}

// 分包页面：文件齐全 + 页面必须在 app.json subPackages 注册
const subPackages = app.subPackages || app.subpackages || []
const subPages = []
for (const sub of subPackages) {
  for (const page of sub.pages || []) {
    const full = `${sub.root}/${page}`
    subPages.push({ full, root: sub.root, page })
    for (const ext of ['.js', '.json', '.wxml', '.wxss']) {
      if (!fs.existsSync(path.join(ROOT, full + ext))) errors.push(`缺少文件 ${full}${ext}`)
    }
  }
}

const VOID = new Set(['image', 'input', 'icon', 'import', 'include', 'wxs'])

function checkWxml(file) {
  const src = fs.readFileSync(file, 'utf8').replace(/<!--[\s\S]*?-->/g, '')
  const stack = []
  const re = /<(\/?)([a-zA-Z][\w-]*)((?:"[^"]*"|'[^']*'|[^>"'])*?)(\/?)>/g
  let m
  while ((m = re.exec(src))) {
    const [, close, tag, , selfClose] = m
    if (selfClose || VOID.has(tag)) continue
    if (close) {
      const top = stack.pop()
      if (top !== tag) errors.push(`${file}: 标签不匹配 </${tag}> 对应 <${top}>`)
      continue
    }
    stack.push(tag)
  }
  if (stack.length) errors.push(`${file}: 未闭合标签 ${stack.join(',')}`)
  return src
}

const VANT_PATH = /^@vant\/weapp\/[\w-]+\/index$/

const ALL_PAGES = [...app.pages, ...subPages.map((p) => p.full)]

for (const page of ALL_PAGES) {
  const wxmlPath = path.join(ROOT, page + '.wxml')
  if (!fs.existsSync(wxmlPath)) continue
  const wxml = checkWxml(wxmlPath)
  const js = fs.readFileSync(path.join(ROOT, page + '.js'), 'utf8')
  const cfg = JSON.parse(fs.readFileSync(path.join(ROOT, page + '.json'), 'utf8'))
  const using = cfg.usingComponents || {}
  for (const tag of Object.keys(using)) {
    if (!new RegExp(`<${tag}(?:\\s|>|/)`).test(wxml)) errors.push(`${page}: 声明了未使用组件 ${tag}`)
  }

  const handlers = [...wxml.matchAll(/\b(?:bind|catch)[:\w-]*="([A-Za-z_$][\w$]*)"/g)].map((x) => x[1])
  for (const handler of new Set(handlers)) {
    const declared = new RegExp(`(^|[\\s,{])${handler}\\s*[:(]`, 'm').test(js)
    if (!declared) errors.push(`${page}: 事件处理函数未定义 ${handler}`)
  }

  for (const tag of new Set([...wxml.matchAll(/<(van-[a-z-]+)/g)].map((x) => x[1]))) {
    if (!using[tag]) errors.push(`${page}: 未在 json 声明组件 ${tag}`)
    else if (!VANT_PATH.test(using[tag])) errors.push(`${page}: 组件路径异常 ${tag} -> ${using[tag]}`)
  }

  for (const src of [...wxml.matchAll(/src="(\/images\/[\w\-./]+)"/g)].map((x) => x[1])) {
    if (!fs.existsSync(path.join(ROOT, src.replace(/^\//, '')))) errors.push(`${page}: 图片不存在 ${src}`)
  }
}

function dirSize(dir) {
  if (!fs.existsSync(dir)) return 0
  let total = 0
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    if (entry.name === 'node_modules') continue
    const p = path.join(dir, entry.name)
    total += entry.isDirectory() ? dirSize(p) : fs.statSync(p).size
  }
  return total
}

let mediaBytes = 0
function checkMedia(dir) {
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    if (['node_modules', 'miniprogram_npm', '.git'].includes(entry.name)) continue
    const file = path.join(dir, entry.name)
    if (entry.isDirectory()) checkMedia(file)
    else if (/\.(png|jpe?g|webp|gif|mp3|wav|mp4|aac|m4a)$/i.test(entry.name)) {
      const bytes = fs.statSync(file).size
      mediaBytes += bytes
      if (bytes > 200 * 1024) errors.push(`图片/音视频资源超过200KB: ${path.relative(ROOT, file)}`)
    }
  }
}
checkMedia(ROOT)
notes.push(`代码目录图片/音视频合计 ${(mediaBytes / 1024).toFixed(1)} KB / 200 KB（不含依赖源码）`)
if (mediaBytes > 200 * 1024) errors.push('代码目录图片/音视频总量超过200KB，请清理未使用资源或优化编码')

let pack = 0
const add = (p) => { if (fs.existsSync(p)) pack += fs.statSync(p).size }
for (const f of ['app.js', 'app.json', 'app.wxss', 'config.js', 'sitemap.json']) add(path.join(ROOT, f))
for (const page of app.pages) {
  for (const ext of ['.js', '.json', '.wxml', '.wxss']) add(path.join(ROOT, page + ext))
}
const usedVant = new Set()
for (const page of ALL_PAGES) {
  const cfgPath = path.join(ROOT, page + '.json')
  if (!fs.existsSync(cfgPath)) continue
  const cfg = JSON.parse(fs.readFileSync(cfgPath, 'utf8'))
  Object.values(cfg.usingComponents || {}).forEach((v) => {
    const m = /(@vant\/weapp\/[\w-]+)/.exec(v)
    if (m) usedVant.add(m[1])
  })
}
usedVant.forEach((v) => { pack += dirSize(path.join(ROOT, 'miniprogram_npm', v)) })
for (const f of ['home-poster.webp', 'service-card.webp', 'goods-placeholder.png', 'service-qr.png', 'jxc-little-chef.webp']) add(path.join(ROOT, 'images', f))
for (const f of fs.readdirSync(path.join(ROOT, 'images', 'fuwang'))) add(path.join(ROOT, 'images', 'fuwang', f))
pack += dirSize(path.join(ROOT, 'images/tab'))
pack += dirSize(path.join(ROOT, 'utils')) + dirSize(path.join(ROOT, 'i18n'))

notes.push(`注册页面 ${app.pages.length + subPages.length} 个（主包 ${app.pages.length} + 分包 ${subPages.length}），四入口检查通过`)
notes.push(`估算主包 ${(pack / 1024).toFixed(1)} KB / 2048 KB（注册页 + 引用资源 + 用到的 vant 组件）`)
if (pack > 2 * 1024 * 1024) errors.push('估算主包超过 2MB')

// 分包体积：整个分包目录（含 vendor SDK），单分包上限 2MB
for (const sub of subPackages) {
  const size = dirSize(path.join(ROOT, sub.root))
  notes.push(`分包 ${sub.root} ${(size / 1024).toFixed(1)} KB / 2048 KB`)
  if (size > 2 * 1024 * 1024) errors.push(`分包 ${sub.root} 超过 2MB`)
}

notes.forEach((n) => console.log('·', n))
if (errors.length) {
  console.error('\n发现问题：')
  errors.forEach((e) => console.error(' ✗', e))
  process.exit(1)
}
console.log('静态检查通过（不代表模拟器/真机视觉与业务联调通过）')
