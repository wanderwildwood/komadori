# <img src="screenshots/icon-512.png" width="44" height="44" alt="" align="absmiddle"> komadori

駒撮り · stop motion

A stop-motion camera for Android. It reaches every rear lens the phone has, and holds
the exposure, focus and color for the whole film, so frames shot days apart still match.

We made it for our own stop-motion work. It's free and open source.

<p>
<img src="screenshots/capture.png" width="49%" alt="The capture screen over a film of a felted bear holding a small carved wooden spoon: exposure locked (Lock · on), onion skin on (Onion 1) with the previous frame showing faintly over the live picture, the round shutter and the Review, Play, Compare, Undo shot and Tools buttons on the right.">
<img src="screenshots/review.png" width="49%" alt="Review for a film called spoon study, 130 frames and 5.4 seconds: the current frame on the left, with a strip of thumbnails, Prev, Play and Next, then Reshoot, Insert, Move and Delete, and Timing, Frames, Export and More.">
</p>
<p>
<img src="screenshots/frames.png" width="49%" alt="The Frames view of the same film, a grid of numbered frames with five of them selected, and Copy, Cut, Move, Delete and Hold along the bottom.">
<img src="screenshots/tools.png" width="49%" alt="The Tools sheet open over the capture screen: Self-timer, Interval and Test shots, then Manual controls, Focus lock, Focus peaking, Histogram and Focus pull, then Guides, Level and Reference picture.">
</p>

## What it does

- **Every lens.** It finds the rear lenses Android leaves off its list, and names each by
  its focal length.
- **One exposure for the whole film.** Lock once, and exposure, focus and white balance
  stay put. The lock is kept with the film.
- **Onion skin**, drawn guides with a tick for each frame, a level, focus peaking and a
  histogram.
- **Interval and auto shoot**, a self-timer, and the shutter on the volume keys, a
  Bluetooth remote or Dragonframe's keypad.
- **Review.** Step, play, reshoot, insert, move, hold and delete frames, with Undo and
  Redo.
- **RAW** beside each frame, on any lens that offers it.
- **Export** to MP4 on the phone, or as an ffmpeg recipe for a computer.
- **Warnings** when the exposure drifts or the camera has been knocked.

How it works, with pictures: <https://wanderthe.dev/stop-motion/>

## Get it

Download [komadori.apk](https://github.com/wanderwildwood/komadori/releases/latest/download/komadori.apk)
and open it on the phone. Android 12 or later. That link always points at the newest
release, and each release has a `.sha256` beside the APK.

For updates, add this repository to [Obtainium](https://github.com/ImranR98/Obtainium).

Tested on the Xiaomi 17 Ultra, Pixel 4a and Mudita Kompakt.

## Build

    ./gradlew assembleDebug
    ./gradlew testDebugUnitTest

Signing keys live in `signing/`, which is gitignored. A release build without them comes
out unsigned.

## More

- [Screen by screen](docs/SCREENS.md): every control, and why it is the way it is.
- [Notes](docs/NOTES.md): how a film is kept on disk, what was measured on the phone, and
  how the app is tested.
- [Known issues](docs/KNOWN-ISSUES.md) and [attribution](docs/ATTRIBUTION.md).

## License

GPL-3.0-only. Copyright © wander wildwood. See `LICENSE`.

The chroma key is derived from OBS Studio (GPL-2.0-or-later) and two details of the
focus handling from Open Camera (GPL-3.0-or-later).
