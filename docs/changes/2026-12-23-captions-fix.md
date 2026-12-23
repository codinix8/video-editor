# Change fragment 2026-12-23 – speech recognition regression fix, 10-minute limit (1.2.1 / versionCode 88)

## Handover
- Owner (23.12.): speech-to-text stopped working "since the last update". Cause: PR #74 (1.1.6) changed the
  transcription segment list from `Pair(file, durationMs)` to `Triple(file, inMs, durationMs)`, but
  `startTranscription` still destructured `(_, durMs)` → `durMs` received `inMs` (usually 0) → 0 frames per
  segment → Whisper got no audio → "no captions". Segment boundaries used `it.second` for the same reason.
  Fixed (`(_, _, durMs)`, `it.third`). Regression lived in 1.1.6, 1.2.0 (85–87).
- Recording limit raised from 5 to 10 minutes (`MAX_TOTAL_MS`, `limit_reached` in all 7 languages). Audio is
  processed file-based; only the 16 kHz Whisper track is in memory (≈38 MB for 10 min). 4K at 10 min ≈ 6 GB is
  covered by the existing 3.5 GB file split; `checkFreeSpace` warns accordingly.
- Owner also reports two crashes in the last days (no details yet) – check Play Console → Vitals in the new
  account after the transfer, or ask for the time/scene.

## Roadmap
- [ ] Music overlays from a bundled, centrally managed library only (3 free, rest Pro); default background
      music loop with preset volume for every new recording – concept first ("erst reden, dann bauen").
- [ ] Evaluate newer on-device ASR options (see Knowledge) against whisper.cpp for the 7 app languages.

## Decisions
- 2026-12-23 (owner, chat): recording limit 10 minutes.

## Knowledge
- Kotlin destructuring silently binds positionally: changing a Pair to a Triple does not break
  `(a, b)` destructuring – the second value just changes meaning. Grep all destructurings when widening a tuple.

## Known issues
- Two unexplained crashes reported by the owner (Dec 2026), not yet reproduced. #type/bug
