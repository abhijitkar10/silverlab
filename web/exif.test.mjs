// node web/exif.test.mjs
import assert from 'node:assert'
import { readExif, writeExif } from './site/exif.js'
const bare = new Blob([new Uint8Array([0xff, 0xd8, 0xff, 0xda, 0, 2, 0xff, 0xd9])])
const said = { Make: 'Apple', Model: 'iPhone 18 Pro', DateTime: '2026:12:30 10:00:00', DateTimeOriginal: '2026:12:30 10:00:00', ExposureTime: '0.004', FNumber: '1.8', ISOSpeedRatings: '64', FocalLength: '6810/1000', FocalLengthIn35mmFilm: '24' }
const back = readExif(await writeExif(bare, said, 'Portrait 400, +0.3 EV').arrayBuffer())
const value = s => { const [a, b = 1] = s.split('/').map(Number); return a / b }
for (const k in said) /^[\d./]+$/.test(said[k]) ? assert(Math.abs(value(back[k]) / value(said[k]) - 1) < 1e-3, k) : assert.equal(back[k], said[k])
assert.equal(back.Software, 'Silverlab')
assert.deepEqual(readExif(new ArrayBuffer(3)), {}); assert.deepEqual(readExif(await bare.arrayBuffer()), {})
assert.equal(readExif(await writeExif(bare, {}, 'x').arrayBuffer()).Software, 'Silverlab')
console.log('Exif: all good')
