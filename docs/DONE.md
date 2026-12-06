# Done log – BabaCut

Append-only log of finished work and resolved issues (project record, not published on babacut.io).
Since 2026-11-12 (task 5d8b5cdc) this file replaces the "Done" section of `docs/ROADMAP.md` and the "Resolved"
section of `docs/KNOWN_ISSUES.md`, which every PR used to edit at the same line.

**How to write here** (see `docs/AI_NATION.md`, "Writing the record without conflicts"):
- Add one new bullet **at the end of the file**: `- YYYY-MM-DD [done|fixed] … (task <id8>)`.
- Never edit, reorder or delete an existing bullet; to correct one, append a new bullet that names it.
- The file merges with `merge=union` (`.gitattributes`): on a local `git merge origin/main`, two PRs that both
  appended an entry keep both entries without a conflict.

## Done until 2026-11-11 (moved from ROADMAP "Done", newest first)
- [x] 2026-11-11 Fix D: crash report labels in `CrashLog.kt` localised in all 7 languages (4 keys `crash_label_*`;
      neutral keys in the file, labels applied at display time by `CrashReportText` + `CrashReportTextTest`); still
      versionCode 84 / 1.1.5, not tagged (task a0f44077).
- [x] 2026-11-11 Fix A: remaining German error labels and exception texts localised in all 7 languages (18 new keys,
      `UserFacingException`/`ErrorText` + `ErrorTextTest`); version 1.1.5 (task 6f0c1893). Not tagged.
- [x] 2026-11-11 Cause of the returned merges found and fixed in the repo (task 9167d767): every PR rewrote the same
      record lines → conflicts and duplicate entries. Conflict-safe record rules in `docs/AI_NATION.md`, union merge
      for `docs/DECISIONS.md`, duplicates/stale entries removed (ROADMAP, KNOWLEDGE, KNOWN_ISSUES, AI_NATION).
- [x] 2026-11-10 `docs/FINETUNING.md` synced with the fine-tuning hub: 63 insights (17 BabaCut, 46 `_cross`; re-synced 2026-11-11),
      grouped by area, newest first, 3 superseded items marked (task 9b560127).
- [x] 2026-11-11 Task b9d022fb closed out: its code (`TranscodePolicy`, `TimelineRemapTest`, `TranscodePolicyTest`,
      `MediaFormatConstantsTest`) reached `main` via PR #12 (1eb2c6c), not via PR #6. `main` CI run 43002550851:
      54 tests, 0 failures. PR #6 now carries only this docs close-out (branch re-based on `main` by a no-force `-s ours` merge).
- [x] 2026-11-10 CI on every push and PR (task 40c40718): `pr.yml` → `ci.yml` (workflow `CI`, check
      `build-test-lint`), build + unit tests + lint all blocking; new tests for `Loudness`, caption chunking and
      `EmojiDict`; `CONTRIBUTING.md` with local commands; lint baseline for 15 pre-existing errors. 54 tests, 0 failures
      (CI run 42888492366). Includes PR #5 and #6 (stacked).
