# komadori, notes

Why the app exists, how a film is kept on disk, what had to be measured on the phone, and how it is tested and built.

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
interval reaches down to 0.3s instead and says the ceiling on screen. Auto shoot later
did take that road on purpose, at 8 to 30 fps off the video stream, made safe by the
exports bringing its smaller frames up to the film's size.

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

Signing keys live in `signing/`, which is gitignored. A release build without them comes
out unsigned rather than silently debug-signed; a debug build without them is signed with
the Android tools' own debug key, and will not install over a release.

Some phones (HyperOS, for one) refuse `adb install` for a new package without a SIM;
install once by tapping the APK on the device, after which `adb install -r` updates are
silent.

Borrowed code and its obligations are recorded in `docs/ATTRIBUTION.md`.
What is known to be wrong and not yet fixed is in `docs/KNOWN-ISSUES.md`.
