# Concept: BabaCut

Distilled from [`/HANDOVER.md`](../HANDOVER.md) §1, §4 and §5 (German, owner-confirmed) and checked against `app/build.gradle.kts`
(versionCode 85 / 1.1.6, 2026-12-13). Nothing here is new product direction; new features need an approved concept
under [`concepts/`](concepts/).

## Purpose

An Android editor for short 9:16 videos built on one idea: **edit while recording, not afterwards**. The user records in
segments, adds overlays live, and the preview equals the recording.

## Target group

Creators of short-form video. The Persian community is a key segment (Farsi UI; model names Top/Ali/Baba; "Baba
rainbow" frame). The owner has no programming experience and tests on a phone (Xiaomi, Android 16) via the Play
internal test. UI languages: EN (default), DE, TR, ES, FR, FA, AR.

## Feature scope (owner-confirmed, HANDOVER §4)

- Segment recording up to 5 min, camera switch, resolution choice; review with loop, scrub bar, reorder/delete and undo.
- Overlays: image, text, picture-in-picture video, tile mode (own camera over a background video), mosaic (2–4 tiles).
- On-device captions (Whisper, 11 templates, editor, emojis); colour filters; platform safe-zone guides; snapping.
- Export up to 4K with size estimate and share; drafts with history (export backups).
- No account, no upload, no ads.

## Business model

**BabaCut Pro** subscription via Google Play Billing (`babacut_pro`: monthly 2.99 €, annual 19.99 € with 7-day trial).
Free tier: up to 1080p, watermark "Made with BabaCut", some templates/filters locked (shown with a crown).

## Design principles

- TikTok-style bottom sheets; fixed layout (`supportsRtl=false`); tip cards on first open.
- Privacy by design: processing on the device; no secrets in the repo; no superlatives in marketing copy.

## Constraints

Play production access and EU trader status are not verified (see [HANDOVER.md](HANDOVER.md)); large `MainActivity.kt`
(split proposal in [MAINACTIVITY_SPLIT.md](MAINACTIVITY_SPLIT.md)); UI, recording and export are tested by hand only.

## Open questions

- Apple-design concept (branch `concept/apple-design-2026-12`): four owner questions unanswered.
- Why `v1.1.5` was never tagged; provenance of the `release-1.2.0-12` store build.
