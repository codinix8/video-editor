# Change fragment 2026-12-24 – crash on "Save" with a missing recording (1.3.3, versionCode 92)

## Handover
- Owner crash report (1.3.2 test app, Xiaomi, Android 16): `VideoConcat.inspect` in `showExportDialog` threw because the
  first segment file was missing or unreadable. The report does not say why, so every path found in the code is closed:
  - `DraftStore.save` moved shared music library files. The same song twice in a project made saving fail after the
    segments had already been moved. Library files are now copied, and a failed save or load puts all files back.
  - A second activity instance (app opened from the installer, then from its icon) ran the start-up clean-up on the
    running project. The second instance now closes itself.
  - Deleting the last segment while "Undo" was open could bring back a segment without its file.
  - A recording that was cut off counted as usable by its length alone. It is now opened once to check.
  - Project files lived in `cacheDir`, which Android may clear at any time. They are now in `filesDir/work`.
- Review and export check all recordings first, remove unreadable ones and say so. Export start errors show a message.
- Settings → crash report also lists the last 20 handled failures (`CrashLog.note`).

## Known issues
- The cause of the owner's crash is not proven; it was not reproduced on a device. `CrashLog.notes` will show whether a
  file was missing (`exists=false`) or damaged if it happens again. #area/export #type/issue

## Tests
- `DraftFilesTest` (emulator): same song twice, missing audio track, failed save, failed load, damaged recording.
