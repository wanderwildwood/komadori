# <img src="screenshots/icon-512.png" width="44" height="44" alt="" align="absmiddle"> komadori

駒撮り · stop motion

A stop-motion camera for Android. It reaches every rear lens the phone has, and holds
the exposure, focus and color for the whole film, so frames shot days apart still match.

We made it for our own stop-motion work. It's free and open source.

<p>
<img src="screenshots/capture.png" width="49%" alt="The capture screen over a film of a felted bear holding a small carved wooden spoon: onion skin on (Onion 1) at the top left with the previous frame showing faintly over the live picture, exposure locked (Lock · on) at the bottom left, the film's rate and length over a line with the camera's settings at the bottom center, the round shutter and the Review, Play, Compare, Undo shot and Tools buttons on the right.">
<img src="screenshots/review.png" width="49%" alt="Review for a film called spoon study, 130 frames and 5.4 seconds: the current frame on the left, with a strip of thumbnails, Prev, Play and Next, then Reshoot, Insert, Move and Delete, and Timing, Frames, Export and More.">
</p>
<p>
<img src="screenshots/frames.png" width="49%" alt="The Frames view of the same film, a grid of numbered frames with five of them selected, and Copy, Cut, Move, Delete and Hold along the bottom.">
<img src="screenshots/tools.png" width="49%" alt="The Tools sheet open over the capture screen: Self-timer, Interval, Auto shoot, New frames hold, Exposure passes, Bash light, Do Not Disturb and Test shots, then Manual controls and Focus lock.">
</p>

## Why it exists

Many phones list only some of their rear lenses, and a camera app that trusts the list
finds one lens and stops there. komadori also tries the ids the list leaves out, and the
lenses behind each combined camera, so every lens the phone will open shows in the picker.

On the Xiaomi 17 Ultra, where it began, the list names two cameras and leaves three
lenses off. All three open, shoot at full size and give manual control and RAW. That was
measured on the phone, as were the other numbers on this page.

The second reason is drift. A phone decides the exposure again for every picture, and in
a film that shows as flicker. komadori makes the camera decide once and hold to it.

## Shooting

The picture fills the screen. By default it shows only the picture, the shutter, a
Controls button and the frame count; Controls brings out the rest, and the choice is
remembered.

- **Lens picker.** Each lens is named by its focal length (35mm equivalent), not a
  camera number.
- **Exposure lock.** Let the camera find the exposure, then lock it. The app reads back
  what the sensor used and shoots every later frame with those same values: shutter, ISO,
  focus, white balance and the color processing. Stabilization is off for every frame.
  The lock is saved with the film and comes back when the film is opened again.
  On a lens without manual exposure control the camera holds its own exposure and white
  balance instead, and the lock says so; the shutter, ISO and warmth sliders and the
  exposure passes need the pinned values and stay off there.
- **Manual focus, shutter, ISO and warmth** on top of the lock, to follow changing light
  without starting over.
- **Focus.** Tap to focus, press and hold to lock it. Focus pull steps between two set
  points, one step a frame, for a subject that moves toward the camera.
- **Onion skin.** Up to three earlier frames, fading with age, or a difference view
  where only what moved shows.
- **Guides and drawn marks.** Draw a path on the screen and it gets a tick for each
  frame, with the next one lit. There is a mask for the film's shape, a level, focus
  peaking, a histogram and a live green-screen key.
- **Reference.** Up to three still pictures, each at its own strength, or a video, laid
  faintly over the live view. A video steps along with the frame numbers.
- **Interval, auto shoot and self-timer.** Interval takes a frame every 0.3 seconds to a
  minute. Auto shoot runs at 8 to 30 frames a second for a shot where the world moves and
  the puppet holds still. The self-timer gives a hand time to leave the picture.
- **Shutter** on the volume keys, a Bluetooth remote or Dragonframe's Bluetooth keypad.
- **Play** loops the last few frames over the live view at the film's own speed.
- **RAW.** A DNG beside each frame, on any lens that offers it.
- **Exposure passes.** With the exposure locked, each press can also take a darker and a
  brighter picture, kept with their frame.
- **A clean picture on a monitor.** A USB-C monitor shows the frame with nothing over it.
- **Do Not Disturb.** A switch in Tools keeps the phone quiet while komadori is in
  front, with a Do Not Disturb rule of its own that ends on the way out, or after a crash.
  Your own Do Not Disturb and its schedules are never changed.
- **Warnings** when the exposure has drifted, when the camera has been knocked (it can
  tell a moved camera from a moved puppet), when the phone is heating up, and when the
  battery or the card will run out during an interval run.

The frame size is set on the film, not the app, and can't change once the film has
frames in it, because a film of two sizes exports distorted.

## Review

A strip of frames slides past a fixed marker. Tap the picture to see it at full size,
which is the only honest way to judge sharpness.