- [x] 2026-11-09 No public APK release for docs-only pushes: `paths-ignore` (`docs/**`, `**/*.md`) in `build.yml`
      (task f075de7b; PR #7 brought up to date with `main` again on 2026-11-11). Verify on the next docs-only
      merge to `main` that no new `build-N` release appears.
- [x] 2026-11-10 Closed-test update planned (proposal only, no code) → `docs/CLOSED_TEST_1_1_4_PLAN.md`
      (task d444acae, revised after review of PR #10).
- [x] 2026-11-09 PR CI: `.github/workflows/pr.yml` runs `assembleDebug` + `lintDebug` on every PR to `main`,
      no release/tag (task 0b65e2ce). Lint is non-blocking until a baseline exists; unit tests follow.
- [x] 2026-11-10 Proposal for splitting `MainActivity.kt` → `docs/MAINACTIVITY_SPLIT.md` (12 move-only steps,
      no code; task de9795a4). Waiting for the owner's go on steps 1–5.
- [x] 2026-11-10 Vazirmatn web font self-hosted on babacut.io; no Google Fonts request left (task 6c203aca).
- [x] 2026-11-09 First JVM unit tests (task b9d022fb): 33 JUnit tests in `app/src/test` for `TimelineRemap` and
      `TranscodePolicy` (rule behind `Downscaler.transcodeReason`); `pr.yml` runs `testDebugUnitTest` (blocking).
- [x] 2026-11-09 Decision `project.team` requested from the hub (task 4e8e8c10; waiting for Gremium/owner).
- [x] 2026-11-09 Deep-integration inventory and backlog → `docs/AI_NATION.md` "State and backlog"; 7 tasks proposed
      to the hub (waiting for owner release, task 9299e3fd).
- [x] 2026-11-08 Owner profile harvested → `docs/FINETUNING.md` + hub fine-tuning store (task 9b8fbac3).

## Resolved until 2026-11-11 (moved from KNOWN_ISSUES "Resolved", newest first)
- 2026-11-11 Crash report labels ("Zeit", "Gerät", …) were German in every app language. Fixed in 1.1.5 (task
  a0f44077, option D): `CrashLog.kt` now stores neutral keys (`time`, `thread`, `version`, `device`) and
  `CrashReportText` labels them with the activity context when shown (4 new keys `crash_label_*` in all 7
  `strings.xml`); old German reports are mapped too. Stack traces stay as delivered. Phone check by the owner pending.
- 2026-11-11 Two CI workflows ran on every PR to `main` (legacy `pr.yml` next to `ci.yml`, doubled CI minutes).
  Fixed: `.github/workflows/pr.yml` deleted (task cea0d561); `ci.yml` (`build-test-lint`) is the only PR check.
- 2026-11-11 German words leaked into localised error messages (fallback labels "Bild", "Umrechnung", "Umwandlung",
  "Video", "Spracherkennung", "Entwurf", "Kachelvideo", "Overlay-Video" and German exception texts in
  `MainActivity.kt`, `WhisperEngine.kt`, `ModelManager.kt`, `Exporter.kt`, `OverlayAudioRenderer.kt`). Fixed in 1.1.5
  (task 6f0c1893): 18 new string keys in all 7 `strings.xml` (incl. Exporter's "Keine Segmente", not in the plan
  table); `UserFacingException` + `ErrorText` for classes without a Context. `CrashLog.kt` labels (option D) followed
  in task a0f44077, see the entry above. Still German by design (out of scope):
  GL/EGL texts (`GlUtil.kt`, `EglCore.kt`) and the debug-only "Ton-Kontrolle" toast.
  System/Media3 exception messages are shown as delivered by Android. Phone check by the owner pending.
- 2026-11-11 Agent PRs kept returning with "Conflict with main" (11 returns in 24 h) and the record collected
  duplicate/stale entries. Fixed at the root by conflict-safe record rules (`docs/AI_NATION.md`) and union merge for
  `docs/DECISIONS.md` (task 9167d767). Still open: PR #7 needs the owner's merge.
- 2026-11-10 Website loaded Google Fonts (Vazirmatn) – German warning-letter risk. Fixed: font self-hosted under
  `docs/assets/fonts/` (task 6c203aca). 404.html links `style.css` relatively, so on deep missing URLs neither
  the stylesheet nor the font loads (unchanged, pre-existing).

## Log (oldest first – append new entries below this line)
- 2026-11-12 [fixed] Returned merges caused by record conflicts, second round (task 5d8b5cdc): the rule "add a new
  entry at the top of its section" made every two parallel PRs insert at the same line of ROADMAP "Done" /
  KNOWN_ISSUES "Resolved" (PR #16 vs #15). Both logs moved into this append-only file with `merge=union`; misplaced
  lint-baseline item moved back to KNOWN_ISSUES "Open issues"; knowledge entry in `docs/KNOWLEDGE.md`.
- 2026-11-12 [done] Knowledge sync (task 0fe9cac9): `docs/KNOWLEDGE.md` got the hub-generated section "Aus dem
  Wissens-Hub" (403 items, 2 confidential excluded by the hub) via `hub_knowledge_sync`; the hand-written part above
  it is unchanged. The hub is master of that section: do not edit it by hand, re-run the sync instead.
- 2026-11-12 [done] Design audit with the hub design skills (task 9defaf40, read-only): `docs/design/DESIGN-AUDIT-2026-11.md`
  (18 app + 5 website findings, ranked, with rule and `file:line`), 10 website screenshots (1440×900, 390×844) in
  `docs/design/screenshots/`; app audited statically (no Android SDK in the container). Top 5 proposed as owner tasks.
  `docs/design/` excluded from the website in `docs/_config.yml`.
- 2026-11-12 [done] Design audit rework (task 9defaf40, review on PR #22): 26 app screenshots from a GitHub Actions
  emulator (API 35, 390×844 dp, en / de at 130 % font / fa; test scene only) in `docs/design/screenshots/app/`;
  A1 edge-to-edge confirmed, new findings A19 (fa label-value spacing), A20 (no scrim), A21 (rail/watermark).
- 2026-11-12 [done] Play "What's new" draft for 1.1.5 in 7 languages (task 9c582082, PR #21):
  `docs/RELEASE_NOTES_1_1_5.md` (each language under 500 characters, excluded from babacut.io via `docs/_config.yml`).
  Open: owner proofreads FA/AR, then pastes the texts into the Play Console himself. Nothing uploaded.
- 2026-11-12 [done] Design audit rework 2 (task 9defaf40, PR #22): merged `origin/main` into the branch; the only
  conflict was `docs/_config.yml`, both exclude entries kept (`design` and `RELEASE_NOTES_1_1_5.md`). No other change.
- 2026-11-12 [done] Strings guard + 1.1.5 phone checklist (task 6e3ee84a): `StringsConsistencyTest` checks that
  every key of `values/strings.xml` exists in all 6 translations and that no non-German locale contains the German
  1.1.5 error words; no gaps found. Owner checklist `docs/TEST_CHECKLIST_1_1_5.md` (German, excluded from the site).
- 2026-11-12 [fixed] Two localisation lint errors (task 0eecba17): `mic_hint` is `formatted="false"` with a single
  `%` in all 7 `strings.xml` (it is read with `getString(id)` without args, so the old `%%` in tr/es/fr/ar showed
  literally as "%%"); Arabic `plurals/segments` gained `zero`/`two`/`few`/`many` (other now `%d مقطع` for 100+),
  pending the owner's AR proofreading. The 7 `StringFormatInvalid`/`MissingQuantity` entries left
  `app/lint-baseline.xml` (16→9 issues), so CI guards them; `StringsConsistencyTest` checks `mic_hint`.
  versionCode stays 84 / 1.1.5 (not tagged yet).
- 2026-11-13 [done] Knowledge sync (task 228be7ef): generated hub section in `docs/KNOWLEDGE.md` refreshed via `hub_knowledge_sync` (980 items, 5 confidential excluded). Docs only. #area/docs #type/sync
- 2026-11-13 [done] Troubleshooting entries (tasks d55c0473, 6bd892ef, c48381cf, 26751f47): `docs/TROUBLESHOOTING.md` created (excluded from the site) and filled with incidents from hub items 1797, 2255, 2257, 2259, 2261, 2378, 2391 (branch name held by superseded PR #1; CI without tests; first tests via PR #12; "Conflict with main" rounds 1 and 2; German error texts in every language; knowledge sync result too large). Each entry checked against the record and git history; hub drafts corrected where symptom/cause were empty. #area/docs #type/incident
- 2026-11-13 [done] Design audit screenshots (tasks fa0e1afc, a8ef1268): 58 files in `docs/design/screenshots/app/2026-11-13/` and 27 in `.../2026-11-13-r3/` (all main views en/de/fa on API 35, comparisons on API 36/30/small screen, export progress, 200 % font, 48dp measurement); `DESIGN-AUDIT-2026-11.md` has "Screenshot round 2 and device verification" and "Screenshot round 3" with status tables. Capture workflow ran only on scratch branches `agent/fa0e1afc-app-shots`, `agent/a8ef1268-app-shots` (deletable). Only A3 (drag hint) is still open in the audit. Docs/screenshots only, versionCode stays 84. #area/ui #type/audit
- 2026-11-13 [done] Concept for BabaCut 1.1.6 design polish (task 277c2965): `docs/concepts/2026-11-13-design-polish-1-1-6.md` with 11 mockups in `docs/concepts/assets/2026-11-13-design-polish/`; covers hub tasks d3bf1d65 (insets), 6e53b97d (press feedback + 48dp), 5b1362db (long translations, fa/ar spacing A19), 067dc3c3 (cancellable export), 5cf6cd1c (screenshots in CI). Decision `concept.approval` drafted in the concept; the planner sends it. No code change. #area/ui #type/concept
- 2026-11-13 [done] Play production application updated to 1.1.5 (task f16621ce, PR #27): `docs/PLAY_PRODUCTION_APPLICATION.md` targets 1.1.5 / versionCode 84, new German owner runbook (Console paths Z1–Z7, confirmations K1–K8), placeholders now `‹Z1›`/`‹K1: …›`; nothing submitted. #area/release #area/docs
- 2026-11-13 [fixed] Returned merges, round 3 (task dd98d806, PR #34): `docs/_config.yml` excludes all Markdown by the glob `"*.md"` plus `changes`, `concepts`, `design`; `pages-check.yml` checks the built site instead of grepping per-file lines. The per-file list had been edited by 5 of 7 PRs merged in 28 h and caused "Conflict with main" (PR #22 needed two base merges). CLAUDE.md, AI_NATION rule 7 and KNOWLEDGE "Website" updated. #area/merge #area/docs #area/ci
- 2026-11-13 [done] Change fragments of the tasks above folded into the shared record files (task 5eee4bc2); AI_NATION map completed (TROUBLESHOOTING, concepts, changes, release/test files); HANDOVER §5/§9 updated. #area/docs
- 2026-11-13 [done] Plan for 1.1.6 bug fixes A1, A19, A22, A23 (task d392d839): `docs/plans/2026-11-14-bugfixes-1-1-6.md`. Docs only. #area/ui #area/release #type/plan
- 2026-11-13 [done] Plan for A22/A23 refining the PR cut (task e99e35a9): `docs/plans/2026-11-14-a22-a23-bugfix-plan.md`. Docs only. #area/ui #area/release #type/plan
- 2026-11-13 [done] Plan for 1.1.6 design polish PR-4/PR-5 (task 30d90d59): `docs/plans/2026-11-14-1-1-6-design-polish.md`. Docs only. #area/ui #area/release #type/plan
- 2026-11-13 [done] Troubleshooting entries from hub incident drafts (tasks e82cd779, 4665705b, f7ba581a; 2026-11-14 decc9847): 2 + 3 + 3 + 1 entries in `docs/TROUBLESHOOTING.md`, drafts checked against source PRs/record and corrected. #area/docs #type/incident
- 2026-11-14 [done] Knowledge sync (task 98991c94): generated hub section in `docs/KNOWLEDGE.md` refreshed. Docs only. #area/docs #type/sync
- 2026-11-14 [done] Change fragments of the tasks above folded into the shared record files (task bb4b0f4a); AI_NATION map lists `docs/plans/`; HANDOVER §9 updated. #area/docs
- 2026-11-13 [done] CI workflow "App screenshots" (`.github/workflows/screenshots.yml`, `scripts/screenshots/capture.sh`): API 35 emulator, en/fa/ar, two screen sizes, 6 views, checked against uiautomator dumps; no third-party emulator action; PR #31 (task a6b39af0). #area/ci #type/feature
- 2026-11-14 [done] Plan 1.1.7 cancellable export (A5/A16): `docs/plans/2026-11-15-cancellable-export-1-1-7.md`, PR-7a engine / PR-7b UI. Docs only (task b06437d2). #area/export #area/release #type/plan
- 2026-11-14 [done] Plan PR-6 (A20 top scrim) and the 1.1.6 versionCode rule, twice in parallel: `docs/plans/2026-11-15-a20-top-scrim.md` (task d84d45a8, PR #46) and `docs/plans/2026-11-15-a20-top-scrim-pr6.md` (task bff4da85, PR #47); the two plans differ, see DECISIONS 2026-11-14. Docs only. #area/ui #area/release #type/plan
- 2026-11-15 [done] Change fragments of a6b39af0, b06437d2, bb4b0f4a, bff4da85, d84d45a8 folded into the shared record files (task c48b1bba). #area/docs
- 2026-11-18 [done] HANDOVER shortened to the 150-line budget and §9 rewritten as current state/next steps; fragment c48b1bba folded; KNOWLEDGE.md split into generated extract + KNOWLEDGE_PROJECT.md; AI_NATION.md map updated; `v1.1.5` still untagged on 2026-11-18 (task 70e3e60d)
- 2026-12-05 [done] PR #74 merged (merge 986d37b): non-destructive segment trim at start and end, and fix for the overlay audio ticking on the review loop; 1.1.6 / versionCode 85 (owner-chat fragment 2026-12-05-trimloop, folded by task fd7c0085). #area/ui #area/export #type/feature
- 2026-12-05 [done] Store build `release-1.1.6-11` (`BabaCut-1.1.6.aab`) produced via `workflow_dispatch` of
      `release.yml` on `main` (986d37b, 1.1.6 / versionCode 85). The `v1.1.6` tag could not be pushed from the agent
      session (git proxy drops tag refs) and stays to be set on `986d37b` by the owner or the hub
      (fragment 2026-12-05-merge116, folded by task abe4b860). #area/release #type/feature
