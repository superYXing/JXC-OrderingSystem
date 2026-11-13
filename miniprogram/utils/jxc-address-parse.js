/**
 * 地址智能粘贴映射逻辑（M3 切片，纯函数，可被 Node 测试直接 require）。
 *
 * 字段白名单（设计稿 §3.3）：识别结果只允许回填收货所需字段，
 * isDefault 永不来自识别；邮箱/身份证/邮编等一律丢弃。
 */
const MOBILE_RE = /^1\d{10}$/

// 白名单净化（A-07）：身份证/邮箱不进入任何表单字段
const ID_CARD_RE = /\d{17}[\dXx]|\d{15}/g
const EMAIL_RE = /[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/g
const CONTACT_LABEL_RE = /(?:收货人姓名|收件人姓名|收货人|收件人|联系人|姓名|手机号码|联系电话|手机号|手机|电话|收货地址|详细地址|地址)\s*[：:]/g
const CONTACT_PHONE_RE = /(^|[^\d])((?:\+?86[ \t-]?)?1[3-9]\d(?:[ \t-]?\d){8})(?!\d)/g

function cleanDetail(value) {
  return value.replace(EMAIL_RE, '').replace(ID_CARD_RE, '').replace(/\s+/g, ' ').trim()
}

function splitCompactContact(text) {
  // 只拆分「楼栋/门牌标记 + 房号 + 手机号 + 姓名」的连续写法。
  const match = text.match(/^([^\r\n]+(?:号楼|单元|门牌号|门牌|门|栋|座)[ \t]*\d{1,6})(1[3-9]\d{9})[ \t,，;；]*([\u3400-\u9fff·]{2,16})$/)
  return match ? { address: cleanDetail(match[1]), tel: match[2], name: match[3] } : null
}

// SDK 只有匹配到行政区划才返回候选。短地址和纯联系人文本仍可回填已识别字段。
function partialContact(sourceText) {
  const text = (sourceText || '').replace(EMAIL_RE, ' ').replace(ID_CARD_RE, ' ').trim()
  const fields = text.split(CONTACT_LABEL_RE)
  const labels = text.match(CONTACT_LABEL_RE) || []
  const phoneMatches = Array.from(text.matchAll(CONTACT_PHONE_RE), match => match[2])
  const phones = new Set(phoneMatches.map(phone => phone.replace(/\D/g, '').slice(-11)))
  const tel = phones.size === 1 ? phones.values().next().value : ''
  let name = ''
  let addressDetail = ''
  labels.forEach((label, index) => {
    const value = fields[index + 1].trim().replace(/[，,；;]+$/, '').trim()
    if (/地址/.test(label)) addressDetail = cleanDetail(value)
    if (/人|姓名/.test(label) && /^[\u3400-\u9fff·]{1,16}$/.test(value)) name = value
  })
  if (!labels.length && tel) {
    const plainName = text.replace(phoneMatches[0], '').replace(/^[\s，,；;]+|[\s，,；;]+$/g, '')
    if (/^[\u3400-\u9fff]{2,4}$/.test(plainName)) name = plainName
  }
  if (!name && !tel && !addressDetail) return []
  return [{ name, tel, province: '', city: '', county: '', areaCode: '', addressDetail }]
}

/**
 * SDK 对直辖市偶发把 county 丢掉（city 推断为「市辖区」，区名只留在原文里）。
 * 从原文里兜底提取一个区/县名：去掉省市名与数字后，取第一个「xx区/县/旗」。
 */
function recoverCounty(sourceText, province, city) {
  if (!sourceText) return ''
  let rest = sourceText
  for (const level of [province, city]) {
    if (level) rest = rest.split(level).join('')
  }
  rest = rest.replace(/\d{6,}/g, ' ')
  const m = rest.match(/([\u4e00-\u9fa5]{2,8}?(?:区|县|旗))/)
  return m ? m[1] : ''
}

/**
 * SDK 候选结果 → 表单字段结构。
 * 手机号非 1 开头 11 位则丢弃（A-08：非法手机号不回填）。
 * sourceText 为用户粘贴原文，仅用于 county 丢失时的兜底提取，不参与任何上报。
 */
function normalizeCandidates(results, sourceText) {
  if (!Array.isArray(results) || !results.length) return partialContact(sourceText)
  const candidates = results.map((r) => {
    const province = r.province && typeof r.province.name === 'string' ? r.province.name : ''
    const city = r.city && typeof r.city.name === 'string' ? r.city.name : ''
    let county = r.county && typeof r.county.name === 'string' ? r.county.name : ''
    let areaCode = r.county && typeof r.county.code === 'string' ? r.county.code : ''
    if (!county) {
      // 原文兜底提取不到国标码，areaCode 留空由用户重新选择省市区补全
      county = recoverCounty(sourceText || '', province, city)
      areaCode = ''
    }
    return {
      name: typeof r.name === 'string' ? r.name.trim() : '',
      tel: typeof r.phone === 'string' && MOBILE_RE.test(r.phone.trim()) ? r.phone.trim() : '',
      province,
      city,
      county,
      areaCode,
      addressDetail: typeof r.detail === 'string' ? cleanDetail(r.detail) : ''
    }
  })
  const candidate = candidates[0]
  if (candidates.length === 1 && (!candidate.name || !candidate.tel)) {
    const contact = partialContact(sourceText)[0]
    if (contact) {
      candidate.name = candidate.name || contact.name
      candidate.tel = candidate.tel || contact.tel
    }
  }
  return candidates
}

/** 表单字段标签（覆盖确认提示用）。 */
const FIELD_LABELS = {
  name: '收货人',
  tel: '手机号',
  province: '省份',
  city: '城市',
  county: '区县',
  addressDetail: '详细地址'
}

/**
 * 覆盖差异：返回将被覆盖的字段标签列表（仅列非空且值不同的字段）。
 * 空表单或值相同 → 空数组（直接回填不打扰，A-06 的取消分支靠前端处理）。
 */
function overwriteLabels(form, cand) {
  const labels = []
  for (const key of Object.keys(FIELD_LABELS)) {
    const current = (form[key] || '').trim()
    const incoming = (cand[key] || '').trim()
    if (current && incoming && current !== incoming) labels.push(FIELD_LABELS[key])
  }
  return labels
}

/**
 * 应用候选到表单：只覆盖候选非空的字段，isDefault 不动。
 * 返回新 form 对象（不修改入参）。
 */
function applyCandidate(form, cand) {
  const next = Object.assign({}, form)
  for (const key of Object.keys(FIELD_LABELS)) {
    if (cand[key]) next[key] = cand[key]
  }
  if (cand.areaCode) next.areaCode = cand.areaCode
  return next
}

module.exports = { MOBILE_RE, FIELD_LABELS, normalizeCandidates, overwriteLabels, applyCandidate, splitCompactContact }
