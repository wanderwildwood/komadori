# <img src="screenshots/icon-512.png" width="44" height="44" alt="" align="absmiddle"> komadori

駒撮り · stop motion

A stop-motion capture app for Android phones, built because Stop Motion Studio
reaches only some of a phone's lenses and this one reaches all of them.

`com.wanderwildwood.komadori` · release-signed from its first install · Android 12+
(API 31), developed against Android 16 / API 36.

<p>
<img src="screenshots/capture.png" width="49%" alt="The capture screen over a film of a felted bear holding a small carved wooden spoon: exposure locked (Lock · on), onion skin on (Onion 1) with the previous frame showing faintly over the live picture, the round shutter and the Review, Play, Compare, Undo shot and Tools buttons on the right.">
<img src="screenshots/review.png" width="49%" alt="Review for a film called spoon study, 130 frames and 5.4 seconds: the current frame on the left, with a strip of thumbnails, Prev, Play and Next, then Reshoot, Insert, Move and Delete, and Timing, Frames, Export and More.">
</p>
<p>
<img src="screenshots/frames.png" width="49%" alt="The Frames view of the same film, a grid of numbered frames with five of them selected, and Copy, Cut, Move, Delete and Hold along the bottom.">
<img src="screenshots/tools.png" width="49%" alt="The Tools sheet open over the capture screen: Self-timer, Interval and Test shots, then Manual controls, Focus lock, Focus peaking, Histogram and Focus pull, then Guides, Level and Reference picture.">
</p>

**Tested on:** Xiaomi 17 Ultra (where it began, and the phone it is most tested on),
Pixel 4a, Mudita Kompakt.

## Why it exists

Many phones list only some of their rear lenses. `getCameraIdList()` advertises a
logical camera, or a couple of ids, and an app that trusts that list finds one rear lens
and concludes the rest are unreachable. komadori also probes ids the list leaves out and
the physical lenses behind each logical camera. A lens that will not open on its own is
reached through its logical camera, as a stream of that camera, so every lens the phone
exposes appears in the picker.

