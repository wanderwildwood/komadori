# Known issues

What is wrong, or unfinished, or only partly proven.

**1.0.0 is not tagged.** An earlier draft of this file said it was, and said the
review rounds below were the gate it was tagged against. Neither was true. The
current version is in `app/build.gradle.kts`; this file deliberately does not repeat
it, because the last attempt to state it here went two bumps stale and became exactly
the kind of confident wrong answer it was written to replace.

## Closed by measurement — do not re-litigate

- **The focus ring cannot be used.** It is power-gated to MiuiCamera specifically,
  not to "a camera being open". Seven tests on the Xiaomi 17 Ultra, all avenues ruled out.
- **Full sensor resolution is not available to a third-party app.** No rear lens
  declares `ULTRA_HIGH_RESOLUTION_SENSOR` and the maximum-resolution stream map is
  null on all three. 4096x3072 is the real ceiling, comfortably above 4K.
- **Turning optical stabilization off does not measurably steady the rig.** Ten
  frames on, ten off, same tripod and scene: 0.556px against 0.540px of
  frame-to-frame movement, permutation p = 0.95. It is left off because it is the
  right setting for a clamped camera and costs nothing, not because it helps. That
  was measured at 1/100s on a very stable rig, the condition least likely to show a
  difference; `--ez ois true` re-asks it under other conditions.
- **The capture rate is about 3.4 frames a second, and shooting smaller does not
  raise it.** Twenty-four frames back to back at 4096x3072 ran a median 288ms apart
  (276-320ms, very consistent); forty shutter presses at 40ms produced six frames,
  the rest refused by the in-flight guard. Turning raw off moves it to roughly 3.5,
  not to 24: the cost is the capture pipeline, not the DNG write. **1920x1080
  sustains 3.2-4.0 fps** — the same rate — so a smaller frame buys storage and lens
  compatibility and nothing at all for speed. `--ei selftest N --ei gap MS
  [--es size WxH] [--ez nodng true]` re-asks it.
- **Time-lapse "up to 24fps" is therefore not reachable**, and the way it would have
  to be reached is worse than not having it: capturing off the preview stream at
  1080p-class resolution puts two frame sizes in one film, and ffmpeg takes a
  sequence's geometry from its first frame and rescales the rest silently at any log
  level. That is the tele-lens squash again, by design rather than by accident. The
  interval reaches down to 0.3s instead and the panel states the measured ceiling.
  Full stills stay capped there. **Auto shoot is the deliberate exception**: it takes
  8 to 30 fps off the video stream, and the two sizes are made safe by the exports,
  which bring the run's smaller frames up to the film's size (the recipe through its
  scale pre-pass). Those smaller frames are by design, not a bug to remove.

## Missing

Nothing recorded. Sequence delete and duplicate, the long-standing gap, were built
2026-09-01 — see below.

## The exposure lock survives an interruption

A lock lived only in memory, and **any** interruption lost it — not only the process
being killed. An earlier draft of this section said backgrounding and returning kept
it, "the camera is reopened and the lock re-pinned". That was wrong, and
`CaptureActivity`'s own comment says so a few lines from the code in question:
*closeNow() drops the exposure lock, so a resume comes back unlocked*. `onPause` calls
`controller.close()`, `closeNow()` sets `locked = null`, and `onResume` re-pins
nothing.

So the common case — the phone dozes, a call arrives, you check a message — lost the
lock silently. The false reassurance was load-bearing: it is why the resume path was
never treated as needing the record at all. Measured on the phone, for a kill *and*
for backgrounding to Settings and returning: `23mm · 1/100 · ISO 1519 · focus 88cm ·
15 stages pinned` before, `23mm · not locked` after.

That is the app's whole premise going silently in the middle of a shoot. Every frame
already taken was shot under one exposure; the next would be shot under whatever auto
decided, and the only warning would be the drift figure after the fact.

The lock is now written into the sequence's `timing.txt`, because it belongs to the
film rather than to the app. All fifteen pinned stages go — exposure, ISO, focus,
the four white-balance gains, the nine-element color transform, the post-raw boost
and the antibanding band — along with **the physical lens it was harvested on**,
because a `Locked` carries a focus distance and restoring one lens's onto another is
a bug this code has already had. It is re-pinned on **every** open that comes back unlocked, not once at launch, and
said plainly:
"Exposure lock restored — 1/100, ISO 1331, as this sequence was shot". If the current
lens is the wrong one it says so instead of silently skipping. A deliberate unlock
clears the record, so it does not come back on the next launch.

