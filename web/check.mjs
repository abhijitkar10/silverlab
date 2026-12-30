// Runs the engine's own checks as a browser would run the engine: node check.mjs check.wasm [speed]
import { WASI } from 'node:wasi'
import { readFile } from 'node:fs/promises'
const [file, ...args] = process.argv.slice(2)
const wasi = new WASI({ version: 'preview1', args: ['check', ...args], preopens: { '/': '/' } })
const { instance } = await WebAssembly.instantiate(await readFile(file), wasi.getImportObject())
process.exit(wasi.start(instance))
