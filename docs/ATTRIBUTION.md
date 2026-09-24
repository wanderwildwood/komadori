# Attribution

Code and algorithms taken from other projects, and what each obliges.

## OBS Studio — chroma key
**Used in:** `ChromaKey.kt`
**Licence:** GPL-2.0-or-later
**Taken:** the approach of `chroma_key_filter_v2.effect` — measuring distance in
chroma space rather than RGB, box-filtering chroma before measuring so the matte
edge does not follow sensor noise, and suppressing spill separately from the key.
Transcribed to AGSL rather than copied verbatim; the structure and the reasoning
are theirs.
**Obligation:** GPL-2.0-**or-later** upgrades cleanly to GPL-3.0, so this is
compatible with komadori's GPL-3.0-only licence. It does mean komadori can never be
relicensed permissively.

## Open Camera (Mark Harman) — focus curve, tap-to-focus details
**Used in:** `CameraController.focusForSlider`, `CameraController.focusAt`
**Licence:** GPL-3.0-or-later
**Taken:** the non-linear focus mapping `(100^t − 1)/99`. Focus distance is measured
in dioptres, so a linear slider spends nearly all its travel between 30cm and
infinity and gives almost nothing to the close range — the only part a puppet
animator uses. Also two hard-won details: AF and AE region counts are advertised
separately and a lens may offer one without the other, and a null `CONTROL_AF_STATE`
means the device never reports one, so waiting for a locked state hangs for ever.
**Obligation:** compatible with GPL-3.0-only.

## LineageOS Aperture — post-processing mode enumeration
**Used in:** `CameraController.discoverPinnableModes`
**Licence:** Apache-2.0
**Taken:** the approach of querying each availability key before setting a mode,
rather than setting modes blind. Reimplemented; no code copied.
**Obligation:** attribution only.

---

Everything else is written from scratch. Where a survey suggested adapting an
existing implementation, it was measured against writing it directly and the
shorter path was taken — see `docs/PORT-PLAN.md`.

## Ideas, not code

No licence attaches to how a program behaves, and none of the following involved
reading anyone's source. Recording them anyway, because they were not arrived at
independently:

- **Stop Motion Studio** — the shape of the capture screen, the timing model of
  one project rate plus integer per-frame holds, the filmstrip dragged past a
  fixed centre marker, and tap-and-hold to lock focus with a square and a haptic.
  komadori exists to replace it on a phone whose other lenses it cannot reach.
- **Dragonframe** — increment ticks along a drawn motion path, with the tick for
  the frame about to be shot lit; the focus pull as two deliberately-set ends
  rather than autofocus; guides drawn so they stay readable over any set; and the
  idea that contiguous numbering is a step you take before handing frames on,
  not something maintained live.
