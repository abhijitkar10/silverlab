import { readExif, writeExif } from './exif.js'
const $ = id => document.getElementById(id)

// ---- The engine, in its own thread ----

const worker = new Worker('worker.js'), waiting = new Map(); let count = 0
const ask = (job, about = {}, give = []) => new Promise((yes, no) => { waiting.set(++count, [yes, no]); worker.postMessage({ id: count, job, ...about }, give) })
worker.onmessage = ({ data: { id, answer, trouble } }) => { const [yes, no] = waiting.get(id); waiting.delete(id); trouble ? no(new Error(trouble)) : yes(answer) }

let hush
function say(text) { $('says').textContent = text; $('says').hidden = false; clearTimeout(hush); hush = setTimeout(() => $('says').hidden = true, Math.max(4000, text.length * 80)) }
$('says').onclick = () => $('says').hidden = true

// ---- The open photo ----

const PLAIN = { name: '', title: 'None', about: 'Film only' }, ORIGINAL = { name: 'Original', about: 'No film added' }
let looks = []
let photo = null          // { raw, suits, exif, name }
let recipe = { film: 'Portrait 400', ev: 0, grade: '', strength: 1 }
let picks = null          // the edits for this photo, best first
let print = null          // the finished photo: { blob, name }

const listed = ask('looks').then(all => {
  looks = all.map(([group, name, like, best]) => ({ group, name, about: 'Like ' + like, best }))
}, () => say('Your browser is too old for Silverlab. Update it and try again.'))
const remember = { get film() { try { return localStorage.film } catch { return null } }, set film(v) { try { localStorage.film = v } catch { /* private browsing */ } } }

/** Opens a photo or RAW file. */
async function open(file) {
  if (!file) return
  $('busy').textContent = 'Opening'; document.body.style.cursor = 'progress'
  try {
    await listed
    const start = new DataView(await file.slice(0, 4).arrayBuffer()), kind = start.byteLength === 4 ? start.getUint32(0) : 0, tiff = kind === 0x49492a00 || kind === 0x4d4d002a
    let details, exif = {}
    if (tiff) { const data = await file.arrayBuffer(); details = await ask('raw', { file: data }, [data]).catch(() => null) }
    if (!details) {
      const picture = await decode(file).catch(() => null)
      if (!picture) return say(tiff || /\.(dng|raw|arw|cr[23]|nef|raf|rw2|orf)$/i.test(file.name) ? "Silverlab can't read this RAW file. It opens most DNG files, but no other kind of RAW." : "Your browser can't open that file as a photo")
      if (picture.width < 64 || picture.height < 64) return say('That picture is too small')
      if (tiff) say("Silverlab can't read this kind of RAW, so your browser's own version of it is used")
      exif = readExif(await file.slice(0, 1 << 20).arrayBuffer()); details = await ask('picture', picture, [picture.pixels])
    }
    const about = Object.fromEntries(details); photo = { raw: about.raw === '1', suits: (about.suits || '').split(','), name: file.name.replace(/\.[^.]*$/, '') }; delete about.raw; delete about.suits
    photo.exif = { ...exif, ...about }
    // A photo that came from Silverlab already has its film.
    recipe = { film: !photo.raw && exif.Software === 'Silverlab' ? ORIGINAL.name : looks.some(l => l.name === remember.film) ? remember.film : 'Portrait 400', ev: 0, grade: '', strength: 1 }
    picks = null; $('people').checked = false; $('photo').width = 0; tab(false); $('ev').value = 0; sayEv()
    if ($('edit').hidden) { $('start').hidden = true; $('edit').hidden = false; history.pushState({ edit: true }, '') }
    fillFilms(); $('films').querySelector('[aria-pressed=true]')?.scrollIntoView({ inline: 'center', block: 'nearest' }); $('stage').classList.remove('full')
    develop()
  } catch (e) { console.error(e); say('Something went wrong with that photo. If it is very big, try a smaller one.') }
  finally { document.body.style.cursor = ''; if (!busy) $('busy').textContent = '' }
}
/** A photo the browser can read, upright and at most 4080 pixels long. */
async function decode(file) {
  const url = URL.createObjectURL(file), img = new Image()
  try {
    await new Promise((yes, no) => { img.onload = yes; img.onerror = no; img.src = url })          // decode() waits forever in a hidden tab
    const k = Math.min(1, 4080 / Math.max(img.naturalWidth, img.naturalHeight)), c = document.createElement('canvas'); c.width = Math.round(img.naturalWidth * k); c.height = Math.round(img.naturalHeight * k)
    const x = c.getContext('2d', { willReadFrequently: true }); x.imageSmoothingQuality = 'high'; x.fillStyle = '#fff'; x.fillRect(0, 0, c.width, c.height); x.drawImage(img, 0, 0, c.width, c.height)
    const { width, height } = c, pixels = x.getImageData(0, 0, width, height).data.buffer; c.width = 0; return { width, height, pixels }          // phones allow little canvas memory
  } finally { URL.revokeObjectURL(url) }
}

