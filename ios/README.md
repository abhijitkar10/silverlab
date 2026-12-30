# Silverlab for iPhone

The same film looks as the Android app, on photos made from what the iPhone's sensor saw (RAW). It needs iOS 17. **Nobody has tried it on a real iPhone yet**: so far it has only run in Apple's simulator, on a drawn test picture.

## What it does

- Takes RAW photos with every back camera and the front one, each with its own button. Silverlab, not the iPhone, makes the colour, exposure and noise decisions.
- In dim light it takes 4 to 8 RAW photos in a row and merges them.
- Shows the film live in the viewfinder.
- Changes the film or exposure of a photo afterwards, compares all looks, edits by itself (Auto edit) and takes your own .cube LUTs.
- Opens pictures and RAW files from Photos and Files.
- Saves JPEGs to Photos, and the RAW (DNG) too if you like.
- Pose outlines, grid lines, timer, flash, tap to focus, volume buttons as a shutter.

It collects nothing and never uses the internet.

## What to know

- **No video yet.** iPhones don't give apps RAW video, except ProRes RAW on a few models. The camcorder looks work for photos.
- **The viewfinder isn't RAW.** iPhones only give apps processed video. Silverlab undoes that as well as it can and puts the film on top, so the photo's colours and brightness can differ a little.
- **Not every camera gives apps RAW.** Then the app says so, and starts from Apple ProRAW, which the iPhone has already merged and cleaned up, or else from the iPhone's finished photo.
- RAW photos are 12 megapixels, also on iPhones with 48, because that's what they give apps as plain RAW.

## Getting it on an iPhone

There's no App Store or TestFlight version, as that needs a paid Apple Developer account. The [install guide](../INSTALL.md#iphone) shows the easiest way, from a Windows PC or a Mac. To build it yourself you need a Mac with Xcode:

```sh
brew install xcodegen
cd ios && xcodegen && open Silverlab.xcodeproj
```

Choose your own team under Signing & Capabilities, connect the iPhone and press Run. With a free Apple account the app stops working after 7 days, until you run it again.

Every change is also built by [GitHub Actions](https://github.com/abhijitkar10/silverlab/actions/workflows/ios.yml), which keeps screenshots and an unsigned app (`Silverlab-unsigned.ipa`). An iPhone won't install that file until it's signed.

## For developers

- `Core/` is the photo engine, a Swift port of the Android one. `Core/API.md` lists what it offers. `swift run -c release Check` compares it with the Android engine's results; this needs no Xcode.
- `App/` is the camera, the viewfinder (Metal) and the screens. The simulator has no camera, so `TestScene.swift` draws a scene and writes it as the DNG an iPhone would.
- `AppTests/` checks what the app adds to the engine. `AppUITests/` uses every screen and keeps screenshots.
- The project file is made from `project.yml`, and the pose drawings are the Android app's own (`src/main/assets/poses`).
