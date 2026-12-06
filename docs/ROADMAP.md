# Roadmap – BabaCut

Build history: README "Stand" table. Source of the items below: HANDOVER.md §5–7 (2026-11-03) and onboarding.

## Done
Finished items: [`docs/DONE.md`](DONE.md) (append-only log; do not add "Done" items here).

## Now
- [ ] PR #74 is merged on `main` (986d37b, versionCode 85 / 1.1.6): trim and loop-audio fix; store build
      `release-1.1.6-11` (`BabaCut-1.1.6.aab`) produced via `workflow_dispatch` of `release.yml`. Next: owner test on
      the internal track, then tag `v1.1.6` on the checked `main` state (owner decision; the tag could not be pushed
      from the agent session – the git proxy drops tag refs), then a staged production rollout. `v1.1.5` was never
      tagged; the 1.1.5 items below are superseded by this item.
- [ ] Owner: company data for the trader status (EU DSA) and the imprint; answers to the four open questions of the Apple design concept (branch `concept/apple-design-2026-12`; not on `main`).
- [ ] Re-apply for Play production access from ~2026-11-09. Draft updated to 1.1.5 / versionCode 84 (2026-11-13,
      task f16621ce): `docs/PLAY_PRODUCTION_APPLICATION.md` with a German owner runbook (Console paths for Z1–Z7,
      confirmations K1–K8, answers already known from the record). Owner reads the values only after 1.1.5 is in
      the closed test "Closed Beta" (owner choice 2a5ce05a); nothing submitted.
- [ ] Ship 1.1.5 to closed testers (owner scope "A + B + D", 2026-11-11): A = localised error texts (task 6f0c1893,
      merged), B = release notes (Play "What's new" draft in 7 languages: `docs/RELEASE_NOTES_1_1_5.md`,
      task 9c582082, PR #21; FA/AR wait for the owner's proofreading; nothing uploaded), D = localised crash report labels (task a0f44077, merged via PR #18 / 2babaec;
      PR #17 superseded). Owner tags `v1.1.5`, internal test on
      his phone (checklist: `docs/TEST_CHECKLIST_1_1_5.md`, task 6e3ee84a), then the closed test "Closed Beta" with the release notes from `docs/CLOSED_TEST_1_1_4_PLAN.md` (B).
      Which versions reached the closed track is unverified (owner: Play Console).
- [ ] Owner decision `concept.approval` on the 1.1.6 design polish ([concept 2026-11-13](concepts/2026-11-13-design-polish-1-1-6.md), task 277c2965; planner sends the decision). Proposal: improvement 5 (screenshots in CI) right away without a version bump; 1.1.6 / versionCode 85 = insets + press feedback + long texts/fa spacing; 1.1.7 / versionCode 86 = cancellable export. Bug parts A1 and A19/A3 may start without approval (owner rule: visible bugs are fixed directly). 1.1.5 (84) stays untouched.
- [ ] Imprint data from the owner → finish website imprint/privacy (legal).
- [ ] 1.1.6 implementation plans exist (docs only, app freeze until the owner tags `v1.1.5`; `git ls-remote --tags` on 2026-11-13: no `v1.1.5`): [bug fixes](plans/2026-11-14-bugfixes-1-1-6.md), [A22/A23](plans/2026-11-14-a22-a23-bugfix-plan.md), [design polish PR-4/PR-5](plans/2026-11-14-1-1-6-design-polish.md). Order: PR-1 (A1 + version 85) and PR-2 (A19) after the tag; PR-3 (A22/A23) after PR-1; PR-4 (press feedback + 48 dp) after PR-2 and PR-3; PR-5 (long translations) after PR-4. Cancellable export (A5/A16) stays 1.1.7 / versionCode 86 and starts after PR-5 and the 1.1.6 store build. Open: top scrim (A20 rest) has no PR; versionCode 85 vs "+1 per build" (see DECISIONS 2026-11-13).

## Next
- [ ] Owner: make `build-test-lint` a required status check for `main` (GitHub settings, see `CONTRIBUTING.md`).
- [ ] More unit tests for pure logic: `Caption`/session JSON round-trip (needs a real `org.json` test dependency,
      the android.jar stub throws), Whisper hallucination filter (extract from `WhisperEngine` first, its companion
      loads the native library).
- [ ] Skip the public APK release for docs-only pushes to `main` (`paths-ignore`): open PR #7, protected path
      (`build.yml`), waits for the owner's merge.
- [x] 2026-11-11 Delete the legacy `.github/workflows/pr.yml` (duplicate of `ci.yml`; task cea0d561, owner merge).
- [ ] Email: DKIM for babacut.io; babacut.net redirect.
- [ ] Owner proofreads FA/AR texts; check screenshots per language for clipped buttons.
- [ ] Clarify caption drift on very long videos.
- [ ] Design audit 2026-11 follow-ups (task 9defaf40, `docs/design/DESIGN-AUDIT-2026-11.md`): top 5 proposed as
      tasks (hub ids `d3bf1d65`, `6e53b97d`, `5b1362db`, `067dc3c3`, `5cf6cd1c`), waiting for the owner's release (concept with mockups 2026-11-13, see "Now"; screenshots of all main views incl. export progress done by tasks fa0e1afc, a8ef1268; only A3 drag hint still open in the audit) – edge-to-edge insets, pressed feedback + 48dp targets, long-translation
      overflow (incl. fa/ar label-value spacing, A19), cancellable export, app screenshots in CI. Website findings W1–W5 fit the website relaunch.

## Later
- [ ] Website relaunch ("live instead of post-editing"), comparison page, blog, glossary, press page,
      structured data / llms.txt.
- [ ] Whistle (Cactus) as fast free recognition (no FA/TR/AR).
- [ ] On-device person segmentation (MediaPipe) with temporal smoothing.
- [ ] iOS port (estimated 60–70 % of the original effort).
- [ ] Split `MainActivity.kt` (3326 lines) per `docs/MAINACTIVITY_SPLIT.md`: steps 1–5 (dead code, pure caption/gain
      math + tests, `ProjectState`, `SessionStore`, drafts) (prerequisite met 2026-11-11: CI and unit tests on `main`); steps 6–12 later.
- [ ] 1.1.6 implementation plans (all start only after the owner's `v1.1.5` tag; checked 2026-11-14: no tag): order PR-1 → (PR-2) → PR-3 → PR-4 → PR-5 → **PR-6** (A20 top scrim; two competing plans, [full-bleed](plans/2026-11-15-a20-top-scrim.md) vs [XML scrim](plans/2026-11-15-a20-top-scrim-pr6.md), pick one first). versionCode 85 = first 1.1.6 store build (set by PR-1); later PRs do not bump. #area/release #area/ui
- [ ] 1.1.7 = [cancellable export](plans/2026-11-15-cancellable-export-1-1-7.md): PR-7a (engine) → PR-7b (UI), strictly after PR-6 and the `v1.1.6` store build; versionCode = next free code after the last 1.1.6 upload. Follow-up candidate: cancel for the insert-time conversion dialog (`Downscaler`). #area/export #area/release
- [ ] App-screenshot CI (`screenshots.yml`, PR #31): candidate follow-ups are more API levels, overlays/mosaic/recording state, newer action majors together with `ci.yml`. #area/ci
