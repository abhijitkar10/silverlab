# The website

https://abhijitkar10.github.io/silverlab/ develops photos in the browser. It has no server of its own: `site/` is plain files, and photos never leave the device.

| Where | What |
|---|---|
| `site/` | The page. `app.js` is the screen, `worker.js` runs the engine, `jpeg.js` and `exif.js` write the photo, `sw.js` keeps a copy for offline use |
| `engine/Page.swift` | What the page can ask the engine |
| `engine/Foundation.swift` | A tiny stand-in for the parts of Apple's Foundation the engine uses, as the real one is several megabytes |
| `engine/jxl.cpp` | libjxl, for JPEG XL RAW files |

The engine is the iPhone app's (`ios/Core`), built as WebAssembly. A change there changes the website too.

## Building

You need [Swift 6.4.4](https://www.swift.org/install/), its [Wasm SDK](https://www.swift.org/documentation/articles/wasm-getting-started.html),
CMake, Ninja, Node, and `clang` and `wasm-ld` (both come with Swift on Linux). [The workflow](../.github/workflows/web.yml) has every step.

```bash
export WASM_SDK=/path/to/swift-6.4.4-RELEASE_wasm.artifactbundle/swift-6.4.4-RELEASE_wasm/wasm32-unknown-wasip1
web/build.sh check                      # the engine's own checks, against what the Android app makes
web/build.sh                            # writes web/site/engine.wasm
node web/exif.test.mjs
python3 -m http.server -d web/site      # then open http://localhost:8000
```

GitHub does the same after every push to `main`, then publishes `site/`.

## Known limits

- A browser gives the page a finished photo, not RAW data, unless you open a RAW file yourself.
- Browsers can't find faces, so Auto edit asks if there are people in the photo.
- LUT files you add last until you close the page.
- Finished photos are made smaller if they are more than 4080 pixels long. Very big RAW files may need more memory than a phone's browser allows.
- It was tested in Chrome and in Safari's engine on a Mac, but not on a real iPhone.