`LockRecord.encode`/`decode` carry twelve tests, including that a truncated record, an
unknown version, a wrong-length gains list and a comma-decimal locale are all refused
rather than half-restored — a lock pinned from nonsense would drive every subsequent
frame from nonsense.

## Sequence delete and duplicate

Both live in each film's ⋯ menu on the **Films** page, one step further in than picking
a take, because deleting a whole film is the most destructive thing this app
can do and is not something to land on by mis-tapping a list.

**Delete is a rename, not an erase.** The directory moves to `deleted-sequences/`,
beside `projects/` rather than inside it — `allProjects()` lists every directory
under `projects/`, so a trash directory in there would appear in the Sequences list
as a sequence with no frames, and could then be switched to, shot into, or deleted
again. The name is plain rather than dotted so a file manager, or the next pull off
the phone, finds it without being told where to look. Getting one back that way was
verified end to end: the recovered frame hashed identical to the original. A rename is
atomic and
instant: there is no window in which the sequence exists twice or not at all, and no
way for a full card to leave it half moved. Deleting the current sequence closes
Review and stops the interval first, then lands on another sequence.

**Duplicate copies everything except `.thumbs`, `.trash`, `.history` and `.tests`** —
thumbnails rebuild on demand, and an undo in the copy must not restore a frame the
original discarded; the copy starts with no history, as a new film does. It checks free space and refuses rather than half-copying onto a full
card, and a failed copy takes its own remains with it. The copy becomes the current
sequence; the original is left alone.

The confirmation names the **frame count**, because that is the number the decision
turns on: "Delete 20260830-2020?" is a name, "104 frames" is an afternoon.

Both are covered by the file harness, **by hash**: that the copy is identical and
the original untouched, and that after a delete every frame is still readable in
`deleted-sequences/`. Verified by reintroducing both plausible failures on purpose —
a duplicate that drops a frame, and a delete that really erases — and confirming
four checks fail.

## What review has and has not established

Fourteen adversarial review rounds have found 123+ real defects, many data-loss.
Confirmed counts: 16, 13, 12, 10, 6, 7, 9, … 11, 10, 8.

**Every round finds defects introduced by the previous round's fixes** — roughly a
third of each round — which is the single most useful thing to know about this
codebase. The count oscillates rather than falling, because each round reaches
areas the last did not, so "a round that finds nothing" is probably not reachable
by review alone and is the wrong gate to wait for.

What has changed since round 12 is the response. A recurring failure mode is now
made **executable** rather than reviewed: each fix lands with a check that fails
against the old behavior, verified by reintroducing the bug on purpose. That has
already paid for itself twice. The check counting in these harnesses caught a step
that had silently stopped running; and the contention step's assertion that an
aimed shutter is refused failed on its first run, which is how it was discovered
that `shoot()` had never taken `blockedByWork()` at all — the comment claiming the
shutter "must be refused" had been sitting above an assertion-free block for
several rounds.

Round 14 made the point sharper still. The commit that gave thumbnails a unique
staging name left the harness counting the old prefix, so its "no staging files left
behind" check could no longer match anything the app writes — an assertion that could
only pass, in the very harness whose previous commit had been about assertions that
prove nothing. **The count-pinning guard did not catch it**: the check still ran and
still incremented the total. It guards against a step that stops running, not against
a check that cannot fail. That step now plants a staging file and asserts the counter
can see it before asserting there are none.

**A comment describing a guarantee is not a guarantee, and a check that passes is not
evidence unless something has shown it can fail.** Anything touching the
capture path should expect another round to find something, and should ship with a
check rather than a claim.

### What review cannot establish

Nothing here has been verified by *use*. The app has never shot a film — only test
sequences, and a 104-frame rig test. Whether the controls fall under the hand on a
real rig, whether the onion skin is legible in the light of an actual set, whether
the exposure lock holds across an afternoon rather than across thirty frames: none
of that is reachable by review or by harness, and all of it is a precondition for
1.0.0.

