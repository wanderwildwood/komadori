# Port plan

What to borrow from surveyed projects, what to only read, and what not to look at again.
Written 2026-08-31 against komadori at 1,294 lines across four files.

Standing position (as of this plan, before the public release): the app was not yet
distributed, so GPL obligations never triggered. Everything recommended below is nonetheless compatible with a future
GPL-3.0-only public release. See "Licence note".

---

> **Item 1 is closed, measured 2026-08-31: it does not apply to this hardware.**
> All three rear lenses report capabilities `{0,1,2,3,4,5,6,7,9,18,19,20}` — no
> `ULTRA_HIGH_RESOLUTION_SENSOR`, no `REMOSAIC_REPROCESSING` — and
> `SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION` is null on every one of them
> even when queried without the capability gate. There is no max-res mode to enter.
> 4096x3072 is genuinely the ceiling, `largestJpeg()` was already returning it, and
> no footage shot so far is half-res. Measured on the Xiaomi 17 Ultra.

## 1. Borrow

Ranked by time saved over effort plus risk. Effort is my estimate of the port, not of the
surrounding feature.

| # | Need | Source (licence) | What to take | Port work | Saves |
|---|------|------------------|--------------|-----------|-------|
| 1 | 9 — full-resolution stills are currently **not** full resolution | android/camera-samples, `Camera2RawCaptureController.kt` (Apache-2.0) | `evaluateSensorCapabilities()` + the `SENSOR_PIXEL_MODE` branch: read `SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION`, set `SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION` on the still request, and walk `physicalCameraIds` for `ULTRA_HIGH_RESOLUTION_SENSOR` when the logical camera won't admit it | Adapt, ~half a day. `largestJpeg()` (CameraController.kt:96) reads only the standard stream map, so on a quad-bayer sensor it returns the binned size. Max-res mode restricts stream combinations and needs a session rebuild — copy the sample's `setSensorMode()` shape | A day of spec-reading, and every frame shot before the fix is permanently half-res. Do this before more footage exists |
| 2 | 6 — chroma key | OBS Studio `chroma_key_filter_v2.effect` + `chroma_key_filter.c` (GPL-2.0-**or-later**) | The keyer: 5-tap box-filtered chroma distance, real spill suppression, sRGB-nonlinear conversion before measuring. Plus the C file's parameter contract (presets, 1..1000 sliders /1000, `chroma_key = vec2(dot(key,cb), dot(key,cr))`) | Transcribe ~35 shader lines HLSL→AGSL. `float4`→`vec4`, `saturate`→`clamp`, `lerp`→`mix`. The surveyor ran a numpy transcription successfully, so this is arithmetic, not archaeology | Days. Box filtering and spill are exactly the two things that separate a matte that holds on phone footage from one that crawls |
| 3 | 9 — manual focus + exposure comp sliders | Open Camera `ui/ManualSeekbars.java` (GPL-3.0-or-later) | The whole 256-line file. Only imports are `SeekBar` and `Log` | Port as-is. Keep it as `.java` (mixed sources build fine) or convert mechanically; strip `MyDebug.LOG` | The non-linear focus curve `(100^f - 1)/99` alone. Focus distance is in dioptres; a linear slider is unusable and you will not guess the curve |
| 4 | 8 — image adjustment | android/camera-samples `Camera2RawEditor.kt` lines ~304-381 (Apache-2.0) | `adjustmentMatrix()` and `decodeDownsampled()` — two pure functions, no Compose | Port as-is, ~90 lines. Drops into `ColorMatrixColorFilter` on an ImageView: live, GPU, no bitmap copy per slider tick | Most of need 8. Contrast pivots at literal 128 (gamma-naive) — fine for preview, re-check if you bake it into the export |
| 5 | 9 — tap-to-focus | Open Camera `CameraController2.java:4813-4930` (GPL-3.0-or-later) | `getViewableRect` / `convertRectToCamera2` / `convertAreaToMeteringRectangle` / `setFocusAndMeteringArea` | Adapt ~120 lines. Collapse the ±1000 normalised space (a Camera1 legacy) and go preview-view coords straight to sensor. Do **not** port `calculateCameraToPreviewMatrix` — it is tangled with display rotation and front-camera mirroring, and komadori is rear-only | The fiddliest part of tap-to-focus. Two things it gets right: metering rects are relative to `SCALER_CROP_REGION` when one is set, and AF/AE region counts are gated **separately** — expect ids 2/3/4 to report zero AF regions |
| 6 | 9 — frame-to-frame consistency under a locked exposure | LineageOS Aperture, `CameraConfiguration.Camera2Options` + `Camera.kt` supported*Modes (Apache-2.0) | The six availability-key queries: `EDGE`, `NOISE_REDUCTION`, `SHADING`, `COLOR_CORRECTION_ABERRATION`, `DISTORTION_CORRECTION`, `HOT_PIXEL` | Adapt ~60 lines. The `when` blocks port verbatim; the CameraX `CaptureRequestOptions.Builder` wrapper does not — use `CaptureRequest.Builder.set()` | `applyLock()` pins only NR and EDGE. Shading, distortion and hot-pixel correction re-solve per frame, which is exactly the class of thing that makes frame N and N+1 not match at identical exposure. The value is the enumeration, so you only set modes the HAL admits |
| 7 | 9 — `equivMm` is a few percent long | Open Camera `CameraControllerManager2.computeViewAngles` (GPL-3.0-or-later) | Scale `SENSOR_INFO_PHYSICAL_SIZE` by `active_array / pixel_array` in x and y before use, plus the null guard | Adapt, ~10 lines into Lenses.kt:85 | Small, but `equivMm` is also the key duplicate lens ids are grouped by, so an error there can merge or split lenses. **Verify on the phone**: if the arrays match on all five ids it is a no-op and you keep it as a guard |
| 8 | 3 — self-timer / interval | Aperture `ui/views/CountDownView.kt` + its layout (Apache-2.0) | The whole 142-line view. `startCountDown(sec, listener)` / `cancelCountDown()` | Port as-is. Two edits: inflate or build the TextView in code, and drop `setScreenRotation()` | The interval loop already exists at CaptureActivity.kt:633-656 and is silent. This gives it a face for an hour's work |
| 9 | 9 — resolution / aspect picker | Open Camera `Preview.java:3884-3905, 4005-4100` (GPL-3.0-or-later) | `getClosestSize`, `getOptimalPreviewSize`, `getAspectRatio`, `getMPString`, `greatestCommonFactor` | Adapt ~60 lines; delete the high-speed-video and extension branches, substitute komadori's display metrics | Ratio match within 0.05 **then** closest-to-display-height, with a pure-ratio-distance fallback. The fallback is the part people forget, and the `gcf == 0` guard carries a real crash |
| 10 | 5 — importing images | android/camera-samples `ExifUtils.kt` at commit `37eab74^` (Apache-2.0) | `computeExifOrientation` / `decodeExifOrientation`, the full 8-case mapping | Port as-is, **fixing the upstream bug on copy**: an early `270 && mirrored -> TRANSVERSE` arm shadows the correct one, so `computeExifOrientation(270, false)` returns TRANSVERSE instead of ROTATE_270 | The transpose/transverse cases everybody gets wrong. Needs `androidx.exifinterface` |
| 11 | 6 — the post half, possibly the whole feature | ffmpeg `chromakey` / `despill` (no code taken) | Append `-vf "chromakey=<key>:<sim>:<blend>,despill=type=green:..."` to the command already written at CaptureActivity.kt:490 | A string change. Store key colour and tolerances in the project beside fps and holds | Verified end to end by the surveyor: genuine 4-channel PNG, corner alpha 0. Zero Android code. Ship this before any preview keyer |

