# Silverlab

[![Tests](https://github.com/abhijitkar10/silverlab/actions/workflows/test.yml/badge.svg)](https://github.com/abhijitkar10/silverlab/actions/workflows/test.yml)
[![Licence: MIT](https://img.shields.io/badge/licence-MIT-blue.svg)](LICENSE)

An Android camera that takes RAW photos and records video that look like film, an early 2000s digital camera or an old
camcorder. Everything happens on the phone: no account, no internet, no ads.

![One photo developed on the six films](docs/films.jpg)

**[Download the app](https://github.com/abhijitkar10/silverlab/releases/latest)** (Android 13 or newer)

## What it does

- Six films, four old digital cameras and four home-movie cameras, shown live in the viewfinder.
- Records video with sound in any of them.
- Suggests films for the light, and has a guide to which one suits which shot.
- Develops a 12-megapixel photo in under a second on a Galaxy S26.
- Merges 4 to 8 frames in dim light, leaving out anything that moved.
- Develops photos you already have, including uncompressed RAW (DNG) files.

![The app: a developed photo, all looks side by side, and the guide](docs/app.jpg)

## Install

1. On your phone, download the `.apk` file from the [latest release](https://github.com/abhijitkar10/silverlab/releases/latest).
2. Open it. Android will ask you to allow installs from your browser or file manager.
3. Open Silverlab and allow the camera. It asks for the microphone the first time you record. If you say no, clips are silent.

The phone's camera must share RAW photos with apps. Many recent phones do, and the app tells you if yours doesn't.
It has only been tested on a Galaxy S26 (Exynos), so reports from other phones are welcome in
[Issues](https://github.com/abhijitkar10/silverlab/issues).

## Using it

- Tap the picture to focus. Either volume key takes a photo.
- Films marked "Suits this light" fit the brightness, any faces, and scenes that are mostly green or blue.
- After a shot, tap the small picture to change the film or exposure, or tap **Compare** to see every look.
- **Open**, or Share from another app, develops an existing photo. RAW files from this app work best.
  Compressed RAW files, such as Expert RAW's, open as their preview picture.

**Video:** choose a look, tap **Video**, then the red button. While recording you can still zoom with the lens button, change
the exposure and tap to focus. Tap the small picture afterwards to watch or share the clip. You can't change a clip's look later.

Photos and videos are saved in `Pictures/Silverlab`. A minute of video takes about 150 MB.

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

| Camcorder | Similar to | Best for |
|---|---|---|
| Reel 1974 | Super 8 film | Gardens, children playing, seaside, sunny days |
| Fuzzy 1988 | A VHS camcorder | Birthdays, living rooms, parties, music videos |
| Family 1991 | A Video8 camcorder | Holidays, school plays, days out, babies |
| Tape 2001 | A MiniDV camcorder | Skating, street life, travel, nights out |

The camcorders work for photos too:

![One photo developed in the four camcorder looks](docs/camcorders.jpg)

In each digicam pair below, the left photo came straight out of a camera of that family. The right one is Silverlab developing the same RAW file.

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

**Camcorders** soften the picture along each line, smear the colour further than the brightness, outline the edges, and
add streaky noise. VHS also makes the lines waver. Reel 1974 is a film, enlarged from a much smaller frame, so its grain
is big and its video wobbles and flickers slightly.

**Video** can't use RAW. The phone hands over frames it has already processed, and the graphics chip gives each one the
look as it is recorded. Films and Reel 1974 run at 24 frames a second, the rest at 30. Clips are 4:3, 1440 x 1080.

### How accurate is it?

- **Film curves** were traced from the makers' data sheets and are tested to within 0.025 density: Kodak E-4050
  (Portra 400), E-7022 (Gold 200), E-4046 (Ektar 100), F-4017 (Tri-X), the VISION3 500T sheet (the stock CineStill
  800T is made from) and Fujifilm's Velvia 50 bulletin.
- **Grain ratings** are published for Tri-X, Velvia and 500T, and estimated for the rest. Colour strength, contrast,
  glow, crystal size and edge strength are tuned by eye.
- **Digicam colours** were fitted to RAW files and the JPEGs the cameras made from them: two Canons, seven Fujifilms,
  one Kodak and six Olympuses of that era. Tests check them to within 4 levels out of 255 on average. Very strong
  colours can be further off, and Sunny rests on a single photo. Noise and sharpening are set by eye.
- **Camcorder softness, colour smear, edge outlines and noise** follow measurements of real MiniDV, Video8 and Super 8
  recordings, listed under [Credits](#credits-and-licence). There are only one or two of each, so they stand for those
  cameras, not the whole format. No usable VHS recording was found: Fuzzy's softness and smear follow VHS's published
  limits, and its noise and waver are set by eye. So are all four looks' colours and brightness curves.

Expect close relatives, not copies.

## Build and modify

You need JDK 21 and the Android SDK (platform 36). With a phone connected:

    ./gradlew testDebugUnitTest installRelease

Use the release build, because it develops about three times faster than debug. It is signed with your computer's debug key.
If you share your own version, use your own key and change `applicationId` in `build.gradle.kts`.

| File | What's in it |
|---|---|
| `Films.kt` | Every film, digicam and camcorder, and the guide. **Start here to change a look.** |
| `Engine.kt` | The simulation that develops photos. Plain Kotlin, so it runs and tests without a phone |
| `Preview.kt` | A faster version of the same looks, shared by the viewfinder and video |
| `Recorder.kt` | Records video with a look and sound |
| `Merge.kt` | Lines up and merges dim-light bursts |
| `Dng.kt`, `Frame.kt` | Reading RAW files and sensor data |
| `Camera.kt`, `MainActivity.kt` | The camera and the screens |

To add a film, copy one in `Films.kt`, change its numbers, then add it to `FILMS` and give it a row in `SHOTS`. The
picker, viewfinder, Compare and guide pick it up from there, and the tests check that grey stays grey.

## Known limits

- Frames in a burst are lined up to the nearest two pixels, which softens the finest detail slightly.
- With RAW saving on, the RAW file from a burst holds its first frame, not the merged one.
- Suggestions don't recognise places or objects, only light, faces and colour. They cover the films, not the other looks.
- The viewfinder and video use simpler grain, glow and edges than photos, to keep up with the camera.
- Video is noisier than photos in dim light, and bright skies turn white sooner.
- Clips stop at 4 GB, about 26 minutes, or when storage runs low or the phone gets very hot. Leaving the app also ends the clip.
- You can't switch between the front and back cameras while recording.
- Lens shading correction is assumed to be applied by the phone.

## Credits and licence

The code is under the [MIT licence](LICENSE), so you can use, change and share it, including commercially.

The example photos, and the ones the digicams were fitted to, are public domain (CC0) files shared by contributors to
[raw.pixls.us](https://raw.pixls.us).

The camcorders were measured from CC0 recordings on the Internet Archive:
[out_20190702](https://archive.org/details/out_20190702) and
[jr_aerotow_2004](https://archive.org/details/jr_aerotow_2004) (MiniDV),
[Valbondione 1991](https://archive.org/details/19910825-valbondione) (Video8), and
[The streets of South Minneapolis 1978](https://archive.org/details/thestreetsofsouthminneapolis1978) and
[Vet Times, Pierce College 1974](https://archive.org/details/vettimespiercecollege1974) (Super 8 and 8 mm). None of that footage is in this project.

This project is not affiliated with or endorsed by Kodak, Fujifilm, CineStill, Canon or Olympus. Their names are only
used to say what each look resembles.
