# Silverlab

[![Tests](https://github.com/abhijitkar10/silverlab/actions/workflows/test.yml/badge.svg)](https://github.com/abhijitkar10/silverlab/actions/workflows/test.yml)
[![Licence: MIT](https://img.shields.io/badge/licence-MIT-blue.svg)](LICENSE)

An Android camera that takes RAW photos and records video that look like film, an early 2000s digital camera or an old
camcorder. There's a [website](https://abhijitkar10.github.io/silverlab/) for iPhones and computers, and an early [iPhone app](#iphone). Everything happens on your own device: no account, no internet, no ads ([privacy](src/main/assets/PRIVACY.txt)).

![One photo developed on the six films](docs/films.jpg)

## Use it without installing

**[Open Silverlab in your browser](https://abhijitkar10.github.io/silverlab/)**, on an iPhone, an Android phone or a computer. Choose or take a photo, or open a
RAW file, pick a look and save. Your photos stay on your device. It has the same looks and Auto edit as the app, but no live camera, video,
poses or merging of several shots.

## Download

**Android 11 or newer: [Download Silverlab for Android](https://github.com/abhijitkar10/silverlab/releases/latest/download/Silverlab.apk)** (6 MB)

1. Tap the link on your phone, then open the downloaded file.
2. If Android asks, allow your browser to install apps.
3. Tap **Install**, open Silverlab and allow the camera.

**iPhone:** the [website](https://abhijitkar10.github.io/silverlab/) is the easy way. **There's also an early test app: [Download Silverlab for iPhone](https://github.com/abhijitkar10/silverlab/releases/latest/download/Silverlab-iPhone.ipa)** (2 MB).
You need a computer to put it on the iPhone, and nobody has tried it on a real one yet. [Follow these steps](INSTALL.md#iphone-app).

**Stuck?** The [install guide](INSTALL.md) has every step, and what to do if your phone blocks it.

## What it does

- Six films, four old digital cameras and four home-movie cameras, shown live in the viewfinder.
- Films video from the RAW sensor too, with sound. You can change a clip's look and brightness afterwards.
- Makes its own colour, white balance, exposure and noise decisions, instead of using the phone's processing.
- Suggests films for the light, and has a guide to which one suits which shot.
- Develops a 12-megapixel photo in about a third of a second on a Galaxy S26.
- **Auto edit** evens out the light, then picks a colour style that suits the photo. You can add your own LUTs too.
- Merges 4 to 8 frames in dim light, leaving out anything that moved.
- Suggests 87 poses for 14 kinds of scene, drawn as an outline over the viewfinder.
- Has a flash for photos, a light for video, a timer and grid lines, and a button for each lens.
- Shows everything you've shot in one place, to swipe through, edit, share or delete, one by one or several at once.
- Develops photos you already have, including [RAW files from other phones](#raw-files-from-other-phones).

![The app: an edited photo, the edit styles side by side, and the guide](docs/app.jpg)

## Which phones work

Silverlab needs Android 11 or newer. It takes RAW photos where the phone's camera shares them with apps, lens by lens. Where it
doesn't, Silverlab says so and starts from the phone's own picture instead. Films still work, but very bright and very dark places
keep less detail.

The app asks for the microphone, and to show developing progress as a notification, when you record. If you say no to the microphone,
clips are silent.

The camera has only been tested on one real phone, a Galaxy S26 (Exynos) with Android 17, and on Android emulators. Reports from
any other phone are welcome in [Issues](https://github.com/abhijitkar10/silverlab/issues).

### iPhone

The iPhone version has the same looks, poses and Auto edit, and starts from RAW photos too. It needs iOS 17, and has no video or
photo browser yet. **It has never run on a real iPhone**, only in Apple's simulator, so expect problems.

The [install guide](INSTALL.md#iphone-app) shows how to put it on an iPhone. If you try it, please say how it went in
[Issues](https://github.com/abhijitkar10/silverlab/issues).

## Using it

This describes the Android app.

- Tap the picture to focus. Either volume key takes a photo. The buttons in its corner change lens.
- Tap the exposure number to set it back to 0. Hold a film to read about it, or tap **All looks** for the guide.
- Films marked "Suits this light" fit the brightness, any faces, and scenes that are mostly green or blue.
- Tap the small picture to see your last shot, or **Photos** to see them all. Swipe to move between them.
- **Edit** changes the film or exposure of a photo, and **Compare** shows it in every look. Tap **Save copy** to keep your changes as a new
  photo. **Delete** moves a photo or clip to the phone's bin.
- **Poses**, in the corner of the viewfinder, shows outlines to copy: Instagram poses for men and for women, couples, friends, families,
  cafés, beaches and more. Pick one, line the person up with it, and swipe across the viewfinder for the next. **Flip** mirrors it. The
  outline isn't in your photo.
- **Flash** can be off, automatic or on. The phone tries the flash first to set the exposure, so a flash photo takes two or
  three seconds. It lights things close to you, and does little in sunshine.
- Under **Photos**, hold one to select several and share or delete them together. Drag the handle at the side to jump to a month.
- **Settings** has grid lines, a brighter screen for sunny days, a shutter sound, and saves a RAW file with each photo if you want one.
- **Very wide lens**, in Settings, keeps people near the edges of a 0.6x picture from looking stretched. It curves straight lines
  there a little, so switch it to **Straight lines** for buildings. RAW files aren't changed.
- **Open other**, under Photos, or Share from another app, develops a photo that Silverlab didn't take.

**Video:** choose a look, tap **Video**, then the red button. While recording you can still change lens, change the exposure
and tap to focus. When you stop, the clip is developed in the background. It then appears in your gallery and under
**Photos**, where you can play it, share it, or tap **Change look** to develop it again with another film or brightness.

Photos and videos are saved in `Pictures/Silverlab`.

## RAW files from other phones

Silverlab opens DNG files, which is how phones save RAW: from the sensor, or merged from several shots as Expert RAW and Apple ProRAW
do; uncompressed, or packed as lossless JPEG or JPEG XL. Files over 16 megapixels are averaged down.

It was tried on 38 files from 33 phones by Apple, Google, Samsung, Huawei, Xiaomi, OnePlus, realme, Motorola, Fairphone and Microsoft. One
of those files was damaged. The first try got the colours of 13 wrong, mostly because some phones describe their own colours wrongly.
Those causes are fixed, but it still can't read:

- lossy JPEG DNGs, such as the ones Lightroom makes to save space
- RAW from black and white sensors
- high dynamic range files saved as floating-point numbers
- Adobe's own JPEG XL files

Those open as the preview picture inside them, and Silverlab says so. A Huawei P10 Plus and a Fairphone 3 come out slightly tinted.

## Video: storage, heat and battery

Silverlab stores what the sensor saw as a **negative**, and develops it when you stop filming. That lets you change your
mind about the look later, but it costs more than normal video.

These were measured on a Galaxy S26 at the Standard size, in clips of about a minute of a bright, still scene. A busier scene
takes more storage.

| | From the sensor (RAW) | From the phone |
|---|---|---|
| Speed it could hold | 12 frames a second | 24 frames a second |
| Frames lost | 0 of 794 | 0 of 1,565 |
| Storage a minute, negative and clip | 210 MB | 720 MB |
| Time to develop the clip | 11 seconds | 15 seconds |

**RAW video is choppy on the S26.** It sends RAW at 24 frames a second for about three seconds, then slows to between 13 and
16, because its camera software converts every RAW frame on the main processor. Silverlab notices and switches to a steady 12,
which didn't lose a frame in two minutes. For smooth video, choose **The phone** in Settings. That adds the look on top of the
maker's own colour, sharpening and noise removal. Faster phones may do better in RAW.

| Size | Picture | Most the app aims to use, a minute |
|---|---|---|
| Small | 960 x 720 | 420 MB |
| Standard (default) | 1440 x 1080 | 910 MB |
| High | 2016 x 1512 | 1.6 GB |

After your first clip, Settings shows what it really used. The time you have left is shown beside the record button.

- **Heat and battery:** filming keeps the camera, graphics chip and storage busy, so expect a warm phone and a faster drain.
  After half an hour of test clips on the charger, the S26's battery was at 41 to 42 °C and the app was showing its heat
  warning. How fast filming drains the battery hasn't been measured. The app warns you when the phone gets hot, or when storage or battery run
  low. It stops and saves your clip before any of them becomes a problem, and tells you why.
- **Developing** pauses while the phone is hot or you're filming. If the app or phone restarts, unfinished clips
  are developed the next time you open Silverlab.
- **Negatives** are kept inside the app until you delete them in Settings, one by one or all at once. Removing the app deletes
  them too. Finished clips stay in your gallery.

**Settings** also lets you choose 12, 24 or 30 frames a second, turn sound off, delete each negative once its clip
is saved, develop only while charging, or use the phone's own processed picture, which is less work for a phone that can't
keep up.

## Auto edit

![Four photos on film, beside Auto edit's first choice for each](docs/edits.jpg)

Open a photo, tap **Edit**, then **Auto edit**. It works in three steps:

1. **Light.** Bright skies are held back and dark areas opened before the film sees the light, like dodging and burning
   a print in a darkroom. People in dim places get a little extra light, while a night sky stays dark.
2. **Colour.** It builds a colour lookup table (LUT) for that one photo, with the levels and colour strength it needs.
3. **Style.** It tries all ten styles on the photo and ranks them. A style gains points for suiting the scene and for
   separating its colours. It loses points for crushing shadows, blowing out highlights or shifting skin tones.

The best three are marked "Suits this photo". Change the strength, tap **Compare** to see them all, or pick **None** to
go back. Tap **New photos** to have every new shot edited automatically.

Photos you took with Silverlab open as **Original**, because they already have a film. You can still add another one. Other
pictures open on the film you last used, and have Original as a choice.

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

**Video** starts from the same RAW data as photos. For each frame, the graphics chip takes off the sensor's black level, joins
each group of red, green and blue pixels into one, shrinks the picture and stores it on a logarithmic curve, which keeps
detail in both shadows and highlights. That goes into a 10-bit video file, the negative. The look, noise removal, grain,
glow, sharpening and tape effects are only added when it is developed. Films and Reel 1974 run at 24 frames a second and the
rest at 30, unless the phone can't keep up or you choose otherwise. Clips are 4:3.

**White balance and exposure** are Silverlab's own. White balance finds the daylight or lamp that best explains the colours in
the RAW picture. Exposure looks at the RAW brightness, protects highlights, and sets the shutter and ISO itself.

### What still comes from the phone maker

RAW isn't completely untouched, and an app can't change these:

- The sensor joins its small pixels into 12-megapixel RAW frames before any app sees them.
- On the Galaxy S26, the dark corners of the lens are already corrected in the RAW data. If a phone says it hasn't done that, Silverlab
  brightens them with the lens map the phone provides.
- The phone's autofocus and stabiliser move the lens.
- The numbers that turn sensor colours into real colours are the ones the maker stores in the phone. Silverlab builds its
  own colours on top of them. On other phones, if those numbers lead to a white balance far from the phone's own, Silverlab
  uses the phone's.

Choosing **The phone** in Settings uses the maker's full processing instead. The app says so if a lens can't stream RAW fast
enough and it has to do this by itself.

### How accurate is it?

- **Film curves** were traced from the makers' data sheets and are tested to within 0.025 density: Kodak E-4050
  (Portra 400), E-7022 (Gold 200), E-4046 (Ektar 100), F-4017 (Tri-X), the VISION3 500T sheet (the stock CineStill
  800T is made from) and Fujifilm's Velvia 50 bulletin.
- **Grain ratings** are published for Tri-X, Velvia and 500T, and estimated for the rest. Colour strength, contrast,
  glow, crystal size and edge strength are tuned by eye.
- **White balance, exposure and noise removal** are set by eye. They haven't been measured against a colour chart.
- **Digicam colours** were fitted to RAW files and the JPEGs the cameras made from them: two Canons, seven Fujifilms,
  one Kodak and six Olympuses of that era. Tests check them to within 4 levels out of 255 on average. Very strong
  colours can be further off, and Sunny rests on a single photo. Noise and sharpening are set by eye.
- **Camcorder softness, colour smear, edge outlines and noise** follow measurements of real MiniDV, Video8 and Super 8
  recordings, listed under [Credits](#credits-and-licence). There are only one or two of each, so they stand for those
  cameras, not the whole format. No usable VHS recording was found: Fuzzy's softness and smear follow VHS's published
  limits, and its noise and waver are set by eye. So are all four looks' colours and brightness curves.

Expect close relatives, not copies.

## Build and modify

For the iPhone app, see [ios/README.md](ios/README.md). For Android you need JDK 21 and the Android SDK (platform 36). The first build also fetches the Android NDK, CMake and libjxl, and takes a few
minutes longer. With a phone connected:

    ./gradlew testDebugUnitTest installRelease

The release build is signed with your computer's debug key.
If you share your own version, use your own key and change `applicationId` in `build.gradle.kts`.

| File | What's in it |
|---|---|
| `Films.kt` | Every film, digicam and camcorder, and the guide. **Start here to change a look.** |
| `Grade.kt` | Auto edit: the styles, the ranking and reading LUT files |
| `Engine.kt` | The simulation that develops photos. Plain Kotlin, so it runs and tests without a phone |
| `engine.cpp`, `Native.kt` | The same loops over every pixel in C++, which phones use because it's about twice as fast. Change both together |
| `Look.kt` | A faster version of the same looks for the graphics chip, shared by the viewfinder and video |
| `Chip.kt` | Runs RAW frames and looks on the graphics chip |
| `Live.kt` | The viewfinder, and recording negatives with sound |
| `Negative.kt`, `Darkroom.kt` | The negative file, and developing it into a finished clip |
| `Light.kt` | White balance, exposure, video sizes, and when to warn or stop |
| `Merge.kt` | Lines up and merges dim-light bursts |
| `Dng.kt`, `Ljpeg.kt`, `jxl.cpp`, `Frame.kt` | Reading RAW files and sensor data |
| `Camera.kt`, `MainActivity.kt` | The camera and the screens |
| `ios/` | The iPhone app, in Swift. It has its own copy of the looks and the engine |
| `web/` | The [website](web/README.md), which runs the iPhone app's engine |

To add a film, copy one in `Films.kt`, change its numbers, then add it to `FILMS` and give it a row in `SHOTS`. The
picker, viewfinder, Compare and guide pick it up from there, and the tests check that grey stays grey.

If you change how pictures look, make the same change in `ios/Core`. `GoldenTest.kt` writes down what the Android engine makes of
some invented scenes, and the iPhone check compares its own results with that. The top of the file has the command.

## Known limits

- Frames in a burst are lined up to the nearest two pixels, which softens the finest detail slightly.
- With RAW saving on, the RAW file from a burst holds its first frame, not the merged one.
- Suggestions don't recognise places or objects, only light, faces and colour. They cover the films, not the other looks.
- Auto edit ranks styles with rules tuned by eye on about 30 photos, so treat its choice as a suggestion.
- Auto edit is gentler on photos with people, but it mostly notices faces turned to the camera, and misses some of those.
- The viewfinder and video use simpler grain, glow and edges than photos, to keep up with the camera. Auto edit is for
  photos, and only shows once one is taken.
- Video from RAW looks softer than the phone's own, because nothing sharpens it first.
- Sound is within about 50 thousandths of a second of the picture, and starts up to a second into a clip.
- Flash was only tested in daylight on the S26, where it lit nearby shade slightly. It hasn't been tried in the dark.
- Video can't merge several shots like photos do, so it is noisier in dim light.
- Wide lenses bend straight lines slightly, and Silverlab doesn't correct that.
- The picture freezes for a moment when you change lens while recording. You can't switch between the front and back cameras.
- Leaving the app ends the clip. If the app crashes while filming, the last seconds are lost and the rest is recovered.
- Changing a clip's look saves another clip, and leaves the first one.

## Credits and licence

The code is under the [MIT licence](LICENSE), so you can use, change and share it, including commercially.

The example photos, and the ones the digicams were fitted to, are public domain (CC0) files shared by contributors to
[raw.pixls.us](https://raw.pixls.us), plus a CC0
[flower photo](https://commons.wikimedia.org/wiki/File:Garden_cosmos,_Charlton_MA_2026-07-13.jpg) from Wikimedia Commons.

Five of the edit styles started from [Remotion's LUT recipes](https://github.com/remotion-dev/remotion/tree/main/packages/luts)
by Jonny Burger, also MIT ([notice](src/main/assets/NOTICE.txt)).

On Android and the website, JPEG XL files are read by [libjxl](https://github.com/libjxl/libjxl), under the BSD licence. All notices are in
[NOTICE.txt](src/main/assets/NOTICE.txt), and in both apps under Settings.

The camcorders were measured from CC0 recordings on the Internet Archive:
[out_20190702](https://archive.org/details/out_20190702) and
[jr_aerotow_2004](https://archive.org/details/jr_aerotow_2004) (MiniDV),
[Valbondione 1991](https://archive.org/details/19910825-valbondione) (Video8), and
[The streets of South Minneapolis 1978](https://archive.org/details/thestreetsofsouthminneapolis1978) and
[Vet Times, Pierce College 1974](https://archive.org/details/vettimespiercecollege1974) (Super 8 and 8 mm). None of that footage is in this project.

This project is not affiliated with or endorsed by Kodak, Fujifilm, CineStill, Canon or Olympus. Their names are only
used to say what each look resembles.