- **Reshoot, insert, move, delete and hold** the frame on screen, or hold a frame in the
  strip and drag it to a new place.
- **Retake** sets a frame or a stretch aside to shoot again. Every take is kept and can
  be swapped back in.
- **Frames** shows the whole film as numbered thumbnails. Select any of them, together
  or scattered, then copy, cut, move, delete or hold them, within a film or into another.
- **Undo and Redo** cover every edit, fifty deep. The history is kept with the film, so
  it is still there after the app is closed.
- **Timing.** One rate for the film and a hold count for each frame, set in a panel that
  stays open while the film plays.
- **Title cards**, and **Adjust picture** for brightness, contrast and color on a frame
  or a run. Adjustments are applied at export; the photographs are never changed.
- **Flicker report.** Measures every frame's brightness, lists the ones that stand out
  and can match them to their neighbors.
- **Sound and a dope sheet.** Add a sound file, see the film against its waveform, mark
  beats and write a note on a frame. A silent film has a dope sheet too, and the camera
  counts down to the next note.
- **Scenes.** Name the frame a scene starts at. A scene can be gone to, renamed, moved
  earlier or later, joined to the one before, or exported alone.
- **Narration.** Record a line while the film plays from a frame. Each line stays with
  its frame and is mixed with the film's sound in the movie. This is the only use of the
  microphone, and the phone asks before the first line.
- **Export** to MP4 on the phone, or as an ffmpeg recipe to run on a computer.

A deleted film waits in Recently deleted for 30 days before it is removed.

## Films and settings

Settings sit in three short places, by the moment they are wanted. **Tools** is one tap
from the controls and opens over the live picture, so a guide or the level shows the
moment it is switched on. **Film**, opened by the film's name, holds its name, note,
sound, shape and green screen, then every film as a card with its first frame, length
and rate. **Settings** is for what is set once and left: frame size, RAW, the shutter
sound and the look of the onion skin.

## How a film is kept

Each film is a folder of ordinary files:

    projects/<date and name>/
      frame_0001.jpg ...     the frames, in order
      frame_0001.dng ...     only when RAW is on
      timing.txt             the rate, the exposure lock and a hold for each frame
      marks.txt              the drawn guides
      applied.log            what each frame was shot with
      export.txt             the list ffmpeg reads

Every edit that renumbers frames writes down its plan before it moves a file, so it can
be finished or rolled back exactly if the phone dies halfway.

## Measured on the phone

A few things turned out differently than expected, on the Xiaomi 17 Ultra:

- **The lock is worth it.** Over thirty frames, brightness varied six to eighteen times
  less with the exposure locked than without.
- **About 3.4 frames a second is the ceiling** for full stills, and a smaller frame size
  does not raise it. That is why the interval stops at 0.3 seconds, and why auto shoot
  takes its frames from the video stream.
- **RAW is cheap.** A 4096x3072 DNG comes to about 4.6 MB.
- **A settled rig moves 0.3 to 3 pixels** between frames, so the camera-movement warning
  is set at about 5.
- **Turning optical stabilization off made no measurable difference** on a steady rig.
  It stays off anyway.

The full account is in [the notes](docs/NOTES.md).

## Get it

Download [komadori.apk](https://github.com/wanderwildwood/komadori/releases/latest/download/komadori.apk)
and open it on the phone. Android 12 or later. That link always points at the newest
release, and each release has a `.sha256` beside the APK.

For updates, use [Obtainium](https://github.com/ImranR98/Obtainium): on the phone,
[add komadori to Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/wanderwildwood/komadori) in one tap,
or paste this repository's address into it.

Tested on the Xiaomi 17 Ultra, Pixel 4a and Mudita Kompakt.

How it works, with pictures: <https://wanderthe.dev/komadori/>

## Build

    ./gradlew assembleDebug
    ./gradlew testDebugUnitTest

The arithmetic that matters (interval timing, focus pull, the level, frame matching,
export timing, reordering) is in plain functions with unit tests. On a phone, a
debug-only harness shoots, edits and reorders real films and checks every file by its
hash; a second check fires the same hooks at the release build to prove they do nothing
there.

Signing keys live in `signing/`, which is gitignored. A release build without them comes
out unsigned.

## More

- [A guide](docs/GUIDE.md): your first film, step by step, then the deeper tools. It is in the
  app too, under About.
- [Screen by screen](docs/SCREENS.md): every control, and why it is the way it is.
- [Notes](docs/NOTES.md): how a film is kept on disk, what was measured on the phone, and
  how the app is tested.
- [Known issues](docs/KNOWN-ISSUES.md) and [attribution](docs/ATTRIBUTION.md).

## License

GPL-3.0-only. Copyright © wander wildwood. See `LICENSE`.

The chroma key is derived from OBS Studio (GPL-2.0-or-later) and two details of the
focus handling from Open Camera (GPL-3.0-or-later).
