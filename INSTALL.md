# Installing Silverlab

- [Android](#android): about a minute, on the phone itself
- [iPhone](#iphone): use the website, with nothing to install
- [iPhone app](#iphone-app): an early test version, and you need a computer

Silverlab is free, has no ads and needs no account of its own.

## Android

You need Android 11 or newer.

1. On your phone, tap **[Download Silverlab for Android](https://github.com/abhijitkar10/silverlab/releases/latest/download/Silverlab.apk)**.
   If your browser warns about this kind of file, choose to keep it.
2. Open the downloaded file, from the notification or your Downloads folder.
3. The first time, Android asks if your browser may install apps. Tap **Settings**, switch it on, and go back.
4. Tap **Install**, then **Open**, and allow the camera.

**To update,** download it again and install it the same way. Your photos and settings stay.

### If it doesn't install

| What you see | What to do |
|---|---|
| **Samsung:** "Auto Blocker" stops it | Open Settings, **Security and privacy**, **Auto Blocker**, and switch it off. Install Silverlab, then switch it on again. |
| "Unsafe app" or "Play Protect" | Android doesn't know this app, as it isn't in the Play Store. Look for **More details**, then **Install anyway**. The [code is public](https://github.com/abhijitkar10/silverlab) if you want to check it first. |
| The developer isn't verified | Google is adding this check country by country, and Silverlab isn't registered yet. [Google explains](https://developer.android.com/developer-verification) how to allow such apps. It takes a day the first time. |
| "App not installed" | Free some storage. If you have a Silverlab from somewhere else, such as one you built yourself, remove that first. Removing it also deletes its settings and unfinished clips, but not your saved photos. |
| It says the phone doesn't share RAW | The app still works. It starts from the phone's own picture for that lens. |

## iPhone

1. Open **[abhijitkar10.github.io/silverlab](https://abhijitkar10.github.io/silverlab/)** in Safari.
2. Tap **Choose a photo** or **Take a photo**, pick a look, then tap **Save photo** and **Save Image**.
3. To keep it like an app, tap Share in Safari, then **Add to Home Screen**. It then works without internet too.

Photos never leave the iPhone. Safari only gives websites the finished photo, not what the sensor saw, so very bright and very dark places
keep less detail. For the best quality, take a RAW photo, save it to Files, and use **Open a RAW file**.

## iPhone app

**Nobody has tried this on a real iPhone yet,** so it may crash or get colours wrong. It takes photos only. You need iOS 17 or
newer, a Windows PC or a Mac, a cable, and an Apple account (a free one works).

Apple only allows easy installs from the App Store, and Silverlab isn't there yet. Until then a free tool called Sideloadly can put it
on your iPhone. It's made by other people, not by us, and it asks for your Apple account to sign the app. **Use a spare Apple account**
if you'd rather not give it your main one.

1. On the computer, download **[Silverlab for iPhone](https://github.com/abhijitkar10/silverlab/releases/latest/download/Silverlab-iPhone.ipa)**
   and [Sideloadly](https://sideloadly.io). Install Sideloadly, with anything else it asks for.
2. Connect the iPhone with the cable and tap **Trust** on it.
3. Drag `Silverlab-iPhone.ipa` into Sideloadly, enter your Apple account, and press **Start**.
4. On the iPhone, open Settings, **General**, **VPN & Device Management**, tap your Apple account, and trust it.
5. In Settings, **Privacy & Security**, switch on **Developer Mode**. The iPhone restarts and asks you to confirm.
6. Open Silverlab and allow the camera.

**It stops working after 7 days** with a free Apple account. Sideloadly can renew it by itself while your computer is on, or you can
repeat step 3. When you're done with Silverlab, switch Developer Mode off again.

If you have a Mac with Xcode, you can [build it yourself](ios/README.md#getting-it-on-an-iphone) and skip Sideloadly.

## Something went wrong?

[Tell us here](https://github.com/abhijitkar10/silverlab/issues), with your phone's model and what you saw on the screen.
