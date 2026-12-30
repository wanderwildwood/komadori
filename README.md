<img src="screenshots/icon-512.png" width="96" alt="">

# komadori

A stop-motion camera that reaches every rear lens the phone will open, and holds one exposure for the whole film. For phones with Android 12 or later.

| | |
|---|---|
| ![The capture screen](screenshots/capture.png) | ![Review](screenshots/review.png) |
| ![Frames](screenshots/frames.png) | ![Tools](screenshots/tools.png) |

## Features

- **Every lens:** named by focal length, including ones the phone leaves off its own list.
- **Exposure lock:** shutter, ISO, focus and white balance held from the first frame to the last, and kept with the film.
- **Onion skin:** up to three earlier frames, or a view where only what moved shows.
- **Guides:** drawn paths with a tick for each frame, a mask, a level, focus peaking and a green-screen key.
- **Shutter:** the volume keys, a Bluetooth remote or Dragonframe's Bluetooth keypad; or on a timer.
- **Review:** reshoot, insert, move, hold and retake, with undo and redo fifty deep.
- **Sound:** a sound file, a dope sheet, scenes and narration.
- **Export:** MP4 on the phone, or an ffmpeg recipe for a computer. RAW beside each frame if you want it.

Your first film, step by step: [the guide](docs/GUIDE.md). Everything it does, and what was measured: [the details](docs/DETAILS.md).

## Good to know

On a lens without manual exposure control, the camera holds its own exposure and white balance instead, and the lock says so. Other limits are in [known issues](docs/KNOWN-ISSUES.md).

## Install

Download [komadori.apk](https://github.com/wanderwildwood/komadori/releases/latest/download/komadori.apk) and open it on the phone. For updates, use [Obtainium](https://github.com/ImranR98/Obtainium).

## Privacy

No account, no ads, no tracking and no internet permission. Your films stay on the phone, in the app's own folder. The full list is in the [privacy policy](PRIVACY.md).

## Building

```
./gradlew assembleRelease
```

Without a signing key of your own in `signing/`, the APK comes out unsigned.

## Credits and license

The chroma key is derived from [OBS Studio](https://github.com/obsproject/obs-studio) (GPL-2.0-or-later), and two details of the focus handling from [Open Camera](https://opencamera.org.uk/) (GPL-3.0-or-later). The rest is in [attribution](docs/ATTRIBUTION.md). With pictures: [wanderthe.dev/komadori](https://wanderthe.dev/komadori/).

[GPL-3.0](LICENSE). Questions and ideas: [Discord](https://discord.gg/UMW8yJg7dQ).