## Testing the shutter

Input injection is refused on this phone, so nothing on a workstation can press
the shutter, and gesture, lifecycle and threading paths cannot be exercised from
one. A **debug-only** hook exists for exactly this:

    ./gradlew assembleDebug
    adb install -r app/build/outputs/apk/debug/app-debug.apk
    adb shell am start -n com.wanderwildwood.komadori/.CaptureActivity --ei selftest 6

It shoots into a *fresh* sequence, so it can never write into real footage. Extras:

- `--ei gap <ms>` — how fast to hammer the shutter. At `120` most presses are
  dropped by the in-flight guard, which is how that guard gets tested.
- `--ez ois true` — shoot with optical stabilization on, for the A/B.
- `--ez lock true` — lock the exposure a few seconds after launch. Added to test what
  a lock does across a kill and relaunch, which is not otherwise reachable from a
  workstation. Unlike the harness extras below it runs on its own, needs no
  `--ei selftest`, and touches no frame files.
- `--ez menu true`, `--es submenu focus|marks|framing|picture|green` — open the
  menu, which is otherwise unreachable from a workstation.
- **`--ez filetest true`** — the important one. After shooting, it runs every path
  that renumbers or rewrites a frame and checks the result **by hash**: delete at
  the middle and at both edges, undo each, move a frame both ways, reshoot,
  exposure-match, restore-original, insert. After every step it asserts the frame
  count, contiguous numbering, holds still matching, every frame still having its
  raw, nothing orphaned, and the surviving photographs in the order the mutation
  implies, compared by MD5 rather than by eye. It finishes by racing a delete and
  a reshoot against a running background match, both of which must be refused.

  The harness counts its checks and asserts the total: a step that quietly stops running
  reports nothing at all, so the verdict would still read ALL PASSED with the checks
  it should have made simply absent. That is not hypothetical -- it happened, and the
  count is what caught it. Every data-loss bug this app has had was in these paths and
  every one of them looked correct on the page; hashing either side of the operation is
  what found them, so that is what this automates. **Run it after anything that touches
  frame files.**

  ⚠ The contention step's second half was decorative until 2026-09-01: it fired a
  shutter aimed at the frame a background match was rewriting, said in a comment that
  this "must be refused", and asserted nothing. Writing the assertion showed the
  shutter was **not** refused -- `shoot()` was the one mutation of a sequence that
  never took `blockedByWork()`, so a live capture could write frame_NNNN.jpg while the
  match worker re-encoded the same path. Both the guard and the assertion now exist.

  Note it is a *stage* of the shooting harness, not a command of its own: it needs
  frames to mutate, so `--ez filetest true` alone does nothing. It used to do nothing
  silently, which reads exactly like a run that passed; it now refuses out loud.
- **`--ez uitest true`** — asserts what the screen SAYS against what the app HOLDS.
  Locks and unlocks and reads the chip back; arms a reshoot and checks the warning
  survives a repaint; writes a warning and provokes the repaints that used to erase
  it; starts an interval, opens Review, and checks the notice reached a view that
  is actually visible; locks the exposure and checks the lock was written into the
  sequence's timing.txt, decodes back, matches what is held and names the lens it was
  harvested on, then unlocks and checks the record is cleared; lays out the frame strip and asserts that child *n* is frame
  *stripFrom + n*, including with a thumbnail deliberately forced to fail, because
  the scroll arithmetic inverts that mapping to decide which frame the center marker
  is over. Asserted the same way as above.

  The last three review rounds were dominated by the interface claiming something
  the state did not support, and every one of those was found by reading, after
  shipping. This makes that class machine-checkable. Verified by reintroducing the
  warning-erasure bug on purpose and confirming the harness fails.

All of it is behind `BuildConfig.DEBUG` and does nothing in a release build,
verified by passing the extras to one. **Install the release APK again afterwards,
and delete the sequences the test created.**

What it has established, so it need not be re-argued: six presses give six JPEGs
and six paired DNGs, contiguous, EXIF Normal; backgrounding mid-run leaves no gap;
twelve presses at 120ms land five and drop seven with the sequence still
consistent; and launching the system camera mid-shoot no longer kills the app.
