# Decisions – BabaCut

Newest first. Entries before 2026-11-08 are reconstructed from HANDOVER.md, README and commit history.

- 2026-12-23 – Media Manager pages are English only. Context: the earlier brief (5c2735f7) asked for a German
  translation under the English text; the owner's later instruction with the text (K-2145) says "wörtlich, nur
  Englisch". Choice: follow the later owner instruction; no German or Persian part. Who: video-editor-entwickler
  (task 642129fa). Tags: area/website, type/decision

- 2026-12-05 (schreiber, task fd7c0085): the fold writes curated knowledge into `KNOWLEDGE_PROJECT.md`, as
  `docs/changes/README.md` says; `KNOWLEDGE.md` stays the hub-generated extract. The brief's name "KNOWLEDGE" was read
  as this curated file.

## 2026-12-05 – Trim is non-destructive clipping; trim UI is a segment picker plus filmstrip sheet (owner chat, folded from 2026-12-05-trimloop)
- **Features may be built directly from the owner's chat on an `agent/…` branch with a PR** (option A), not only via hub tasks. The owner asked for the direct path for trim and the loop fix in this release. #area/release #type/decision
- **Trim is non-destructive:** per segment `inMs` and `srcDurationMs`; `durationMs` is the effective length. Options were re-encoding on trim (slow, lossy) or clipping metadata (instant, reversible). Chosen: clipping. Export uses Media3 `ClippingConfiguration` (`Exporter.kt:49-51`); per the author, fast concat is skipped when anything is trimmed. #area/export #type/decision
- **Trim UI:** segment picker with equal-sized rows, plus a filmstrip sheet with two 44 dp handles and fine control by lifting the finger. Long-press on Save trims the end of the last segment (`MainActivity.kt:431`, `showTrimSheet` at `MainActivity.kt:2380`). Reason: the owner cannot hit short segments in the scrub bar with a finger. #area/ui #type/decision

## 2026-11-18 – KNOWLEDGE.md is only the hub-generated extract; curated knowledge in KNOWLEDGE_PROJECT.md (task 70e3e60d)
- **`docs/KNOWLEDGE.md` is now only the hub-generated extract; curated project knowledge lives in `docs/KNOWLEDGE_PROJECT.md`.** Reason: the doc check gives KNOWLEDGE.md a 120-line budget and says it becomes the generated hub extract; the 153 hand-written lines were moved verbatim (nothing deleted), so no project fact depends on the hub having adopted it. Fragment "Knowledge" sections are folded into KNOWLEDGE_PROJECT.md from now on. #area/docs #type/decision