let busy = false, again = false, quick = false          // whether the quick look is showing
/** Shows the photo as `recipe` says: a quick look first, then the real thing. Later changes skip whatever isn't started. */
async function develop() {
  again = true; print = null; packing++; $('save').disabled = $('share').disabled = true; if (busy) return
  busy = true; $('busy').textContent = 'Developing'
  try {
    while (again) {
      again = false; const want = { ...recipe }
      const q = await ask('develop', { ...want, quick: true }); quick = true; draw($('photo'), q); if (again) continue
      const p = await ask('develop', want); if (again) continue
      quick = false; draw($('photo'), p); pack(p, photo, want)
    }
  } catch (e) { console.error(e); say('This photo needs more memory than your browser allows. Close other tabs, or try a smaller photo.'); leave() }
  finally { busy = false; $('busy').textContent = '' }
}
/** Gets the finished photo ready to save. Sharing on an iPhone must start right at the tap, so it can't wait until then. */
const packer = new Worker('jpeg.js'); let packing = 0, packed
packer.onmessage = ({ data }) => { if (data.id === packing) packed(data) }
function pack({ width, height, pixels, about }, of, { film, grade }) {
  packed = ({ jpeg }) => {
    if (!jpeg) return say("Your browser couldn't make a JPEG of this photo")
    print = new File([writeExif(jpeg, of.exif, about)], `${of.name || 'Silverlab'} ${grade || film}.jpg`, { type: 'image/jpeg' }); $('save').disabled = $('share').disabled = false
  }
  packer.postMessage({ id: ++packing, width, height, pixels }, [pixels])
}
function draw(canvas, { width, height, pixels }) {
  canvas.width = width; canvas.height = height; canvas.getContext('2d').putImageData(new ImageData(new Uint8ClampedArray(pixels), width, height), 0, 0)
  if (canvas === $('photo')) fit()
}
/** The quick look is shown as big as the finished photo will be. */
function fit() {
  const c = $('photo'), s = $('stage'); if (!c.width) return
  if (s.classList.contains('full')) { const k = quick ? 4 : 1; c.style.width = c.width * k / devicePixelRatio + 'px'; c.style.height = 'auto'; return }
  const style = getComputedStyle(s), w = s.clientWidth - parseFloat(style.paddingLeft) * 2, h = s.clientHeight - parseFloat(style.paddingBottom), k = Math.min(w / c.width, h / c.height)
  c.style.width = Math.floor(c.width * k) + 'px'; c.style.height = Math.floor(c.height * k) + 'px'
}
new ResizeObserver(fit).observe($('stage'))
$('photo').onclick = e => {
  const s = $('stage'), b = $('photo').getBoundingClientRect(), x = (e.clientX - b.left) / b.width, y = (e.clientY - b.top) / b.height
  if (s.classList.toggle('full')) { fit(); const c = $('photo'); s.scrollTo(x * c.offsetWidth - s.clientWidth / 2, y * c.offsetHeight - s.clientHeight / 2) } else fit()
}

// ---- Choosing a look ----

function row(item, chosen, fits, pick) {
  const b = document.createElement('button'), name = document.createElement('b'), about = document.createElement('span')
  name.textContent = item.title ?? item.name; about.textContent = fits ?? item.about; if (fits) b.className = 'fits'; b.append(name, about); b.setAttribute('aria-pressed', chosen); b.onclick = pick; return b
}
function mark(strip, i) { [...strip.children].forEach((b, k) => b.setAttribute('aria-pressed', k === i)) }
const films = () => photo?.raw ? looks : [ORIGINAL, ...looks]
function fillFilms() {
  $('films').replaceChildren(...films().map(l => row(l, l.name === recipe.film, photo.suits.includes(l.name) ? 'Suits this light' : null, () => useFilm(l.name)))); tip()
}
function useFilm(name) { recipe.film = name; if (name !== ORIGINAL.name) remember.film = name; mark($('films'), films().findIndex(l => l.name === name)); tip(); develop() }
function tip() { const l = looks.find(l => l.name === recipe.film); $('tip').textContent = l ? 'Good for: ' + l.best[0].toLowerCase() + l.best.slice(1) : '' }