Everything below the line is genuinely faster to write than to adapt.

**Write it ourselves, and here is why:**

- **Project CRUD (need 1).** EagleAnimation's entire project backend is 137 lines of JS and
  does more than we need. `mkdirs` / metadata write / recursive copy / `deleteRecursively`
  is a few lines each. The expensive decision is the file format, not the CRUD.
- **Insert / reorder / import mechanics (needs 4, 5).** Once order lives in metadata rather
  than in the filename, every one of these is a list splice. ~150 lines total. No library.
- **Thumbnails.** `ThumbnailUtils.createImageThumbnail` (API 29) plus an `LruCache`. Do not
  add Glide or Coil. Set `JPEG_THUMBNAIL_SIZE` beside the `JPEG_QUALITY` line at
  CameraController.kt:294 so future captures carry a cheap EXIF thumbnail.
- **Sliders.** Aperture's `Slider.kt` reads eight custom attrs via `obtainStyledAttributes`;
  komadori builds views in code, so the `init{}` rewrite is most of the widget. A plain
  `SeekBar` plus a value label is less code than the adaptation.
- **RecyclerView adapter.** The AOSP `GenericListAdapter` is an hour of typing with no
  diffing, no stable ids and no drag support. Reordering wants `ItemTouchHelper`, which is
  not in that repo at any commit.
