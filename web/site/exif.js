// Camera details in a JPEG: reads them from the photo you open, and writes them to the one you save. Location is never read.
const TEXT = 2, SHORT = 3, LONG = 4, RATIO = 5
const MAIN = { Make: [0x010f, TEXT], Model: [0x0110, TEXT], Software: [0x0131, TEXT], DateTime: [0x0132, TEXT] }
const EXTRA = { ExposureTime: [0x829a, RATIO], FNumber: [0x829d, RATIO], ISOSpeedRatings: [0x8827, SHORT], DateTimeOriginal: [0x9003, TEXT], FocalLength: [0x920a, RATIO], FocalLengthIn35mmFilm: [0xa405, SHORT] }

/** Details by name, or {} if there are none or they are damaged. */
export function readExif(buffer) {
  const found = {}
  try {
    const v = new DataView(buffer); if (v.getUint16(0) !== 0xffd8) return found
    for (let at = 2; v.getUint8(at) === 0xff && v.getUint8(at + 1) !== 0xda; at += 2 + v.getUint16(at + 2)) {
      if (v.getUint8(at + 1) !== 0xe1 || v.getUint32(at + 4) !== 0x45786966) continue
      const base = at + 10, little = v.getUint16(base) === 0x4949, u16 = p => v.getUint16(base + p, little), u32 = p => v.getUint32(base + p, little)
      const folder = (from, names) => {
        let next = 0
        for (let i = 0; i < u16(from); i++) {
          const p = from + 2 + i * 12, id = u16(p), type = u16(p + 2), n = u32(p + 4); if (id === 0x8769) next = u32(p + 8)
          const name = Object.keys(names).find(k => names[k][0] === id); if (!name) continue
          if (type === TEXT) found[name] = new TextDecoder().decode(new Uint8Array(buffer, base + (n > 4 ? u32(p + 8) : p + 8), Math.min(n, 200))).replace(/\0[^]*$/, '').trim()
          else if (type === SHORT) found[name] = String(u16(p + 8))
          else if (type === LONG) found[name] = String(u32(p + 8))
          else if (type === RATIO) found[name] = u32(u32(p + 8)) + '/' + u32(u32(p + 8) + 4)
        }
        return next
      }
      const extra = folder(u32(4), MAIN); if (extra) folder(extra, EXTRA)
      break
    }
  } catch { /* cut short: keep what was found */ }
  return found
}

/** The same JPEG with details in it. `about` is the film and exposure it was given. */
export function writeExif(jpeg, details, about) {
  const utf8 = s => [...new TextEncoder().encode(s), 0], u16 = n => [n & 255, n >> 8 & 255], u32 = n => [...u16(n & 65535), ...u16(n >>> 16)]
  const ratio = s => { let [a, b = 1] = String(s).split('/').map(Number); if (!(a > 0 && b > 0)) return null; if (!Number.isInteger(a)) { if (a < 1) { b = Math.round(1e6 / a); a = 1e6 } else { a = Math.round(a * 1000); b = 1000 } } return [...u32(a), ...u32(b)] }
  const pack = (type, value) => type === TEXT ? utf8(value) : type === RATIO ? ratio(value) : u16(Math.min(65535, parseInt(value)) || 0)
  const entries = names => Object.entries(names).filter(([k]) => details[k]).map(([k, [id, type]]) => [id, type, pack(type, details[k])]).filter(e => e[2])
  // A folder of details, then the values too long to fit in it.
  const folder = (list, at) => {
    let far = at + 6 + list.length * 12; const head = u16(list.length), tail = []
    for (const [id, type, value] of list.sort((a, b) => a[0] - b[0])) {
      const n = type === TEXT ? value.length : 1; head.push(...u16(id), ...u16(type), ...u32(n))
      if (value.length <= 4) head.push(...value, ...Array(4 - value.length).fill(0))
      else { if (value.length % 2) value.push(0); head.push(...u32(far)); tail.push(...value); far += value.length }
    }
    return [...head, 0, 0, 0, 0, ...tail]
  }
  details = { ...details, Software: 'Silverlab' }
  const main = [...entries(MAIN), [0x010e, TEXT, utf8(about)], [0x0112, SHORT, u16(1)], [0x8769, LONG, u32(0)]], size = folder(main, 8).length
  main.find(e => e[0] === 0x8769)[2] = u32(8 + size)
  const tiff = [0x49, 0x49, 42, 0, 8, 0, 0, 0, ...folder(main, 8), ...folder(entries(EXTRA), 8 + size)], n = tiff.length + 8
  return new Blob([jpeg.slice(0, 2), new Uint8Array([0xff, 0xe1, n >> 8, n & 255, 0x45, 0x78, 0x69, 0x66, 0, 0, ...tiff]), jpeg.slice(2)], { type: 'image/jpeg' })
}
