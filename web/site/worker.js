// Runs the engine away from the page, so the page never freezes. engine/Page.swift is the other half.
let engine, memory
const bytes = () => new Uint8Array(memory.buffer)

// The few things a Swift program expects from a computer. It gets the time and random numbers, and no files.
const system = {
  random_get(at, n) { for (let i = 0; i < n; i += 65536) crypto.getRandomValues(bytes().subarray(at + i, at + Math.min(n, i + 65536))); return 0 },
  clock_time_get(id, precision, at) { new DataView(memory.buffer).setBigUint64(at, BigInt(Date.now()) * 1000000n, true); return 0 },
  args_sizes_get(count, size) { const v = new DataView(memory.buffer); v.setUint32(count, 0, true); v.setUint32(size, 0, true); return 0 },
  environ_sizes_get(count, size) { return system.args_sizes_get(count, size) },
  args_get: () => 0, environ_get: () => 0,
  fd_write(fd, parts, n, written) {          // only used to say why the engine stopped
    const v = new DataView(memory.buffer); let total = 0, text = ''
    for (let i = 0; i < n; i++) { const at = v.getUint32(parts + i * 8, true), size = v.getUint32(parts + i * 8 + 4, true); text += new TextDecoder().decode(bytes().slice(at, at + size)); total += size }
    console.warn(text); v.setUint32(written, total, true); return 0
  },
  proc_exit(code) { throw new Error('The engine stopped: ' + code) },
}
const wasi_snapshot_preview1 = new Proxy(system, { get: (s, name) => s[name] ?? (() => 8) })          // 8: no such file

let compiled
async function start() {
  compiled ??= (async () => WebAssembly.compile(await (await fetch('engine.wasm')).arrayBuffer()))()
  const module = await compiled, imports = Object.fromEntries(WebAssembly.Module.imports(module).map(i => [i.name, wasi_snapshot_preview1[i.name]]))
  engine = (await WebAssembly.instantiate(module, { wasi_snapshot_preview1: imports })).exports; memory = engine.memory; engine._initialize()
  for (const l of luts) lut(l.name, l.text)
}

function put(data) { const at = engine.malloc(data.length); if (!at) throw new RangeError('Out of memory'); bytes().set(data, at); return at }
const text = s => put(new TextEncoder().encode(s + '\0'))
function read(at) { const b = bytes(), end = b.indexOf(0, at), s = new TextDecoder().decode(b.slice(at, end)); engine.free(at); return s }
const lines = s => s ? s.split('\n').map(l => l.split('\t')) : []
const luts = [], lut = (name, cube) => read(engine.addLut(text(name), text(cube)))

const jobs = {
  looks: () => lines(read(engine.allLooks())),
  raw({ file }) { return engine.openRaw(put(new Uint8Array(file)), file.byteLength) ? lines(read(engine.details())) : null },
  picture({ pixels, width, height }) { engine.openPicture(put(new Uint8Array(pixels)), width, height); return lines(read(engine.details())) },
  lut({ name, text }) { const why = lut(name, text); if (!why) luts.push({ name, text }); return why },
  grades: ({ film, ev, people }) => lines(read(engine.grades(text(film), ev, people ? 1 : 0))),
  develop({ film, ev, grade, strength, quick }) {
    const at = engine.develop(text(film), ev, text(grade), strength, quick ? 1 : 0); if (!at) throw new Error('No photo is open')
    const width = engine.pictureWidth(), height = engine.pictureHeight(), pixels = memory.buffer.slice(at, at + width * height * 4); engine.free(at)
    return { width, height, pixels, about: read(engine.pictureAbout()) }
  },
}
let ready = start()
let queue = Promise.resolve()
onmessage = ({ data: { id, job, ...with_ } }) => queue = queue.then(async () => {
  try { await ready; const answer = jobs[job](with_); postMessage({ id, answer }, answer?.pixels ? [answer.pixels] : []) }
  catch (e) { console.warn(e); postMessage({ id, trouble: String(e) }); ready = start(); ready.catch(() => {}) }          // a stopped engine can't go on, so begin a fresh one
})