On the Xiaomi 17 Ultra (14mm ultrawide, 23mm main on a 1"-type sensor, 75mm tele) the
list names two ids and the other three lenses are unlisted. Ids 2, 3 and 4 open
perfectly well and capture at full resolution, with manual sensor control and raw on
every one. That was measured on the phone, not taken from a spec sheet. The rest of the
measurements below come from that phone too.

## The shooting screen

Few things on the screen, and the rest one tap away. The picture is the whole screen,
under the camera hole too, and the controls float over its edge, each on its own small
surface, with no bar behind them. By default it shows only the picture (with its onion
skin), the shutter, a **Controls** button and the frame count. Controls shows the rest
and the choice is remembered: the lens picker and Lock with the film's rate and length
on top; Onion under them at the left edge, with its strength as a vertical slider
directly beneath it, under a thumb (with Onion off the slider goes and the button
stays); Play, Compare, Undo shot and Tools along the bottom; Hide, the shutter and
Review (the last frame and the count) beside them. Every button keeps its word, with a
small line-drawn icon to go with it. While the exposure is locked the lens
picker closes in on the lens in use and shows only that, since a lock belongs to the
lens it was taken on; unlocking opens it out again. Warnings and a battery or card about
to run out still reach the screen while the controls are hidden, and a running interval
shows a bar with a Stop.

The look is plain: a charcoal ground, surfaces with a thin edge, clay for the shutter
and the one main action, moss for anything switched on, set in Zen Kaku Gothic New.
Every pair that has to be told apart is measured for lightness, so it reads on an
E Ink screen too.

- **Lens picker**, labeled by computed 35mm equivalent rather than camera id
- **Exposure lock** by harvest-then-pin: run auto, lock it, read back what the sensor
  actually applied, then drive every later frame from those literal values with
  `CONTROL_MODE_OFF`. Asking for manual cold gives a guess; this gives the exposure
  the scene wanted
  Exposure, ISO, focus, white-balance gains, the color transform, the processing
  stages, tonemap, black level, post-raw sensitivity boost and antibanding are held,
  each checked against what the lens admits first. Optical and
  electronic stabilization are off in *every* request, locked or not — stabilization
  exists to hide a moving camera and this one is clamped down deliberately, though see
  below for what that is actually worth. Unlocking keeps the previous values so the
  exact exposure a shoot began with can be restored, rather than re-harvested into a
  slightly different one
- **Shooting resolution**, set on the film rather than on the app and refused once a
  film has frames in it, because a film of two sizes exports distorted with no
  warning. Only sizes every lens can shoot are offered, so the lens can still be
  changed mid-film — which matters more than it sounds: on the Xiaomi 17 Ultra,
  4080x3064 is the largest size all three lenses share, and one step down from maximum the tele's sixteen-pixel narrowness
  cannot arise at all. Raw gets no choice; the sensor offers exactly one RAW size per
  lens, so a DNG stays full resolution whatever the JPEG is set to
- **Self-timer** of 3, 5 or 10 seconds before a frame you press for — for getting a
  hand out of the shot, and for letting a rig that has just been touched come to rest.
  Distinct from the interval, which is an unattended cadence
- **Interval** from 0.3s to a minute. The fast end is measured, not chosen: see below
- **Manual focus, shutter, ISO and warmth**, layered on top of the lock so light can
  be compensated for without unlocking and losing everything else. Focus is reachable
  unlocked; the other three adjust what the lock measured and are gated on it
- **Tap to focus, press and hold to lock it** — a white square marks the point and the
  phone gives one tick, so the confirmation can be felt without looking up from the
  puppet. Once locked a stray tap will not move it
- **Focus follows the locked subject** and says when it has drifted soft. It never
  drives the lens: focus depends on distance, not position in frame, so a hand lifting
  stays sharp by itself — and this lens reports *approximate* distance calibration, so
  re-seeking would not return the same distance twice and the film would pulse
- **Focus pull** for the case a lock genuinely cannot cover, a subject moving toward or
  away from the camera. Both ends are set by focusing on them for real, then focus
  steps between them once per frame, evenly or eased
- **A level**, with a horizon line across a set and a bullseye for rostrum work, where
  roll is meaningless because the camera points along the axis it would roll about.
  Calibrate-and-subtract, because a rig is never truly level
- **Focus peaking**, a **live histogram** with clipping warnings, and a **live chroma
  key** for judging a green screen at the rig
- **Test shots** kept aside from the film, in `.tests/`
- **Onion skin**, up to three ghosts fading with age, or a difference blend where
  identical pixels go black and anything that moved glows
- **Guides and a delivery aspect mask** — the sensor is 4:3 and the films are 16:9
- **Interval capture** with a visible countdown: choose the rate in Tools, the shutter
  starts it, and a bar over the picture says it is running and offers Stop (the shutter
  stops it too)
- **Auto shoot**, for a puppet that holds a pose while the world around it moves: the
  camera shoots by itself in real time, at 8 to 30 frames a second (the film's own rate
  to begin with), until Stop or for a set length of film, so the shot cuts in at the
  film's own pace. Focus, exposure and color are held for the run. Its frames come from
  the camera's video stream: the film's shape, a little softer than a full still. They
  join the film as ordinary frames and the whole run is one step for Undo. A phone that
  could not hold the rate says so afterwards and offers the rate it did hold; the
  exports bring the run's smaller frames up to the film's size
- **Shutter** on volume keys and Bluetooth remotes, with a flash and a sound
- **Drift warning** after every frame, and a check across the whole film
- **Camera-movement warning**, which is the other half of that. A knocked tripod is
  the failure that ruins a shoot silently, and nothing in post fixes it. Nine textured
  patches are matched independently between consecutive frames: agree on one offset and
  the camera moved, disagree and it was only the puppet
- **Pinch to zoom** the live view, up to 4x; tap the chip to reset. Only the preview is
  magnified: what is captured does not change
- **Play** under the picture (with the controls shown) plays the last 6, 12 or 24 frames (or all of them)
  over the live view at the film's own timing, in a loop until it is stopped. While it
  plays the chip reads Stop; the shutter stops it too, and takes its frame with the same
  press. Settings can have it go back and forth instead, or play once
- **Reference picture** held faintly over the live view, with its strength set in Tools.
  It belongs to the film and is never part of a frame or an export
- **Shoot-day safeguards.** Before an interval run the app estimates how long the battery
  and the card will last and warns when either would run out within six hours; the
  battery is judged only from a measured drain. The last frame saved whole is written down
  after it is saved, so after a crash the app can say if the newest frame lacks its raw
- **Thermal warnings**, because a rostrum session holds a preview open for an hour and
  the HAL changes behavior behind a locked exposure once the phone throttles
- **Drawn marks with increment ticks** — an arc says where a puppet travels, the ticks
  say how far it goes each frame, and the one for the frame about to be shot is lit

## Review

A filmstrip carousel dragged past a fixed center marker, as SMS does it. Tap the
picture for a 1:1 crop — the only reliable way to judge sharpness, since any
fit-to-screen view of a 12-megapixel frame hides exactly the softness being looked
for. Close, the film's name with its frame count and length, Undo and Redo are on a line
of their own, so nothing lies over the picture but the status line, as a caption along
its foot.

Under the strip there is one large transport line (Prev, Play, Next; Play is the widest
and reads Stop while the film runs; hold Prev or Next for the first or last frame), and
then two labeled groups of four, one tap each: **Frame 12** (Reshoot, Insert, Move, Delete)
for the frame on screen, and **Film** (Timing, Frames, Export, More). Everything else that
can be done to a frame is under More: Hold, Copy, Cut, Paste, Adjust picture, the title
card, the flicker report, the dope sheet, Range and the exposure and movement checks. No
button on these lines is less than 48dp high. Each keeps its word, with its line-drawn
icon over it; Timing, whose name has the film's rate under it, has its icon beside the two
lines, and where a button has room for only one of the two, the word stays. On a phone on its side everything but the picture is a
column down the right (about 46% of the width, wider if large text needs it, never more than
half): the header line, the strip with smaller thumbnails, and the groups. Upright, the
header is along the top, the bar along the bottom and the picture fitted between them,
and the picture's room is kept tall enough for a four-to-three frame at the full width
before the buttons are given any more height. On a screen too short for the three lines
they scroll rather than shrink. A menu opened in the column (More, Move, Range) lists one
entry to a line at the column's full width and scrolls above its Close button; under the
picture it keeps its two-up grid. Which arrangement a screen gets is a pure rule
(`ReviewLayout.arrange`), tested from 320x533 to 411x891 upright and 533x320 to 891x411
on its side, and it is run again whenever the screen changes size. The groups and the
menus are built from one table (`ReviewActions.kt`), and a test holds the old
eighteen-entry Edit list against it, so a rearrangement cannot drop an action.

**Export** is its own page. It says what the film is first: frames, frames with holds,
rate and length, the frame size (and a warning if two lenses left two sizes or a frame
cannot be read), whether a sound track is attached, how many frames carry a picture
adjustment, and whether the green screen is on. Then one button, **Make the video
(MP4)**, which encodes on the phone to a place you pick, with progress and Cancel, and
afterwards says where it was saved and offers Share. Under it, for a computer, the
**ffmpeg recipe**: "Write the recipe files" writes `export.txt` and
`export-command.txt` beside the frames and names them, and "Share the two files" and
"Copy the command" get them off the phone. Those two wait for a recipe written while
the page is open, so a stale one from before an edit is never what gets shared. The
green screen is keyed by the recipe only; the video made on the phone keeps the green,
and the page says so. Sharing the files goes through a FileProvider that can name
files under the films folder and nothing else.

- **Undo** and **Redo** at the top of Review walk one history of every edit to the
  film: shots, reshoots and inserts, deletes, cuts, pastes, moves and drags, holds,
  picture adjustments, labels and title cards. Fifty edits deep; the history is kept
  with the film, so it is still there after the app is closed, and a line over the foot
  of the picture says what the last Undo or Redo did. A deleted frame, or the take a reshoot
  replaced, waits in the history with its raw until the edit falls off the end. The
  camera's **Undo shot** is the same Undo, when the last edit was a shot. A frame
  deleted before the history existed (left in `.trash/` by 0.27.0) is taken into it
  the first time the film is opened, so Undo still brings it back. (Exposure
  match has its own Restore, and is not in the history.)
- Delete also offers **Undo** on screen for a few seconds; move, reshoot in place,
  insert mid-film
- **Drag to reorder**: hold a frame in the strip to lift it, drag it along (the strip
  scrolls when the finger is held at an edge), and let go where the marker says it
  will land ("frame 12 goes after 13"). A frame let go over "Drop here to delete" is
  deleted, with the same Undo. Move also has "Move to…" for a frame number. Both end
  in one function that hands an order to the journaled reorder (`Reorder.kt`), the
  same one a range move uses, with the holds and per-frame data in that order; a frame
  dropped where it already is writes nothing. If the move cannot be finished the film
  is put back and the line says so. The arithmetic (order, gap under the finger,
  landing, edge scrolling) is `StripDrag.kt`, with tests
- **Match exposure to neighbors** for a frame that came out wrong, adjusting the real
  frame rather than blending the two either side — a blend ghosts wherever the rig
  shifted and reads as a morph
- **Frame ranges**: mark a run and copy, cut, paste or move it, within a film or
  between two. The clipboard is real files rather than remembered positions, because
  an index into a film goes stale the moment anything renumbers. A paste refuses a
  clipboard of a different frame size for the same reason the resolution is fixed per
  film. A range edit writes its intended order down before it moves a file and takes
  every frame out to a name carrying the position it came *from*, so it can always be
  finished exactly or rolled back exactly — and it counts what it placed against what
  it planned rather than trusting that no rename quietly failed
- Per-frame holds on SMS's model: one project rate plus integer hold counts
- **Timing is a panel that stays open**, because timing is worked in runs — rate, hold,
  play, hold again — rather than set once. The rate is a row of chips (8, 10, 12, 15, 24
  and the film's own, with "other…" for the rest); a tap changes the rate and nothing
  else, and while the film plays the new speed is heard at once. The frame's hold is a
  row of beats: tap the third to hold for three, + for longer. A line says the film's
  frames, beats and length as they change, and under it the whole film lies as a ruler,
  a block to a frame as wide as its hold, the frame on screen marked and title cards
  hollow; a tap on a block goes to its frame. "More timing" keeps how Play runs, what a
  hold applies to and the marks. Tapping Timing again, or Back, puts it away
- **Frames** is the whole film as a sheet of numbered thumbnails, with each frame's hold
  and its title cards marked. A tap on a frame opens it in Review. Holding one starts a
  selection: taps add and remove frames, next to each other or not, and a finger dragged
  on from the hold selects the run it crosses. The selection can be copied, cut, moved,
  deleted or held together. After Copy, Cut or Move the sheet waits for a place: a tap on
  the left or right half of a frame puts the marker before or after it, and "Paste 4
  here" puts them there. "Paste into another film" lists the films: paste at the end of
  one, or open it and choose the place. Each of these is one journaled reorder and one
  step of the history of the film it changes, whatever was selected (`FramePick.kt`,
  with tests that kill each at every step). The sheet decodes only the thumbnails on
  screen, off the main thread, into a cache of a fixed size
- Playback at the real timing, over the marked range when there is one

- **Title cards**: words on a white-on-black or black-on-white card, drawn at the film's
  frame size and placed after the current frame for a length you choose. Edit it again
  from the same menu
- **Adjust picture**: brightness, contrast and color for one frame or a marked run. It is
  stored beside the frame and applied at export, on the phone and in the ffmpeg recipe;
  the photographs are never changed, and Reset takes it off
- **Flicker report**: measures every frame's brightness, lists the ones that stand out
  from their neighbors, and can match them. Matching stores an Adjust correction rather
  than editing the photos, and Undo match puts it back. Title cards are left out of the
  measurement
- **Sound track and dope sheet**: add a sound file (kept as it came, or converted to AAC)
  and it is cut at the film's end in the export. The dope sheet lays the film against the
  waveform, with a ruler and a cell for each frame; you can mark beats and write a label
  of up to twelve characters, such as a mouth shape, on a frame. Frames not shot yet can
  carry planning labels, and the sheet says "not shot yet" for them

Settings are arranged by the moment they are wanted, in three short places:

- **Tools**, one tap from the shown controls (Controls, then Tools, from the hidden
  ones): what is switched while shooting, as a sheet over the live picture, so guides,
  the level, the histogram, focus peaking and the marks show the moment they are
  switched. It stands along the bottom of a phone held upright and down the right-hand
  side of one on its side, and never takes more than half of the picture. Each tool is
  one chip that carries its name and its state together ("Level · On", "Interval · 2s"),
  moss while it is on. Self-timer, interval and test shots; manual controls, focus lock,
  focus peaking, histogram and focus pull; guides, level, the reference picture and drawn
  marks with their path increments. Back, a tap on the picture, or its Close puts it
  away; Settings is a quiet link at its foot.
- **Film**, opened by the film's name in Review and on Export (and from Settings): the
  film's name, typed in place, its note, its sound track, importing pictures, the
  delivery aspect and green screen, then every film as a poster card.
- **Settings**: how the camera and the app behave, set once and left. Resolution, raw,
  shutter sound and the camera-movement warning; rotate preview; the onion skin's look,
  the Play chip (how many frames, and how it plays them) and resting the screen;
  gestures and About.

How many onion-skin frames to show is the camera's own Onion button (1, 2, 3, off).
Rows that help another (calibrate the level, undo or clear marks, tune the green
screen, the live matte, restore the previous lock) appear under it only while they
can do something.

On the Film page each film shows its first frame, its length and its rate, with the open
one outlined. A name says when a thing was shot and nothing about what it is. Whole films
are handled from each card's ⋯ menu (Rename, Duplicate, Delete). Delete's confirmation
names the frame count — a name is a name, but "104 frames" is an afternoon — and the
film then waits in **Recently deleted**, a quiet entry at the foot of the films, for 30
days, with Restore and Delete now; after that it is removed for good. Restore brings it
back whole, its Undo history included. Duplicate copies everything except the derived
and the discarded, checks there is room, and refuses rather than half-copying onto a
full card.

## Layout on disk

    projects/<yyyyMMdd-HHmm name>/
      frame_0001.jpg ...        the film's frames, contiguous
      frame_0001.dng ...        only when DNG is on
      timing.txt                fps, dng, key, aspect, tolerances, the exposure lock,
                                then one hold per frame
      marks.txt                 drawn guides, in normalized frame coordinates
      applied.log               per frame: shutter, ISO, focus, warmth, lens, luma
      export.txt                ffmpeg concat list
      export-command.txt        the command to run on the desktop
      .thumbs/ .trash/ .originals/ .tests/
      .history/                 Undo and Redo: each edit, and the frames it took out

A frame is five things — the JPEG, its raw, a thumbnail, an exposure backup and a hold
in `timing.txt` — and every path that renumbers has to move all five. That is where the
data-loss bugs have all been.

The exposure lock is written into `timing.txt` too, because it belongs to the film
rather than to the app: every frame already taken was shot under it. Every pinned
stage goes in, along with the lens it was harvested on, and it is re-pinned and announced
when the film is next opened. Without that, Android killing the app in the
background brought it back reading "not locked" with nothing to say it ever had been —
and the following frames would not have matched the ones before them.

A deleted film is moved whole to `deleted-sequences/` (a rename, so it is never in two
places or in none) with a `.deleted` note of when, and is removed 30 days later, when
the app starts or the films are opened. Only folders there that are named like a film
are ever removed, never through a link, and a removal is a rename out of the list first,
so a film half removed when the phone died is never offered back as whole. A film
deleted by an earlier version gets its 30 days from when this one first sees it.

The copy clipboard (`clipboard/`, full-size frames) lasts the session: it is emptied
when the app is closed for good, or at the next fresh start, and never while the screen
that could paste it is still open.

## Things that had to be measured rather than reasoned about

**Preview rotation.** The usual recipe — `SENSOR_ORIENTATION` minus display rotation —
is wrong here, by 90 degrees in portrait and 270 in landscape. The frames reaching the
TextureView are oriented for the device's natural orientation and do not follow the
activity, so what must be undone is the display rotation alone.

**Export timing.** A held frame has to be emitted as repeated concat *lines* at the
base duration, not one line with a long duration: a long duration survives variable
frame rate but collapses under the constant rate an editor wants, and concat ignores
the final entry's duration either way. Verified by rendering — three frames plus one
4x hold at 12fps gives exactly 0.583333s and 7 frames.

**The capture rate is about 3.4 frames a second, and shooting smaller does not raise
it.** Twenty-four frames back to back at 4096x3072 ran a median 288ms apart; forty
shutter presses at 40ms produced six frames. Turning raw off moves it to roughly 3.5,
not to 24, and 1920x1080 sustains the same 3.2-4.0 — the cost is the capture pipeline,
not the encode or the write. So a time-lapse faster than that would have to come off
the preview stream at a smaller size, which puts two frame sizes in one film; the
interval reaches down to 0.3s instead and says the ceiling on screen.

**Raw is cheap here.** DngCreator writes losslessly compressed DNGs: 4.6MB for a
4096x3072 16-bit frame, not the 25MB the arithmetic suggests.

**File operations are verified by hashing, not by reading.** Two data-loss bugs —
delete leaving raws paired with the wrong picture, and undo overwriting a live frame —
both looked correct on the page and neither threw.

**Full sensor resolution is not available to a third-party app here, and neither is the
focus ring.** All three rear lenses report capabilities without
`ULTRA_HIGH_RESOLUTION_SENSOR`, and the maximum-resolution stream map is null on every
one. 4096x3072 is the real ceiling, which is comfortably above 4K delivery. The ring is
power-gated to MiuiCamera specifically. Both were measured on the phone, and both are
closed.

**What the exposure lock is worth, from a real thirty-frame test.** Locked, mean frame
brightness varied by a standard deviation of 0.27 to 0.61 and a spread of 0.68 to 2.16.
Unlocked, 4.89 and 12.49 — six to eighteen times looser — and the first two frames after
unlocking are unusable while auto-exposure re-converges. Re-locking does not reproduce
the previous exposure: it moved ISO 383 to 389 and about 1% of brightness, which is why
the previous values are kept and can be restored exactly.

**How still a settled rig actually is.** Consecutive frames sat 0.3 to 3 pixels apart on
a 4096-wide frame. The one larger jump across those thirty, 8 pixels with the patches
agreeing, was the frame where the phone was picked up to work a menu — which is what set
the camera-movement threshold at about 5 pixels.

**Turning optical stabilization off does not measurably steady this rig.** It is left off
anyway, because stabilization exists to correct a camera that is moving and this one is
clamped down on purpose, and because it costs nothing. But the claim that OIS floats the
lens between frames and quietly spoils a locked-off shot did not survive being measured:
twenty frames on the same tripod and the same scene, ten with it on and ten with it off,
gave 0.556px against 0.540px of frame-to-frame movement — a difference of 0.016px, exact
two-sided permutation p = 0.95. Nothing there.

That was measured at 1/100s on a very stable rig, which is the condition least likely to
show a difference; it says nothing about a long exposure or a rig that is being touched.
The `--ez ois true` flag on the debug self-test hook is how to ask the question again
under other conditions.

## Testing

The arithmetic that matters is pulled out into pure functions and tested off the device:
interval scheduling, project directory naming, subject tracking, focus-pull
interpolation, the level, frame registration, increment spacing, the export concat list
and its frame-size checks, brightness drift, thumbnail staleness and the exposure-lock
record. Over two hundred unit tests.

    ./gradlew testDebugUnitTest

A green build does not prove the tests ran — gradle will report a cached task as
successful. Read `app/build/test-results/testDebugUnitTest/*.xml`, which also carries
any `println` output, since test stdout does not reach the console.

Input injection is refused on this phone, so no gesture, lifecycle or threading path can
be exercised from a workstation directly. A debug-only hook fires the shutter from an
intent instead, and on top of it runs a hash-verified pass over every path that renumbers
or rewrites a frame, including racing a delete against a running background match, and
duplicating and deleting a whole film. A second hook asserts what the screen says
against what the app holds.

Both harnesses count the checks they make and assert the total, because a step that
quietly stops running reports nothing and the verdict still reads ALL PASSED. That has
happened. So has the subtler version: a check whose condition could no longer match
anything, which the count does not catch because the check still runs. Assertions here
are expected to be shown failing against the behavior they forbid before they are
believed.

See `docs/KNOWN-ISSUES.md`; run it after anything that touches frame files.

The debug hooks are the other side of that. Every one of them fires the app at real work — shooting frames, opening panels, switching films,
running the harnesses — all behind a single `if (!BuildConfig.DEBUG) return`, which
reads as airtight, and this app's history is guards that read as airtight and were
not. A separate check fires every hook at the installed release build
and asks the phone whether anything happened: a film appearing or changing length,
a harness log line, a dialog on screen, a crash. It refuses to run against a debug
build, because a debug build passing would prove nothing.

A control run is what makes that mean anything. "ALL HOOKS INERT" is the same output a
broken detector produces, so the control points the identical checks at a debug build and
expects every hook to be *caught*. Its first run found that `--ez lock true` was
invisible to all four checks, so calling it inert in a release run had been checking
nothing at all. It logs what it did now, like the others.

## Building

    ./gradlew assembleDebug

The release build is minified and shrunk with R8, and ships arm64-v8a and armeabi-v7a.

Signing keys live in `signing/`, which is gitignored. A build without them comes out
unsigned rather than silently debug-signed.

Some phones (HyperOS, for one) refuse `adb install` for a new package without a SIM;
install once by tapping the APK on the device, after which `adb install -r` updates are
silent.

Borrowed code and its obligations are recorded in `docs/ATTRIBUTION.md`.
What is known to be wrong and not yet fixed is in `docs/KNOWN-ISSUES.md`.

## Getting it, and keeping it

Download <https://github.com/wanderwildwood/komadori/releases/latest/download/komadori.apk> and
sideload it. Some phones (HyperOS) may refuse a first install from adb without a SIM; tapping the
APK on the phone works. That address always points at the newest release, and every release publishes a
`.sha256` beside the APK if you would rather check than trust.

For updates without doing this by hand, add this repository to
[Obtainium](https://github.com/ImranR98/Obtainium):

    https://github.com/wanderwildwood/komadori

It will offer each new release as it appears. **The application id is settled** — updates
install over what you have, keeping your settings and anything the app has stored.

## License

GPL-3.0-only. Copyright © wander wildwood. See `LICENSE`.

The chroma key is derived from OBS Studio (GPL-2.0-or-later) and two details of the
focus handling from Open Camera (GPL-3.0-or-later), so this license is not optional and
cannot be loosened later.