- **Guides overlay (need 2).** `GuideView.kt` is 71 lines and already beats both AOSP's
  `GridLines.java` and Aperture's `GridView.kt` — it is letterbox-aware via `setFrame()`,
  which is the part most phone apps get wrong. Add a crop-guide shade (~40 lines) and the
  golden-ratio division (6 lines) if wanted; do not open either file for anything else.
- **Difference-blend onion skin.** One line:
  `onion.setLayerType(LAYER_TYPE_HARDWARE, Paint().apply { blendMode = BlendMode.DIFFERENCE })`.
  API 29+, minSdk is 31. Both qStopMotion and Eagle implement this and both disable the
  opacity slider while it is active — copy that coupling, not their code.
- **Titles and credits (need 7).** Nothing exists in any surveyed codebase. Shoot a title
  card as an ordinary frame (what animators actually do), or add `drawtext` to the export
  command. Both are free.
- **Undo.** Snapshot the project JSON into a 50-deep ring with a serialize fingerprint to
  drop no-ops (~40 lines). linuxstopmotion's self-inverting commands plus a replay log is a
  better architecture and several days of work; not for two users.

---

## 2. Study, do not copy

| Source | The insight |
|--------|-------------|
| Open Camera `CameraController2` AF state machine (:6013-6090, :8077-8210) | `autofocus_timeout_c = 1000` — a hard one-second timeout, because devices exist where `CONTROL_AF_STATE` never reaches a terminal value. `CONTROL_AF_STATE` **can be null** in a `TotalCaptureResult` (a cited Play Store crash); treat null as failure, not as still-waiting. Edge-trigger on state change, don't react per frame. ~40 lines of Kotlin once stripped of the fake-precapture and torch handling |
| Open Camera `openCamera` / `setRepeatingRequest` catch lists (:1326-1390, :5129-5140) | A 10s `postDelayed` that force-completes the open if no `StateCallback` ever fires — komadori currently hangs with a black preview instead. Catch `IllegalStateException` (session closed during teardown) and, on Android 14+, `IllegalArgumentException` for "Each request must have at least one Surface target". Open itself catches `UnsupportedOperationException`, `SecurityException`, `IllegalArgumentException`, `ArrayIndexOutOfBoundsException`. Copy the checklist, not the code |
| Open Camera intervalometer (`Preview.takeRemainingRepeatPhotos`) | Drift correction: next delay is interval minus elapsed-since-**request**, not since completion, or a 2s interval becomes 3s and the footage is off-grid. Back-pressure: ask before firing, retry in 500ms if the queue is full. `-1` means unlimited. Shutter press during a run cancels it. Re-check the camera is still open inside the fired task. Add `FLAG_KEEP_SCREEN_ON` — an unattended run that dies with the screen is a wasted shoot |
| Open Camera `ImageSaver` (:310-440 only) | The shape of a save queue that survives DNG at short intervals: bounded capacity derived from `getLargeMemoryClass()`, per-format cost (DNG costs more slots than JPEG), a pre-flight `queueWouldBlock(cost)` that refuses the shot, and an always-allow-when-empty escape hatch so one oversized request can never permanently wedge the app. Stop reading at line 460 |
| Open Camera manual-focus capability probe (:2486-2496, :4592-4602, :830) | `LENS_INFO_MINIMUM_FOCUS_DISTANCE` is legitimately null on some devices and 0.0 means fixed-focus — the slider must simply not appear in either case. Units are dioptres, 0 = infinity, so invert for display. Line 830 matters most for us: re-apply `LENS_FOCUS_DISTANCE` on **every** request in a burst or the pinned value drifts |
| Open Camera level maths (`Preview.onAccelerometerSensorChanged`, `DrawPreview.drawAngleLines`) | Low-pass the gravity vector, `roll = atan2(-gx, gy)`, `pitch = asin(-gz/|g|)`. Two ideas worth more than the formulas: a **calibrate-and-subtract** offset, essential once the phone lives in a clamp that is itself off; and an explicit ±90° pitch highlight, which is the "am I truly straight down" readout for a rostrum shoot where roll is degenerate. (If you copy these lines rather than reimplement, they are GPL-3.0 — no cost, see below) |
| Open Camera `PreferenceKeys.getCameraIDKey` | Keys are per camera id, including the physical sub-id (`camera_resolution_0_2`). Komadori exposes five physical lenses with different max resolutions, min focus distances and RAW support — and the harvest-then-pin exposure is meaningless across lenses. Key resolution, focus mode and pinned exposure by lens id **from the start**; retrofitting means migrating stored projects |
| EagleAnimation project model (`core/projects.js`) | Directory named by a stable id, human title only in metadata, so **rename touches no files** and duplicate is a copy plus a new id. Order lives in a `pictures[]` array, per-entry `{filename, length}` where `length` is the hold — the same timing model komadori already has, arrived at independently. Corrupt-project tolerance: wrap each project's parse in a catch so one bad directory cannot break the grid. Compute frame count and duration on the fly, persist neither |
| Boats Animator | A filename sanitiser (`/[<>:"/\\|?*.]/g`, truncate 60, spaces→dashes, fall back to default+uuid6) you will need the moment titles are user-typed; `schemaVersion` + `appVersion` in the metadata from the very first write; a **monotonic never-reused** frame number — `frame_0042.jpg` still means something over adb while no longer implying position. It also has neither rename nor duplicate, which is honest evidence they are optional |
| Dragonframe / Stop Motion Studio | Contiguous numbering is produced by an explicit **Conform** step before handing frames to another tool, never maintained live. SMS — the app komadori replaces, and the source of its timing model — never maintains a numbered directory at all. Its operation list (create, rename, duplicate, delete, share, **merge**) is the right scope check; merge is nearly free once order is in metadata |
| Dragonframe increment editor | The thing that makes a motion path an animation guide rather than a drawing: ticks along a line for N one-frame increments, with the current tick **highlighted from the frame counter**, so it walks forward as you shoot. Skip the bezier position-over-time editor; three spacing presets (linear, ease-in, ease-out as `t^k`) carry 90% of it |
| Dragonframe guide layers | The offset white-line-over-black-line trick, which stays readable over a green screen and a dark set alike, and beats any alpha value. And a lock, because a guide you can drag is a guide you will drag at 3am |
| Aperture thermal monitoring (`PowerManager.addThermalStatusListener`, API 29+) | ~20 lines. A tripod session holds a preview open for an hour; when the SoC throttles, the HAL changes behaviour under a locked exposure. Warn at MODERATE, and **stop an interval run** at SEVERE rather than Aperture's `finish()`. Rewrite the strings in house voice |
| Aperture lens-selector presentation (not the class) | 32dp square pills, 5dp margins; selection as a `ColorStateList` on `state_selected`, not a drawable swap; the active label carries a unit suffix the inactive ones lack; tapping the already-selected lens is **not** a no-op — for komadori that maps onto re-running the exposure harvest. The class itself is half logical-zoom bookkeeping we deliberately refuse |
| SurfaceStream `gl/` (MIT) and grafika `gles/` (Apache-2.0) | Only if AGSL fails. SurfaceStream's `TextureRenderer.updateCropScale` solves the aspect problem in NDC space rather than texture coords — the same problem already fought in TextureView. grafika is the proven cross-check; `Texture2dProgram.FRAGMENT_SHADER_EXT_FILT` is already a 9-tap neighbour shader over `samplerExternalOES`, structurally the OBS box filter with a different body |
| StopmotionCamera `OnionSkinView` | **No licence file at all — read only, copy nothing.** Two numbers: the alpha ramp needs a floor (~40), not a ramp to zero, or the oldest skin is invisible and the feature feels broken; and downscale each stored skin by half on the way into the ring, because three full-res bitmaps is a straightforward OOM |

