# Silverlab

[![Tests](https://github.com/abhijitkar10/silverlab/actions/workflows/test.yml/badge.svg)](https://github.com/abhijitkar10/silverlab/actions/workflows/test.yml)
[![Licence: MIT](https://img.shields.io/badge/licence-MIT-blue.svg)](LICENSE)

An Android camera that develops RAW photos like film, or like an early 2000s digital camera. Everything happens on
the phone: no account, no internet, no ads.

![One photo developed on the six films](docs/films.jpg)

**[Download the app](https://github.com/abhijitkar10/silverlab/releases/latest)** (Android 13 or newer)

## What it does

- Six films and four old digital cameras, shown live in the viewfinder.
- Suggests films for the light, and has a guide to which one suits which shot.
- Develops a 12-megapixel photo in under a second on a Galaxy S26.
- **Auto edit** evens out the light, then picks a colour style that suits the photo. You can add your own LUTs too.
- Merges 4 to 8 frames in dim light, leaving out anything that moved.
- Develops photos you already have, including uncompressed RAW (DNG) files.

![The app: a developed photo, all looks side by side, and the guide](docs/app.jpg)

## Install

1. On your phone, download the `.apk` file from the [latest release](https://github.com/abhijitkar10/silverlab/releases/latest).
2. Open it. Android will ask you to allow installs from your browser or file manager.
3. Open Silverlab and allow the camera.

The phone's camera must share RAW photos with apps. Many recent phones do, and the app tells you if yours doesn't.
It has only been tested on a Galaxy S26 (Exynos), so reports from other phones are welcome in
[Issues](https://github.com/abhijitkar10/silverlab/issues).

## Using it

- Tap the picture to focus. Either volume key takes a photo.
- Films marked "Suits this light" fit the brightness, any faces, and scenes that are mostly green or blue.
- After a shot, tap the small picture to change the film or exposure, or tap **Compare** to see every look.
- **Open**, or Share from another app, develops an existing photo. RAW files from this app work best.
  Compressed RAW files, such as Expert RAW's, open as their preview picture.

Photos are saved in `Pictures/Silverlab`.

## Auto edit

![Four photos on film, beside Auto edit's first choice for each](docs/edits.jpg)

Open a photo and tap **Auto edit**. It works in three steps:

1. **Light.** Bright skies are held back and dark areas opened before the film sees the light, like dodging and burning
   a print in a darkroom.
2. **Colour.** It builds a colour lookup table (LUT) for that one photo, with the levels and colour strength it needs.
3. **Style.** It tries all ten styles on the photo and ranks them. A style gains points for suiting the scene and for
   separating its colours. It loses points for crushing shadows, blowing out highlights or shifting skin tones.

The best three are marked "Suits this photo". Change the strength, tap **Compare** to see them all, or pick **None** to
go back. Tap **New photos** to have every new shot edited automatically.

| Style | Look |
|---|---|
| Clean | Clear and natural, just better light |
| Cinema | Teal shadows, warm skin and lights |
| Golden | Warm evening glow |
| Moody | Dark, muted greens, quiet colour |
| Airy | Bright, soft and light |
| Alpine | Deep skies, crisp whites |
| Neon | Magenta and cyan city nights |
| Vintage | Faded print, soft warm whites |
| Silver | Hard contrast, drained colour |
| Noir | Black and white with deep skies |

**Add LUT** takes any 3D `.cube` file made for normal photos. LUTs made for log video will look wrong. Hold one of your
LUTs to remove it. [Fresh LUTs](https://freshluts.com) has many free ones, with a free account.

## The looks

| Film | Similar to | Best for |
|---|---|---|
| Portrait 400 | Kodak Portra 400 | People, skin, weddings, travel, mixed light |
| Golden 200 | Kodak Gold 200 | Sunny days, golden hour, family, holidays |
| Vivid 100 | Kodak Ektar 100 | Landscapes, cars, buildings, food, products |
| Night 800T | CineStill 800T | Night streets, neon, lamps, bars, concerts |
| Chrome 50 | Fujifilm Velvia 50 | Sunrise, sunset, forests, flowers, water |
| Street 400 | Kodak Tri-X 400 | Street, documentary, moody portraits |

| Digicam | Similar to | Best for |
|---|---|---|
| Crisp 2004 | Canon PowerShot G6 | Holidays, friends, everyday snaps |
| Punchy 2003 | Fujifilm FinePix S7000 | Parties, food, flowers, anything red |
| Sunny 2005 | Kodak EasyShare P880 | Blue skies, gardens, beaches |
| Mellow 2003 | Olympus E-1 | Quiet everyday moments, cafes, pets |

In each pair below, the left photo came straight out of a camera of that family. The right one is Silverlab developing the same RAW file.

![Real camera photos beside Silverlab's versions](docs/digicams.jpg)

## How it works

**Films** are simulated from the light up, rather than with a colour filter:

- **Light curves.** Each colour layer follows the curve published by the film's maker.
- **Grain.** Crystals of three sizes are dropped at random, so they overlap and clump. Its strength follows the
  film's granularity rating.
- **Halation.** Bright light bounces back through the film and glows red, strongest on Night 800T.
- **Edge effects.** Developer wears out beside dense areas, which makes edges crisper.
- **Couplers and scan.** Dyes push the colours apart, then the result is balanced and scanned.

**Digicams** cut light off hard where the old sensor filled up, then apply that camera's colour mix and brightness
curve, with its noise, sharpening and smaller picture size.

### How accurate is it?

- **Film curves** were traced from the makers' data sheets and are tested to within 0.025 density: Kodak E-4050
  (Portra 400), E-7022 (Gold 200), E-4046 (Ektar 100), F-4017 (Tri-X), the VISION3 500T sheet (the stock CineStill
  800T is made from) and Fujifilm's Velvia 50 bulletin.
- **Grain ratings** are published for Tri-X, Velvia and 500T, and estimated for the rest. Colour strength, contrast,
  glow, crystal size and edge strength are tuned by eye.
- **Digicam colours** were fitted to RAW files and the JPEGs the cameras made from them: two Canons, seven Fujifilms,
  one Kodak and six Olympuses of that era. Tests check them to within 4 levels out of 255 on average. Very strong
  colours can be further off, and Sunny rests on a single photo. Noise and sharpening are set by eye.

Expect close relatives, not copies.

## Build and modify

You need JDK 21 and the Android SDK (platform 36). With a phone connected:

    ./gradlew testDebugUnitTest installRelease

Use the release build, because it develops about three times faster than debug. It is signed with your computer's debug key.
If you share your own version, use your own key and change `applicationId` in `build.gradle.kts`.

| File | What's in it |
|---|---|
| `Films.kt` | Every film and digicam, and the guide. **Start here to change a look.** |
| `Grade.kt` | Auto edit: the styles, the ranking and reading LUT files |
| `Engine.kt` | The film and digicam simulation. Plain Kotlin, so it runs and tests without a phone |
| `Preview.kt` | The same colours as a live viewfinder effect |
| `Merge.kt` | Lines up and merges dim-light bursts |
| `Dng.kt`, `Frame.kt` | Reading RAW files and sensor data |
| `Camera.kt`, `MainActivity.kt` | RAW capture and the screens |

To add a film, copy one in `Films.kt`, change its numbers, then add it to `FILMS` and give it a row in `SHOTS`. The
picker, viewfinder, Compare and guide pick it up from there, and the tests check that grey stays grey.

## Known limits

- Frames in a burst are lined up to the nearest two pixels, which softens the finest detail slightly.
- With RAW saving on, the RAW file from a burst holds its first frame, not the merged one.
- Suggestions don't recognise places or objects, only light, faces and colour. They cover the films, not the digicams.
- Auto edit ranks styles with rules tuned by eye on about 20 photos, so treat its choice as a suggestion.
- The viewfinder shows colour and contrast. Grain, glow, edge effects and Auto edit appear in the photo.
- Lens shading correction is assumed to be applied by the phone.

## Credits and licence

The code is under the [MIT licence](LICENSE), so you can use, change and share it, including commercially.

The example photos, and the ones the digicams were fitted to, are public domain (CC0) files shared by contributors to
[raw.pixls.us](https://raw.pixls.us), plus a CC0
[flower photo](https://commons.wikimedia.org/wiki/File:Garden_cosmos,_Charlton_MA_2026-07-13.jpg) from Wikimedia Commons.

Five of the edit styles started from [Remotion's LUT recipes](https://github.com/remotion-dev/remotion/tree/main/packages/luts)
by Jonny Burger, also MIT ([notice](src/main/assets/NOTICE.txt)).

This project is not affiliated with or endorsed by Kodak, Fujifilm, CineStill, Canon or Olympus. Their names are only
used to say what each look resembles.
