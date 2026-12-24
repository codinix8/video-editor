# Change fragment 2026-12-24 – delete from the trim sheet, zoomable scrub bar (1.3.1 / versionCode 90)

## Handover
- Owner (23.12. 23:58): (a) delete a segment directly where it is trimmed; (b) short segments (5 s in a long
  video) are too thin in the review bar to grab – a way to zoom in.
- (a) Trim sheet: red text button "Delete this segment" under the film strip → restores the review player and
  runs the existing `confirmDeleteSegment` (same confirmation, undo, caption/overlay adjustment).
- (b) `ScrubBarView`: pinch-to-zoom (1×–12×, `ScaleGestureDetector`), visible window follows the playhead
  and scrubbing; zoom factor shown above the bar; hit-testing, reorder gap and drawing use the zoomed mapping.
  Tapping now jumps on release (or first movement) instead of on touch-down, so the first finger of a pinch
  no longer moves the playhead; the last finger after a pinch is ignored until lifted.
- Strings `trim_delete_segment` in the 7 languages.

## Roadmap
- [x] Delete in the trim sheet; zoomable review bar (24.12., 90).
- [ ] Owner test: pinch on the bar with a long recording, grab a 5 s segment, reorder and delete while zoomed.

## Decisions
- 2026-12-24 (agent): pinch zoom on the bar itself instead of a separate zoom slider – no extra UI, familiar
  gesture, and the bar still shows the whole video at 1×.

## Knowledge
- `ScaleGestureDetector` must see the first ACTION_DOWN; otherwise the pinch is not recognised. Feed it on
  DOWN even when single-touch handling continues.