---

## 3. Do not bother

Do not re-survey these.

- **Open Camera for anything but need 9.** Grepped: no chroma key, no project model, no
  frame insert or reorder, no import, no titles, no image adjustment.
- **Open Camera's device-quirk table.** Every `Build.MODEL` branch is Samsung, Nexus,
  OnePlus or Nokia, all about flash, HDR burst ordering or whether to use Camera2 at all.
  Nothing for Xiaomi. The transferable robustness is the generic material in section 2.
- **Open Camera `MainUI.setupExposureUI`.** Looks like the exposure-comp answer; is 3,000
  lines wired to `PopupView` and preference keys, and its one clever trick (seed manual
  values from the last capture result) is what harvest-then-pin already does better.
- **LineageOS Aperture's camera layer.** CameraX end to end — 2,500+ unportable lines.
  Its multi-lens discovery *subtracts* from `availableCameraInfos` via per-device RRO
  overlays that ship empty; komadori's sweep of unadvertised ids is strictly better on this
  hardware. Tap-to-focus is delegated to CameraX; there is no manual focus slider anywhere.
  Do not adopt its architecture — the sealed config and flow viewmodel exist to manage
  photo/video/QR switching, which komadori does not have, and its viewmodel alone is larger
  than all of komadori.
- **android/camera-samples current HEAD.** Rewritten March 2026 into a Compose-only
  catalog; the Views-shaped helpers exist only in deleted history at `37eab74^`.
