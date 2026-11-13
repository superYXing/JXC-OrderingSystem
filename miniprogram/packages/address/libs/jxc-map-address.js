const divisions = require('./smart-parse/data/divisions')

// Native chooseLocation returns display text, not an administrative code.
// Match full district names against the local hierarchy before accepting a code.
function fromLocation(location) {
  const address = (location.address || '').trim()
  const name = (location.name || '').trim()
  const text = address || name
  const candidates = []
  const strip = (value, prefix) => value.slice(prefix.length).replace(/^[\s,，]+/, '')
  for (const province of divisions) {
    const hasProvince = text.startsWith(province.name)
    const provinceRest = hasProvince ? strip(text, province.name) : text
    for (const city of province.children || []) {
      const hasCity = provinceRest.startsWith(city.name)
      if (!hasProvince && (!hasCity || city.name === '市辖区' || city.name === '县')) continue
      const cityRest = hasCity ? strip(provinceRest, city.name) : provinceRest
      for (const county of city.children || []) {
        if (!cityRest.startsWith(county.name) || !/^\d{6}$/.test(county.code)) continue
        candidates.push({
          province: province.name, city: city.name, county: county.name, areaCode: county.code,
          addressDetail: strip(cityRest, county.name),
          matchedLength: text.length - strip(cityRest, county.name).length
        })
      }
    }
  }
  candidates.sort((left, right) => right.matchedLength - left.matchedLength)
  const best = candidates[0]
  if (!best || (candidates[1] && candidates[1].matchedLength === best.matchedLength)) {
    return { province: '', city: '', county: '', areaCode: '', addressDetail: text }
  }
  return {
    province: best.province, city: best.city, county: best.county, areaCode: best.areaCode,
    addressDetail: best.addressDetail || (address && name !== address && name !== best.county ? name : '')
  }
}

module.exports = { fromLocation }