const ADD = { name: 'Add LUT', about: 'Your .cube file' }
function fillGrades() {
  const all = [PLAIN, ...(picks ?? []), ADD]
  $('grades').replaceChildren(...all.map((g, i) => row(g, g !== ADD && g.name === recipe.grade, i > 0 && i < 4 && g !== ADD ? 'Suits this photo' : null, () => g === ADD ? $('pick-lut').click() : useGrade(g))))
  $('strength').disabled = !recipe.grade; $('strength').value = Math.round(recipe.strength * 100); $('strength-says').textContent = $('strength').value + '%'
}
function useGrade(g) { recipe.grade = g.name; if (g.strength) recipe.strength = g.strength; fillGrades(); develop() }
async function rank() {
  const of = photo, all = await ask('grades', { film: recipe.film, ev: recipe.ev, people: $('people').checked }); if (of !== photo) return false
  picks = all.map(([name, about, strength]) => ({ name, about, strength: +strength })); return true
}
/** Opening Auto edit for the first time uses the best edit. */
async function tab(edit) {
  $('film-tools').hidden = edit; $('edit-tools').hidden = !edit; $('tab-film').setAttribute('aria-pressed', !edit); $('tab-edit').setAttribute('aria-pressed', edit)
  if (!edit) return
  const first = !picks; fillGrades(); try { if (await rank()) { if (first && !recipe.grade) useGrade(picks[0]); else fillGrades() } } catch (e) { console.error(e); say("Auto edit didn't work for this photo") }
}
$('tab-film').onclick = () => tab(false); $('tab-edit').onclick = () => tab(true)
$('people').onchange = async () => { if (await rank().catch(() => false)) { if (recipe.grade) useGrade(picks[0]); else fillGrades() } }

const sayEv = () => { const v = +$('ev').value; $('ev-says').textContent = (v > 0 ? '+' : v < 0 ? '−' : '') + (v ? Math.abs(v).toFixed(1) : '0') + ' EV' }
$('ev').oninput = () => { sayEv(); recipe.ev = +$('ev').value; develop() }
$('ev-says').onclick = e => { e.preventDefault(); $('ev').value = 0; $('ev').oninput() }
$('strength').oninput = () => { $('strength-says').textContent = $('strength').value + '%'; recipe.strength = $('strength').value / 100; develop() }

$('pick-lut').onchange = async e => {
  const file = e.target.files[0]; e.target.value = ''; if (!file) return
  const name = file.name.replace(/\.[^.]*$/, '').replace(/[^\p{L}\p{N} _.-]/gu, ' ').trim().slice(0, 24) || 'My LUT'
  if (picks?.some(g => g.name === name)) return say('You already have a LUT called ' + name)
  if (file.size > 60e6) return say("That isn't a LUT file Silverlab can read")
  try { const why = await ask('lut', { name, text: await file.text() }); if (why) return say(why); recipe.strength = 0.8; await rank(); useGrade({ name }) } catch { say("That isn't a LUT file Silverlab can read") }
}

// ---- Compare ----

$('compare').onclick = async () => {
  const edit = !$('edit-tools').hidden, of = photo, all = edit ? picks ?? [] : films(); $('grid').replaceChildren(); $('proofs').showModal()
  const c0 = $('photo'), cells = all.map(l => {
    const b = document.createElement('button'), c = document.createElement('canvas'); c.style.aspectRatio = c0.width + '/' + c0.height; b.append(c, l.name); b.onclick = () => { $('proofs').close(); edit ? useGrade(l) : useFilm(l.name) }; $('grid').append(b); return c
  })
  try { for (const [i, l] of all.entries()) { if (!$('proofs').open || of !== photo) return; draw(cells[i], await ask('develop', { ...recipe, ...(edit ? { grade: l.name, strength: l.strength } : { film: l.name }), quick: true })) } }
  catch (e) { console.error(e); $('proofs').close(); say("Couldn't compare the looks") }
}
$('proofs-close').onclick = () => $('proofs').close()
$('proofs').onclose = () => $('grid').replaceChildren()          // phones allow little canvas memory

// ---- Saving ----

// On an iPhone, a download goes to Files. Its share sheet has "Save Image", which puts it in Photos.
const apple = /iPhone|iPad/.test(navigator.userAgent) || navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1
const canShare = (() => { try { return navigator.canShare?.({ files: [new File([''], 'a.jpg', { type: 'image/jpeg' })] }) } catch { return false } })()
const share = () => print && navigator.share({ files: [print] }).catch(e => { if (e.name !== 'AbortError') { console.error(e); download() } })
function download() { if (!print) return; const a = document.createElement('a'), url = URL.createObjectURL(print); a.href = url; a.download = print.name; a.click(); setTimeout(() => URL.revokeObjectURL(url), 60000); say('Saved to your downloads') }
$('share').hidden = !canShare || apple; $('share').onclick = share; $('save').onclick = () => apple && canShare ? share() : download()

// ---- Getting around ----

$('choose').onclick = () => $('pick').click(); $('take').onclick = () => $('snap').click(); $('raw').onclick = () => $('pick-raw').click()
for (const id of ['pick', 'snap', 'pick-raw']) $(id).onchange = e => { const f = e.target.files[0]; e.target.value = ''; open(f) }
function leave() { $('proofs').close(); $('edit').hidden = true; $('start').hidden = false; $('photo').width = 0; print = null; if (history.state?.edit) history.back() }
$('close').onclick = leave; onpopstate = () => { if (!$('edit').hidden) leave() }
if (history.state?.edit) history.replaceState(null, '')
document.ondragover = e => e.preventDefault(); document.ondrop = e => { e.preventDefault(); open(e.dataTransfer.files[0]) }
document.onpaste = e => open(e.clipboardData.files[0])
navigator.serviceWorker?.register('sw.js').catch(() => {})
