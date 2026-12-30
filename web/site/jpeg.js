// Packs finished pixels as a JPEG, apart from the engine, so that the next change doesn't have to wait for it.
onmessage = async ({ data: { id, width, height, pixels } }) => {
  try {
    const c = new OffscreenCanvas(width, height); c.getContext('2d').putImageData(new ImageData(new Uint8ClampedArray(pixels), width, height), 0, 0)
    const jpeg = await c.convertToBlob({ type: 'image/jpeg', quality: 0.95 }); c.width = 1; postMessage({ id, jpeg })
  } catch (e) { postMessage({ id, trouble: String(e) }) }
}