- **`camerax-greenscreen`.** Not a chroma key. ML Kit Selfie Segmentation composited over a
  second camera. It segments *people*; it will do nothing for a puppet.
- **MediaPipe segmentation.** The available models are deeplabv3 (21 PASCAL classes),
  hair, selfie, selfie-multiclass. A puppet is in none of them. A real green screen is a
  better signal: exact, deterministic, and frame-to-frame stable, which is the whole game.
- **OpenCV Android.** No keying or matting primitive exists — `inRange` is a hard box
  threshold and `grabCut` is seconds per frame. You would hand-write the shader anyway,
  having paid tens of MB in an app whose only dependency is `core-ktx`.
- **android-gpuimage as a *dependency*.** Its live path is `android.hardware.Camera` NV21
  bytes through a JNI YUV conversion and a fresh `glTexImage2D` per frame. Its offscreen
  path is EGL10 legacy. (The 25-line `GPUImageChromaKeyBlendFilter` shader is Apache-2.0 and
  pasteable, but has no spill suppression, no neighbour filtering, and produces a blend
  rather than alpha — take OBS's instead.)
- **Archive/container project formats.** linuxstopmotion's `.sto` tarball forces a
  workspace, an explicit save step and a crash-recovery command log. On a phone the process
  *will* be killed mid-shoot; komadori's live-directory design gets recovery for free. Zip
  only ever as an on-demand export wrapper.
- **Fractional indexing / LexoRank for frame order.** Correct solution to a problem we do
  not have. A few hundred lines in one file on one phone: rewrite the list every edit.
- **EarlOfEgo/stopmotion.** Its Camera2 code is the Camera2Basic sample with a count-and-delay
  dialog bolted on; strictly worse than what komadori already has.
- **qStopMotion's Project→Scene→Take→Exposure hierarchy**, and Dragonframe's take tier.
  Over-modelled for two people. Project→Scene→Frame is the right depth.
- **qStopMotion `createDifferentiatedImage`.** A per-pixel `setPixel` loop; `BlendMode` does
  it on the GPU.
- **Motion paths, titles/credits, and post-capture image adjustment in the open-source
  stop-motion world.** Verified by grep across qStopMotion, linuxstopmotion, EagleAnimation
  and Boats Animator: none of them have any of the three. This is an ecosystem gap, not a
  search failure. Do not go looking again.

---

## 4. Attribution

Nothing recommended for copying requires more than a short notice. House rule is
LICENSE + README, **never new per-file headers** — but Apache-2.0 §4 requires retaining
notices on files copied substantially verbatim, and an inherited upstream header is not a
new header, so:

**Whole-file lifts keep their original header intact, unmodified:**

| File | Header to preserve |
|------|--------------------|
| `ManualSeekbars.java` (Open Camera) | Open Camera carries **no** per-file headers. Add one yourself recording provenance: `// Adapted from Open Camera, © 2013-2026 Mark Harman, GPL-3.0-or-later. https://sourceforge.net/p/opencamera/code/` |
| `CountDownView.kt` (Aperture) | Both SPDX lines verbatim, including `SPDX-FileCopyrightText: 2014 The Android Open Source Project` |
| `ExifUtils.kt` extract (camera-samples) | The AOSP Apache-2.0 header, plus a comment noting the `computeExifOrientation` fix |

**Extracts (a function or a shader, not a file)** get a one-line provenance comment at the
borrow site naming project, licence and URL, and an entry in a new
`docs/THIRD-PARTY.md`, with one line in README.md pointing at it.
That covers: the OBS shader, the Open Camera metering-rectangle and resolution-picker
functions, the `computeViewAngles` correction, Aperture's `Camera2Options` key set,
`adjustmentMatrix` / `decodeDownsampled`, and (if used) SurfaceStream `gl/` or grafika
`gles/`.

`THIRD-PARTY.md` should be a table of: file or function → upstream project → licence →
upstream URL → one line on what was changed. Exact notices to include:

- Open Camera — © 2013-2026 Mark Harman, GPL-3.0-or-later, https://sourceforge.net/p/opencamera/code/
- OBS Studio — © OBS Project contributors, GPL-2.0-or-later, https://github.com/obsproject/obs-studio
- LineageOS Aperture — © The LineageOS Project, Apache-2.0, https://github.com/LineageOS/android_packages_apps_Aperture
- android/camera-samples — © The Android Open Source Project, Apache-2.0, https://github.com/android/camera-samples
- google/grafika — © The Android Open Source Project, Apache-2.0 (only if used)
- shun-yao/SurfaceStream — MIT, https://github.com/shun-yao/SurfaceStream (only if used)

Apache-2.0 also asks that a `NOTICE` file, if the upstream has one, be reproduced. None of
the three Apache sources here ships a NOTICE with content relevant to these extracts, so
the README pointer plus `THIRD-PARTY.md` is sufficient.

**No attribution needed** for: ffmpeg filter names in a command string, platform APIs, and
every idea taken from a proprietary tool (Dragonframe, Stop Motion Studio) — behaviour is
not copyrightable and none of their code is being used.

---

## 5. Licence note — what forecloses what

**Nothing recommended here forecloses a future public release under GPL-3.0-only**, which
is komadori's standing default. Specifically:

- Open Camera is GPL-3.0-**or-later**, so it can be taken as plain GPLv3.
- OBS Studio is GPL-2.0-**or-later**, so it can be upgraded to GPLv3.
- Aperture, camera-samples and grafika are Apache-2.0, one-way compatible with GPLv3.
- SurfaceStream is MIT. ffmpeg filters involve no code at all.

**What it does foreclose:** copying Open Camera or OBS code makes a published komadori
GPL-3-only, permanently. It could never be relicensed MIT/Apache, dual-licensed, or made
proprietary. That is not a plan that exists, so the cost is nominal — but it is real and it
is one-way. If keeping that option open ever matters, items 3, 5, 7 and 9 in the borrow
table are the ones to reimplement from the descriptions in section 2 rather than paste;
each is small enough that the descriptions are sufficient.

**Two hard stops:**

- **StopmotionCamera has no licence file anywhere.** Treat as all rights reserved. Read it
  for the two numbers in section 2; copy nothing.
- **linuxstopmotion's licence is uncertain in the evidence.** One survey reports its
  per-file headers say GPL-2-**or-later** (compatible), another reports GPL-2.0-only (which
  would *not* combine with GPL-3.0-only and would quietly poison a public release). This was
  not resolved. Since the recommendation is to take only its design idea and write fresh,
  the question never has to be answered — but do not paste from it without checking.

---

## 6. Order of work

**Phase 0 — do first, because delay makes it more expensive.** These change data already
being written to disk, or fix bugs that are corrupting projects now.

1. **Max-resolution capture** (borrow #1). Every frame shot before this is permanently
   binned. Verify per-lens on the phone; ids 2/3/4 may lie about capabilities.
2. **Move frame order out of the filename.** `project.json` with `schemaVersion`,
   `appVersion`, title, created/updated, fps, dng flag, and a `frames` array of
   `{file, hold}`. Migrate `timing.txt` on first read. Keep `frame_%04d.jpg` as the spelling
   but drive it from a persisted monotonic `nextCaptureId` and **stop renumbering**. Keep
   the directory name as the existing timestamp — it sorts, and rename becomes a metadata
   write. Write via temp-file-and-rename so the write is atomic.
   The stated reason for contiguity is stale: the comment above `deleteCurrent()` says
   "ffmpeg can consume the directory directly", but `writeExportList()` emits a concat list
   and `export-command.txt` reads `-f concat -safe 0 -i export.txt`. Concat does not care
   about names or gaps.
3. **Fix the DNG orphan bug** while you are in there. `deleteCurrent()` (CaptureActivity.kt:592)
   renames only `*.jpg` — `remaining` comes from `frames()`, which filters to JPEG. The
   victim's `.dng` is never deleted and no `.dng` is ever moved, so after the first delete
   every DNG is paired with the wrong JPEG, silently. Removing the renumber pass removes the
   bug and the un-journalled `tmp_%04d` two-pass window with it (process death between
   passes currently leaves the project reading as empty and strands `tmp_*` forever).
4. **`equivMm` active-array correction** (borrow #7) and **per-lens preference keys**
   (section 2). Both are cheap now and migrations later.

**Phase 1 — needs 1, 4, 5.** They fall out of phase 0 almost for free.

5. **Project management (1).** RecyclerView + GridLayoutManager over the existing
   `listFiles()`; poster = first frame via `ThumbnailUtils` into an `LruCache`, no thumbnail
   files on disk; set `JPEG_THUMBNAIL_SIZE` for future captures. Inline debounced title edit
   on the card, not a dialog. Keep the zero-frame filter. Warn on duplicate size when DNG is
   on (~25MB/frame — a 200-frame duplicate is 5.8GB). Skip soft delete.
6. **Insert and reorder (4).** List splices. Model insert as Eagle does: no insert mode —
   a capture lands before the selected review frame, or appends when at the live end.
   `refreshOnion()` must ghost the frame *preceding* the insertion point, not `frames().last()`.
7. **Import (5).** SAF picker, copy in under a new capture id, bake EXIF orientation at
   import (borrow #10), and **guard dimensions** — reject or letterbox anything whose W×H
   differs from frame one, or the concat encode fails or produces garbage. That guard is the
   highest-value ten lines in the feature.
8. **Snapshot undo** across all of the above (~40 lines), paired with an eager `project.json`
   write so the data survives even though the undo stack does not.

**Phase 2 — need 9, the borrow-heavy phase.** Nearly all of it is section-1 and section-2
material, so it goes fast: `ManualSeekbars` (#3), tap-to-focus (#5), resolution picker (#9),
the `Camera2Options` key set (#6), then the read-and-rewrite robustness items — AF timeout
and null state, the 10s open timeout and the catch list, thermal monitoring.

**Phase 3 — need 3, interval capture.** Countdown view (#8) plus a cancellable coroutine
loop with drift correction, back-pressure and `FLAG_KEEP_SCREEN_ON`. Do this *after* the
save-queue shape from section 2, or DNG at short intervals will outrun the writer.

**Phase 4 — need 2, guides, in this order** (which is not the order the feature name
implies):

9. Difference blend on the onion layer, plus darks/lights and a 2-5 frame echo. Under two
   hours, and it does more for a 2mm move than every drawn line combined. Two things to
   verify on the device first: that a hardware-layer blend actually composites against the
   TextureView, and that the onion ImageView's `CENTER_CROP` matches the still's true aspect
   — a silent 2% crop there invalidates every judgement made through it.
10. Punch-in magnification. View-space transform first; `SCALER_CROP_REGION` on the preview
    request *only* if softness bothers you, reset on the still request. Guides must transform
    with the image or they lie.
11. Persistent marks: exactly two tools (tap = cross, drag = line), normalised coordinates in
    the project, white-over-black offset lines, a lock, long-press the existing Guides button
    to open the sheet.
12. Increment ticks on a line, current tick driven by the frame counter.
13. Level readout from `TYPE_GRAVITY` with calibrate-and-subtract and a ±90° case.
14. Reference-still overlay: the onion machinery pointed at a SAF-picked image. ~30 lines.

**Phase 5 — need 6, chroma key.** ffmpeg in the export command (#11) first; it may be the
whole feature. Then spend an hour proving `RuntimeShader` + `setRenderEffect` on the actual
TextureView before committing to a live preview keyer — if it works, the OBS shader (#2)
goes in with no EGL at all and also keys captured stills via `BitmapShader`. Only if it
fails, go GL with SurfaceStream/grafika. **Key the preview, never the capture** — write the
raw green JPEG to disk so a bad key costs an afternoon of re-export, not a shoot.

**Phase 6 — need 8, image adjustment.** `adjustmentMatrix` (#4) as a live `ColorMatrixColorFilter`,
with the parameters stored per frame in `project.json` and applied at export, so the capture
stays untouched.

**Phase 7 — need 7, titles.** A title card shot as an ordinary frame, or `drawtext` in the
export command. Last because it is the cheapest and least needed.

---

## Where the evidence is thin

- **`RuntimeShader` + `setRenderEffect` on a TextureView specifically** was not verified on
  hardware. It should work (TextureView is a hardware layer) and it has known rough edges.
  It is also API 33 against minSdk 31 — always true on both phones, but it is a guard. Prove
  it before building UI on it; the shader is the same either way, so nothing is wasted.
- **`SENSOR_PIXEL_MODE` per physical lens** is inferred from a sample, not measured here.
  The sample itself is sloppy (`if (maxRawSize != null) fullSupported = true` overrides the
  capability check, and it never confirms the size is in the *still* stream map). Verify on
  each of the five ids.
- **The `equivMm` correction** may be a no-op on this sensor. Measure active vs pixel array
  before and after.
- **linuxstopmotion's exact licence** — see section 5.
- **Hardware-layer blend modes over TextureView** (phase 4 item 9) — same class of
  unverified claim; test before designing around it.