## 2026-11-14 – 1.1.7 cancel design, A20 top scrim, 1.1.6 versionCode rule (tasks b06437d2, bff4da85, d84d45a8)
- **Cancellable export for 1.1.7** (plan `docs/plans/2026-11-15-cancellable-export-1-1-7.md`): cancel via a run token (`ExportRun`, one `AtomicReference<Phase>`) checked inside the loops of `OverlayAudioRenderer.decodeFresh`/`renderMix` and `VideoConcat.copyTrack`, plus `Transformer.cancel()` on main. Rejected: `Thread.interrupt()`/`shutdownNow()` (MediaCodec/MediaExtractor ignore interrupts, cleanup would be skipped) and coroutines (not used in the export path, larger rebuild). #area/export #type/decision
  - Cancel is accepted until saving to the gallery starts, then the button is disabled. Rejected: aborting the MediaStore copy (half-written `IS_PENDING` row for a gain of seconds).
  - The fast-concat fallback must not re-encode after a cancel (catch `CancellationException` before the generic catch in `Exporter.export`).
  - Cleanup deletes exactly the files the run tracked (output, overlay mix WAV, partial decode temp); no auto draft backup, no prune, segments/session untouched. Rejected: prefix sweep of `cacheDir` on cancel (would delete a second export's fresh files); the sweep stays at app start only.
  - UI: BabaCut `Sheet` with `LinearProgressIndicator` in `Sheet.ACCENT`, secondary Cancel button reusing PR-4's `btn()` (extracted to `Sheet.actionButton`), Back = cancel, outside tap/swipe ignored, no confirmation dialog, "Export cancelled" as Toast. Rejected: status pill (overwritten by the playback ticker), confirmation dialog (nothing is lost).
  - Dismissal is gated on cancel acceptance (review of PR #48): Back, the Cancel button and the `Sheet` close X (new `Sheet.setOnCloseRequest`) all call one `onCancelRequest()` that dismisses only when `Exporter.cancel()` returns true; otherwise the sheet stays and switches to the saving look (`Exporter.Listener.onSaving()`, button disabled, X hidden). Rejected: `setOnCancelListener` (notification after the dialog closed, not a veto) and `setCancelable(false)` alone (does not stop the X's direct `dlg.cancel()`).
  - Two PRs (engine PR-7a, UI PR-7b); versionCode set only in PR-7b. The insert-time conversion dialog stays non-cancellable in 1.1.7 (out of scope; follow-up candidate reusing `ExportRun`/`ExportProgressSheet`).
- **Closes the "Open (owner/planner)" point of 2026-11-13 (top scrim and versionCode)** (planner resolution):
  - **versionCode rule: one code per Play upload, not per merge.** PR-1 sets `versionCode 85` / `versionName "1.1.6"`; PR-2…PR-6 do not touch `app/build.gradle.kts`; the 1.1.6 store build (tag `v1.1.6`) ships as 85. Every further upload to Play (any track) or tester build gets +1. 1.1.7 takes the next free code after the last 1.1.6 upload, not a fixed 86 (supersedes "1.1.7 / versionCode 86" in hub knowledge #2753 and the design-polish plan). Reason: PR merges and CI debug builds are not tester builds; Play only rejects an already-uploaded code. The HANDOVER §8 phrase "every build: versionCode +1" means a build handed to owner/testers. #area/release #type/decision
  - **The top scrim (rest of A20, concept item 1, approved option A) is carried by PR-6 after PR-5**, not by a follow-up task. #area/ui #type/decision
- **Open question: two different PR-6 plans exist** (both merged, no record of which one wins). `plans/2026-11-15-a20-top-scrim.md` (task d84d45a8, PR #46): `enableEdgeToEdge()` on every API level, replaces PR-1's root padding with full-bleed video, code-built eased gradient (`bars.top + 120 dp`, black 55 % → 0 % over 6 stops, new `ScrimGradient.kt` + test; reasons: worst-case contrast 4.7 : 1, XML gradients have only 3 stops, `setColors(int[], float[])` needs API 29). `plans/2026-11-15-a20-top-scrim-pr6.md` (task bff4da85, PR #47): fixed 120 dp XML gradient `bg_top_scrim.xml` (60 % → 0 %) above `previewView`/`playerView`, no `MainActivity.kt` change, full-bleed video explicitly not part of 1.1.6 (WYSIWYG risk: overlay mapping and preview crop would change on API 35/36 only). The planner should pick one before PR-6 starts and mark the other superseded. #area/ui #type/decision

## 2026-11-13 – CI app screenshots: triggers, test data, no third-party action (task a6b39af0)
- Triggers exactly as in the brief (after the owner returned PR #31 at the merge decision): `pull_request` to `main` touching `app/src/main/res/**`, `app/src/main/java/**/*View*.kt` or `app/src/main/java/**/Sheet*.kt`, plus manual start. The earlier self-paths (workflow file, `scripts/screenshots/**`) only proved the PR before the file existed on `main` and were removed; afterwards `gh workflow run screenshots.yml --ref <branch>` tests such changes. #area/ci #type/decision
- Test data = the emulator's synthetic camera scene (`-camera-back emulated`) plus the typed text "BabaCut Test"; the review screen needs one recorded segment and the emulator has no real camera content. #area/ci
- The third-party `reactivecircus/android-emulator-runner` was removed after the Freigabe-Agent review ("fremder Baustein"); the emulator is installed with `sdkmanager`/`avdmanager`. Only `gradle/actions/setup-gradle` remains outside `actions/`. #area/ci #type/decision

## 2026-11-13 – 1.1.6 plans: PR cut and small design choices (tasks d392d839, e99e35a9, 30d90d59)
- PR cut: PR-1 = A1 + version bump 85 / "1.1.6"; PR-2 = A19 (`SheetRows.kt` only); PR-3 = A22 + A23 (`SegmentProgressView.kt`, `MainActivity.kt`, new `ReviewTime.kt`); PR-4 = press feedback + 48 dp; PR-5 = long translations. `MainActivity.kt` is edited strictly serially (PR-1 → PR-3 → PR-4 → PR-5), `SheetRows.kt` by PR-2 then PR-4. A22/A23 left PR-1 (plan d392d839) because they must not share a PR with A1/A19 on those files; A22 rides with A23 because its screenshots only make sense after A1 moves the bar below the status bar (plan e99e35a9 wins where it differs). #area/release #type/decision
- A1: inset padding on `binding.root` (`MainActivity.kt:276`) without `enableEdgeToEdge()`; rejected `windowOptOutEdgeToEdgeEnforcement` (ignored at targetSdk 36). A19: label `textAlignment = VIEW_START` plus 16 dp/12 dp gaps in `SheetRows.kt`; rejected `supportsRtl=true`. A22: 1 dp 55 % black outline; rejected `setShadowLayer` (no hardware support on API 26–27). A23: pure `ReviewTime.kt`; rejected rounding `fmt()`. #area/ui #type/decision
- A7 keeps the buttons enabled (alpha 0.35 as locked look) and shows a toast on tap, because a disabled view cannot receive the tap that should explain why nothing happens. A4 status pill: max 2 lines instead of the concept's 1, so the fr/de delete warning stays readable. A18 uses explicit Unicode isolates (U+2068/U+2069) in a pure Kotlin helper (`StatusText.kt`) instead of androidx `BidiFormatter`, so it is testable on the JVM. #area/ui #type/decision
- **Open (owner/planner):** one versionCode 85 for the whole 1.1.6 cycle (plans recommend it) versus the rule "every build +1" (store build would be 86). The top scrim (rest of A20, concept item 1) is approved but carried by no plan: proposal PR-6 after PR-5 or a follow-up task. **Closed 2026-11-14:** see the 2026-11-14 entry above (one code per Play upload; scrim = PR-6). #area/release #type/decision

## 2026-11-13 – Play application runbook: no bracket placeholders, no guessed deep links (task f16621ce)
- Placeholders in `docs/PLAY_PRODUCTION_APPLICATION.md` changed from `[Z1]`/`[BESTÄTIGEN: …]` to `‹Z1›`/`‹K1: …›`; the owner answers numbered items (Z1–Z7 values, K1–K8 each with its own answer form) instead of editing brackets, and the developer fills the text in. Reason: owner steps must not contain bracketed placeholders that look unfilled (hub knowledge #1757, R-258).
- No Play Console deep links: they need the developer-account id, which is not in the record; click paths are given instead.
- B3 ("1,000–10,000 installs") was labelled "owner decision" without record support; it is asked once more (K8) instead of being presented as decided.
- Owner steps only once their prerequisite exists (hub knowledge #1756): Z1–Z7 are read only after 1.1.5 is in the closed test; no decision card was created (hub knowledge #571).
- Review round on PR #27: K4 ("streichen") is an explicit source choice (a tester feedback / b own tests / c mixed / d unknown or omit); C1 gets a source sentence only for a, b or c. K7 (A1 level) and K8 (B3 range) accept alternatives. Rule: a rejected or unknown answer is never read as confirming the alternative.

## 2026-11-13 – The website stays HTML only; Markdown in docs/ is excluded by one glob (task dd98d806)
- Every Markdown file in `docs/` is project record and excluded by `"*.md"` in `docs/_config.yml`; a new public page must be an `.html` file. Reason: a per-file exclude list is a shared append point that conflicts on every parallel PR (5 of 7 PRs merged in 28 h edited it). `pages-check.yml` now verifies the built site (no `.md` in `_site`). #area/docs #type/decision

## 2026-11-12 – Literal percent via formatted="false", full Arabic plurals (task 0eecba17)
- `mic_hint` is read with `getString(id)` without format args, so `%%` is never collapsed and showed literally in
  tr/es/fr/ar. Decision: strings without args that contain `%` get `formatted="false"` and a single `%` (not `%%`);
  this silences `StringFormatInvalid` and renders correctly. `StringsConsistencyTest` guards `mic_hint`.
- Arabic `plurals/segments`: zero „لا مقاطع“, one „مقطع واحد“, two „مقطعان“, few „%d مقاطع“ (3–10),
  many „%d مقطعًا“ (11–99), other „%d مقطع“ (100+). Owner proofreads AR (checklist 1.1.5, section E).
- The 7 baseline entries were removed (16→9) so lint guards them again; `SuspiciousIndentation` and
  `UnsafeOptInUsageError` stay frozen (separate tasks). versionCode stays 84: `v1.1.5` is not tagged.

## 2026-11-12 – Done log split out of ROADMAP/KNOWN_ISSUES, union-merged (task 5d8b5cdc)
- 10 merges/reviews returned in 24 h after the first fix (#14). Remaining shared cause: the #14 rule "add a new entry
  at the top of ROADMAP 'Done' / KNOWN_ISSUES 'Resolved'" made every two parallel PRs insert at the same line, so the
  second always conflicted (verified: PR #16 head `e8e6f13` vs `main` `3fc36eb` → conflict in `KNOWN_ISSUES.md`).
- Decision: both logs move into the new append-only `docs/DONE.md` (new bullets at the end) with `merge=union` in
  `.gitattributes`; ROADMAP keeps Now/Next/Later, KNOWN_ISSUES keeps Open issues/Risks. Rule 6 "smallest record
  diff" in `docs/AI_NATION.md`. Tested: two branches appending to `DONE.md` → 1 conflict without the attribute,
  0 with it (`git merge-tree`).
- Not union: ROADMAP, KNOWN_ISSUES, KNOWLEDGE, HANDOVER (lines there are edited in place; union would silently keep
  both versions). Other return reasons are not repo-side: workflow PRs need the owner's merge (none open now: #7, #16
  merged) and a base merge after approval triggers a re-review by design (hub R-130).

## 2026-11-11 – Delete the legacy pr.yml (task cea0d561)
- `.github/workflows/pr.yml` deleted: it duplicated build + lint of `ci.yml` on every PR to `main`. `ci.yml`
  (`build-test-lint`) stays the only PR check. Delete-only PR: no new permissions, no secrets, no release/deployment.
## 2026-11-11 – Error texts from resources via UserFacingException (task 6f0c1893)
- Classes without a Context (`WhisperEngine`, `ModelManager`, `OverlayAudioRenderer`) throw
  `UserFacingException(R.string.x, args)`; the UI turns it into text with `ErrorText.of` (activity/exporter context, so
  the in-app language applies). Other exceptions keep their own (system) message; without one the localised label
  is the fallback. Chosen over passing a Context into these classes (narrower change, testable on the JVM).
- `Exporter` and `MainActivity` throw sites use the same exception; direct texts use `getString`.
- Scope as in plan A plus Exporter's "Keine Segmente" (same file, reaches the export sheet). GL/EGL, CrashLog (D) and
  the debug-only audio-check toast stay German. versionCode 84 / versionName 1.1.5, no tag.

## 2026-11-11 – Conflict-safe project record (task 9167d767)
- Cause of 11 returned merges/reviews in 24 h: all agent PRs rewrite the same record lines (state summaries,
  "next versionCode", CI paragraphs), so each merge conflicts the rest; protected workflow PRs (#5, #7) also wait
  for the owner and go stale. Same pattern as platform incident R-163 (mokisfood); the platform side (no re-review
  after base merges, one documentation task per project at a time) was fixed there.
- Repo side: five record rules in `docs/AI_NATION.md` ("Writing the record without conflicts"); `.gitattributes`
  `merge=union` for `docs/DECISIONS.md` only (append-only). Not for ROADMAP/KNOWLEDGE/KNOWN_ISSUES: their lines are
  edited in place, and union keeps both versions of an edited line (that is how the duplicates got in).
- Cleaned up, no content change: duplicate ROADMAP items (PR CI, Play re-application), 3 "Next" items already done
  by PR #12, stale `pr.yml` paragraphs in AI_NATION/KNOWLEDGE, duplicate German-error-text entry in KNOWN_ISSUES.
- Not done here (protected paths, owner merge): PR #7 (`build.yml`), deleting the legacy `pr.yml`. No app code, no
  versionCode bump.

## 2026-11-10 – FINETUNING.md mirrors the whole hub (task 9b560127)
- `docs/FINETUNING.md` now lists every insight `hub_finetuning` returns for `video-editor`, including `_cross`
  ones, not only the ones harvested from this repo. Reason: agents read the file before talking to the owner;
  cross-project rules (name the project, batch merge approvals, never drop his input silently) apply here too.
- Superseded items stay in the file struck through with a pointer to their replacement (traceability); the hub
  is the source of truth, the file is a dated mirror.

## 2026-11-11 – Task b9d022fb closed out (docs only)
- The owner sent PR #6 back (merge decision); its commits then reached `main` inside PR #12 (1eb2c6c, stacked). No
  new code: re-implementing would have duplicated what is on `main`. PR #6's branch was then merged with `-s ours` onto `main` (no force push), so PR #6 now carries only this
  docs close-out.
- Evidence: `main` CI run 43002550851 (`build-test-lint`), `unit-test-report`: 54 tests, 0 failures.
- Consequence for the 1.1.5 polish (scope A + B): versionCode 83 is taken, it gets **84**.
- Found: `pr.yml` still exists next to `ci.yml` (see KNOWN_ISSUES); not removed here to keep this PR docs-only.

## 2026-11-10 – CI on every push and pull request (task 40c40718)
- Built on the open PRs instead of a competing workflow: branch stacked on PR #6 (which already contains PR #5's
  commit), `main` merged in. Merging this PR makes PR #5 and #6 redundant (close them instead of merging).
- `pr.yml` renamed to `ci.yml` (workflow `CI`, job name `build-test-lint` = the status check to require).
  Triggers: `push` on all branches except `build-logs` (CI log branch, no code), `pull_request` to `main`,
  `workflow_dispatch`. Pushes to a branch with an open PR therefore run twice (push + PR); accepted for the "every
  push" requirement, cancelled per event/ref by `concurrency`.
- Still a separate workflow with `contents: read`; publishing stays in `build.yml`/`release.yml`. The push run on
  `main` duplicates the debug build of `build.yml` (~5 min of runner time per merge); accepted so `main` has a
  green/red CI status of its own.
- `lintDebug` made blocking **with a baseline** (`app/lint-baseline.xml`, wired via `lint { baseline = … }` in
  `app/build.gradle.kts`). The first blocking run (CI run 42887488201) failed with 15 errors, 85 warnings: the green
  lint step on PR #6 only meant `continue-on-error` had swallowed them. The baseline holds exactly those 15 errors
  (generated from that run's XML report, warnings excluded so they stay visible); any new error fails CI. The
  errors themselves are not fixed here (app code + 7 `strings.xml`, own task) – listed in KNOWN_ISSUES.
  `lintVitalRelease` (store builds) only checks fatal issues and was never failing on these, so nothing that
  blocked before is weakened.
- Tests and lint run only after a successful build, but independently of each other (`!cancelled()`), so a failing
  test does not hide lint results.
- New JVM tests without touching app code: `Loudness.gain`, `Caption.chunk`/`chunkSentences`, `EmojiDict.forWord`.
  No new frameworks (JUnit 4 as before). No `versionCode` bump beyond PR #6's 83: no app code changed here.
- Docs: `CONTRIBUTING.md` (English, technical) + a short German pointer in `README.md`.
- Evidence: CI run 42888492366 on 6a19a11 green (push event), 54 tests / 0 failures / 0 ignored in the report.
- Open owner step: mark `build-test-lint` as required status check for `main` (not possible with the agent token).
## 2026-11-10 – Play production re-application draft (task 036afa99, revised after review of PR #9)
- Draft in German in `docs/PLAY_PRODUCTION_APPLICATION.md` (excluded from the site), answers kept near the
  ~300-character field limit noted in HANDOVER §5. Console figures are placeholders Z1–Z7; facts only the owner
  knows (which features testers used, email feedback, device checks, Console completeness, whether fixes came from
  testers) are explicit `[BESTÄTIGEN: …]` placeholders – numeric Console totals do not establish them.
- Versions are listed as built/tagged in git (1.1.1/79, 1.1.2/80, 1.1.3/81, 1.1.4/82 tagged 2026-11-10), separately
  from closed-track delivery, which is unknown until the owner reads Z7 (internal vs. closed track). The C1 answer
  only keeps versions Z7 confirms on the closed track.
- The stale "apply now with 1.1.3 vs. ship 1.1.4 first" choice is removed. Recorded owner choice (hub decision
  2a5ce05a): small 1.1.4 with error messages in all 7 languages + release notes, then apply.
- Finding: the owner's `v1.1.4` (f7999a1) shipped other fixes (silence-hallucination filter, permission help, etc.)
  but not the error-label localisation – German labels remain on `main` (`MainActivity.kt` "Bild", "Umrechnung",
  "Umwandlung", "Spracherkennung", "Entwurf", "Kachelvideo"; `WhisperEngine.kt` "Modell konnte nicht geladen werden").
  Per the owner's choice that polish is still due before applying (next versionCode 83; separate task).
- No app code changed, no versionCode bump (docs-only).

## 2026-11-10 – Closed-test update planned (task d444acae, revised after review of PR #10)
- Proposal only, no code ("erst reden, dann bauen"): `docs/CLOSED_TEST_1_1_4_PLAN.md` (German, for the owner).
- Owner choice recorded, not re-asked (hub decision 2a5ce05a): "1.1.4 klein: Fehlermeldungen in allen 7 Sprachen +
  Neuerungen-Text, danach Antrag" = scope A + B, then the production application. D (English crash-report labels)
  stays optional and unapproved; C (TimelineRemap caption 300 ms clamp) deferred until PR #6 tests are on `main`.
- The owner's own `v1.1.4` (82, f7999a1, 2026-11-10) shipped other fixes but not A, so A + B target the next
  version: versionCode 83, proposed versionName 1.1.5 (owner to confirm). PR #6 also sets 82 and must be bumped.
- Scope A extended per review: `ModelManager.kt` download error, `Exporter.kt` save/MediaStore/re-encode/overlay-audio
  errors and `OverlayAudioRenderer.kt` "Kein Ton im Overlay" (all reach the toast or the export error sheet).
  Explicitly deferred: GL/EGL exception texts (not verified to reach the UI), system `e.message`, log-only texts.
- Claims narrowed: verified result is "the 7 `strings.xml` have the same 223 keys", not full runtime translation.
- Closed-track rollout history is not inferable from versionCode; marked `[BESTÄTIGEN]` for the owner (Play Console).
  "Changes were shipped during the test" may only be used in the application if the Console confirms it.

## 2026-11-09 – No release for docs-only pushes (task f075de7b)
- `build.yml` push trigger gets `paths-ignore: docs/**` and `**/*.md`; `workflow_dispatch` stays. A push is skipped
  only when *every* changed file matches; mixed pushes still build and publish `build-N`.
- `docs/**` covers the website too (HTML/CSS/JS); website changes never affect the APK, so no build is needed.
- Workflow files are not ignored: a change to `build.yml` itself (including this one) still triggers a build.
- No `versionCode` bump in this PR: the app is unchanged (CI config only, same as PR #5). `main` is at 82 (owner
  build 1.1.4); 83 is planned for the next app update (see the 2026-11-10 closed-test entry), so a bump here would
  only create a conflict. The merge build of this PR (it changes `build.yml`, so it is not skipped) republishes
  versionCode 82 as a new `build-N`. Updated 2026-11-10 when merging `main` (1.1.4) into this branch; before that
  the text said 81. Updated 2026-11-11 when merging `main` again (PR #9/#10): stale "PR #6 already claims 83" removed.
  Updated again 2026-11-11 (afternoon) when merging `main` (#12, #6): 3 of the last 5 releases (`build-109`,
  `build-110`, `build-112`) came from docs-only merges (#10, #9, #6), which this change would have skipped.
- Skipped pushes do not consume a run number, so `build-N` numbers stay consecutive for real builds.

## 2026-11-09 – Pull-request CI (task 0b65e2ce)
- New `.github/workflows/pr.yml` instead of adding `pull_request` to `build.yml`, so PR runs can never reach the
  release/`build-logs` steps. Permissions `contents: read`.
- Lint runs but is non-blocking (`continue-on-error` on the step), because the code was never linted and no Android
  SDK was available in the agent container to create a baseline. Chosen over `lint { abortOnError = false }` in
  Gradle so that `lintVitalRelease` still guards store builds. Follow-up: baseline, then blocking.
- No `versionCode` bump: no app code changed and PR runs produce no tester build.

## 2026-11-10 – Proposal for splitting MainActivity.kt (task de9795a4)
- Proposal only, no code: `docs/MAINACTIVITY_SPLIT.md`. Recommended: plain Kotlin controllers sharing one
  `ProjectState` + a small `Host` interface; no ViewModel/Compose/DI migration (that would be a rebuild).
- Order by risk: pure logic with JVM tests first (caption timing, gain ranges, session JSON), wide-coupled UI
  (review, mosaic, overlays, recording) last. One move-only PR per step, `versionCode` +1, phone checklist per step.
- Session/draft JSON keys must not change (user work). Prerequisite: PR CI (#5) and JVM tests (#6) merged.
- Status: waiting for the owner (3 questions in §6 of the proposal). No versionCode bump: docs-only.

## 2026-11-10 – Self-hosted Vazirmatn web font (task 6c203aca)
- Google Fonts removed from all five pages (index, 404, support, imprint, privacy – the brief named three).
- Vazirmatn v33.003 from the upstream release (github.com/rastikerdar/vazirmatn), static Regular (400) and Bold (700)
  woff2 only – the weights the old Google link requested; ~100 KB total, no variable font, no subsetting.
  SIL OFL 1.1 licence shipped next to the files (`docs/assets/fonts/OFL.txt`).
- Font stack in `style.css` unchanged (`"Vazirmatn","Noto Sans Arabic",Tahoma,…` for `lang="fa"`); `font-display:swap`.
- No versionCode bump: website-only change, no app build.

## 2026-11-09 – First JVM unit tests (task b9d022fb)
- Pure decision of `Downscaler.transcodeReason` extracted into `TranscodePolicy.reason(mime, width, height,
  rotation, fps, colorTransfer)`; Downscaler still reads the `MediaFormat` and delegates. Same rule and order
  (codec → >1080p → >31 fps → HDR), same texts. Extracted into a new object instead of testing `Downscaler`
  directly, because `Downscaler` creates a main-thread `Handler` on class load, which fails on the JVM.
- `TranscodePolicy` copies `COLOR_TRANSFER_ST2084`(6)/`COLOR_TRANSFER_HLG`(7) to stay Android-free;
  `MediaFormatConstantsTest` guards the copy against android.jar.
- Plain JUnit 4.13.2, no Robolectric/mocking library: `TimelineRemap` only needs data classes. No
  `unitTests.isReturnDefaultValues`, so an accidental Android call in a test fails loudly instead of returning 0.
- `testDebugUnitTest` is **blocking** in `pr.yml` (lint stays non-blocking).
- `versionCode` 81 → 82, after merging `main` (owner build 1.1.4 = 82) → **83**: app code was touched, and the merge to
  `main` produces a tester build. `versionName` stays 1.1.4 (no user-visible change).
- Branch stacked on PR #5 (`pr.yml` exists only there); merge PR #5 first.
- Tests document current behaviour, including two quirks found while writing them (see KNOWN_ISSUES).

## 2026-11-09 – Pull-request CI (task 0b65e2ce)
- New `.github/workflows/pr.yml` instead of adding `pull_request` to `build.yml`, so PR runs can never reach the
  release/`build-logs` steps. Permissions `contents: read`.
- Lint runs but is non-blocking (`continue-on-error` on the step), because the code was never linted and no Android
  SDK was available in the agent container to create a baseline. Chosen over `lint { abortOnError = false }` in
  Gradle so that `lintVitalRelease` still guards store builds. Follow-up: baseline, then blocking.
- No `versionCode` bump: no app code changed and PR runs produce no tester build.

## 2026-11-09 – `project.team` requested (task 4e8e8c10, resumed)
- The earlier 403 on `hub_request_decision` is gone; the request was filed (hub decision id `7f90c967`, decider:
  Gremium). Options (German for the owner): 1. Schlank – Entwickler + Code-Reviewer + QA-Tester (kits: core, qa);
  2. Ausgewogen – plus Texter + Security-Review (kits: core, ui, qa, copy, security); 3. Wachstum – plus Growth +
  Asset-Ersteller (kits: core, ui, qa, assets, copy, security, growth).
- Recommendation: option 1 now, extend to option 2 after Play production access. This differs from the 2026-11-08
  draft (which recommended a launch team): no revenue is possible before production access, the owner keeps
  overhead small for projects without revenue, and the website legal items (fonts, imprint) are small enough to be
  single tasks without a dedicated role. Predicted owner choice: option 1 (option 2 possible). If no decision:
  current state (developer + code reviewer).

## 2026-11-09 – Deep-integration inventory (task 9299e3fd)
- Docs-only inventory; no code changed. Result: `docs/AI_NATION.md` "State and backlog (2026-11-09)".
- Backlog order (proposed via `hub_propose_tasks`, owner releases): PR CI first (no tests, no PR checks today),
  then first unit tests, no release for docs-only pushes, self-hosted font, Play re-application draft, 1.1.4 plan,
  `MainActivity.kt` split proposal.
- PR #1 left untouched although it is superseded by the merged PR #2; closing it is the owner's call.

## 2026-11-08 – Owner profile harvested (task 9b8fbac3)
- 19 owner insights (3 `_cross`, 16 project) distilled from HANDOVER, README and commits; submitted to the hub and
  recorded in `docs/FINETUNING.md`. The file is excluded from the public site via `docs/_config.yml`.
- This branch is stacked on PR #1 (onboarding) because the record files only exist there; merge PR #1 first.

## 2026-11-08 – Onboarding into AI Nation
- Agents work on `agent/…` branches with pull requests; no direct pushes to `main`, no self-merge.
  Previously Claude pushed straight to `main` (HANDOVER §2). Note: every push to `main` creates a public GitHub
  release with an APK, so merges should be deliberate.
- Project record: existing root `HANDOVER.md` stays (not renamed); new record files live in `docs/` and are
  excluded from the GitHub Pages site via `docs/_config.yml`.
- ~~Pending: `project.team`~~ (filed 2026-11-09, see above). The request could not be filed at first: `hub_request_decision` returned 403 (forbidden)
  for role `video-editor-entwickler`. Prepared draft (to be filed by a role with permission; owner text in German):
  1. Schlank – Entwickler + Code-Reviewer – kits: core, qa (lowest cost; tests/stability only).
  2. Launch-Team – kits: core, qa, copy, security, growth (Play approval, imprint/privacy, store copy, tests + PR CI).
  3. Voll – kits: core, ui, qa, assets, copy, security, growth, sales (fastest growth, highest cost before launch).
  Recommendation: option 2 – no subscription revenue without Play production access; it lowers legal risk
  (imprint, Google Fonts) and prepares Pro conversion at moderate cost. Predicted owner choice: option 2.
  If no decision: option 1.

## Earlier (reconstructed)
- **Monetisation:** BabaCut Pro subscription (Play Billing 8): monthly 2.99 €, annual 19.99 € with 7-day trial;
  free tier limited to 1080p and watermark; crown marks Pro features.
- **Privacy by design:** no account, no upload, no ads; Play data-safety "no data collected".
- **On-device captions** with whisper.cpp (Tiny/Base/Small as "Top/Ali/Baba"; Base default).
- **AI background removal rejected** for tile mode (step 3a); camera shown as framed tile instead.
- **Gradle build cache off** (it produced stale intermediates).
- **No R8/minify.**
- **Insert-time transcoding** of HEVC/AV1, >1080p, >30 fps and HDR videos to H.264 1080p (1.1.2).
- **Captions re-recognised automatically after cut** (1.1.3).

## 2026-11-11 – FINETUNING.md re-sync to 63 insights (task 9b560127)
- Added the three insights of 2026-11-11 (protected-merge safety statements, one-off budget bumps, human in control
  for sensitive security/finance actions); refreshed the stale "PR CI is Next" note (CI exists since PR #12).

## 2026-11-11 – Crash report stores neutral keys, labels localised at display time (task a0f44077)
- `CrashLog.install` runs with the application context inside the uncaught-exception handler; resolving strings
  there would not reliably follow the in-app language and adds work to a crashing process. The file therefore
  stores language-neutral keys (`time`, `thread`, `version`, `device`); `CrashLog.localised(activity, report)`
  applies `crash_label_*` from the activity context when the report is shown (start sheet and Settings).
- Reports written by 1.1.4 and earlier (German keys) are mapped as well; the stack trace is never touched.
- The copied text (clipboard) is the localised version the user sees.
- No `v1.1.5` tag exists, so versionCode 84 / versionName 1.1.5 stay unchanged.

## 2026-11-11 – Part D re-dispatch builds on PR #17 instead of re-implementing (task 84b19ca3)
- Task 84b19ca3 has the same scope as a0f44077, whose PR #17 already meets the definition of done (code, 7×4 strings,
  `CrashReportTextTest`, KNOWN_ISSUES/DECISIONS). This branch is stacked on #17's commit and only adds the A+B+D note
  to the ROADMAP "Ship 1.1.5" item. Merge either this PR or #17 (this one contains #17), not both.

## 2026-11-12 – Design audit: top 5 favour the store app, website fixes batched (task 9defaf40)
- The audit uses the hub's `app` skill profile (apple-design, emil-design-eng, ui-cheatsheet, review-animations,
  break-ui, mobile-native) translated to Android. Owner decisions stay untouched: `supportsRtl=false`, TikTok-style
  sheets, dark portrait theme, coloured progress bar, crown/watermark for Pro.
- Top 5 = app items (insets, press feedback + targets, translation overflow, cancellable export, screenshot tests in
  CI), because users and revenue are in the store app; website findings W1–W5 (all small) wait for the relaunch or a
  small separate task.
- App screenshots come from a GitHub Actions emulator (API 35, 390×844 dp, en/de 130 %/fa), because agent
  containers have no Android SDK. The temporary workflow ran on a scratch branch only and is not merged; a permanent
  screenshot job stays improvement 5 and needs the owner's release (protected path `.github/workflows`).
## 2026-11-12 – 1.1.5 release notes drafted, FA/AR await owner proofreading (task 9c582082)
- Part B of 1.1.5: Play "What's new" text in 7 languages in `docs/RELEASE_NOTES_1_1_5.md` (each 274–381 of 500
  characters), excluded from babacut.io via `docs/_config.yml`. Replaces the one-line draft in
  `docs/CLOSED_TEST_1_1_4_PLAN.md`.
- Content is limited to what git shows since `v1.1.4`: A (error messages) and D (crash report labels); no
  "small improvements" claim, no superlatives.
- **Open:** the owner proofreads FA and AR before pasting. Nothing was uploaded to the Play Console.
- New CI workflow `pages-check.yml` builds `docs/` with the GitHub Pages Jekyll action on docs changes and fails if
  an excluded record file reaches the site. ROADMAP/HANDOVER/KNOWN_ISSUES left untouched on purpose (a parallel PR
  edits them, per the task brief).

## 2026-11-12 – Strings consistency guard and 1.1.5 phone checklist (task 6e3ee84a)
- New JVM unit test `StringsConsistencyTest` (runs in `testDebugUnitTest`, CI `build-test-lint`): reads the seven
  `res/values…/strings.xml` as plain text (regex, no Android or XML-parser classes) and fails if a key
  (`string`/`plurals`/`string-array`, `translatable="false"` skipped) from `values/` is missing in de/tr/es/fr/fa/ar,
  or if EN/tr/es/fr/fa/ar contains a German word from the 1.1.5 A/D localisation (small explicit list: "Fehler",
  "fehlgeschlagen", "Bild", "Umrechnung", "Umwandlung", "Spracherkennung", "Entwurf", "Kachelvideo", "Overlay-Video",
  "Zeit", "Gerät", "Keine Segmente"; whole words only). "Video" is left out on purpose (same word in EN/ES/FR).
  Extend the list when a new German leak is fixed.
- First run on main (2026-11-12): 251 entries in every file, no gaps, no German leaks, so no string fix and no
  `versionCode` change (stays 84 while `v1.1.5` is untagged).
- German owner checklist for the internal test of 1.1.5: `docs/TEST_CHECKLIST_1_1_5.md` (error in EN and FA, crash
  report labels, export sheet), excluded from babacut.io via `docs/_config.yml`.
