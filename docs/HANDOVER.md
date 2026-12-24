# Handover: video-editor

Full handbook (German): [`/HANDOVER.md`](../HANDOVER.md); §9 there holds the same state in German. Project map: [AI_NATION.md](AI_NATION.md).

## Current state

_As of 2026-12-21 (task 38898408; first written 2026-11-22, d04f27db; refreshed 2026-11-28 to 2026-12-17 (e0cd7a5a) and 2026-12-21). Checked on 2026-12-21 against `main` (fa8f3ba; the hub doc commits 7931f75, 66f9285 and fa8f3ba touch only `docs/KNOWLEDGE.md` and the fold): `app/build.gradle.kts` holds versionCode 85 / versionName 1.1.6 (last `app/` change 01d6849, 2026-12-05); `git ls-remote --tags origin` lists `v1.1.4` as the newest `v*` tag and no `v1.1.5` or `v1.1.6`; the newest GitHub release is `release-1.2.0-13` (2026-12-14), built from branch `agent/design-1-2-0` (versionCode 87 / 1.2.0), not from `main`._

- BabaCut: Android editor for 9:16 videos ("edit while recording"). `main` = versionCode 85 / 1.1.6.
- PR #74 (trim of segment start and end, non-destructive; review loop audio fix) is merged (merge 986d37b). Not tagged yet: the `v1.1.6` tag could not be pushed from the agent session (git proxy drops tag refs). Store build `release-1.1.6-11` (`BabaCut-1.1.6.aab`) produced via `workflow_dispatch` of `release.yml` on `main`.
- `v1.1.5` (code 84) was never tagged. The owner's decision d44fe515 (2026-11-14) was to tag it on the checked `main` state; cause of the missing tag is an open question. Code 85 is the first store build after 82.
- 1.1.7 (cancellable export) is planned in [plans/](plans/). Two competing PR-6 plans (full-screen scrim vs XML scrim) still need a choice (see DECISIONS.md).
- The Apple-design concept (mockups, questions 1–4) exists only on branch `concept/apple-design-2026-12`, not on `main`.
- Branch `agent/design-1-2-0` carries the Apple-design pass in code (versionCode 87 / 1.2.0, last commit 9a74190, 2026-12-14); it has no open PR and is not merged into `main`. `release-1.2.0-12` and `release-1.2.0-13` were built from it.
- CI: `ci.yml` runs build, JVM unit tests and lint on every push and PR. UI, recording, export and the caption path are tested by hand only.
- Play: the owner reported in chat on 2026-12-05 that production access was granted. Not verified in the Play Console. Trader status (EU DSA) still needs company data.

## Next steps

1. Owner tests 1.1.6 (85) on the internal track, then tag `v1.1.6` on the checked `main` state (owner decision), then a staged rollout.
2. Owner: company data for the trader status and the imprint; answers to the four Apple-design concept questions.
3. Choose a PR-6 plan, then implement the 1.1.6 remainder and the Apple-design work the owner approves.
4. Owner-side: `MainActivity.kt` split proposal ([MAINACTIVITY_SPLIT.md](MAINACTIVITY_SPLIT.md)), `build-test-lint` as required check.

Open questions (not invented): why `v1.1.5` was never tagged; whether the Play production rollout has started (owner has not confirmed); no separate CONCEPT.md exists, the concept lives in HANDOVER §1 and §4; `release-1.2.0-13` ("BabaCut 1.2.0 (Store-Build 13)", 2026-12-14 18:22) is the newest GitHub release, built by `workflow_dispatch` of `release.yml` on branch `agent/design-1-2-0` (versionCode 87 / 1.2.0); `release-1.2.0-12` (2026-12-05) came from the same branch; neither is on `main`, whose `app/build.gradle.kts` says 1.1.6, and no `v1.2.0` tag exists.

## Log

The log is in monthly files under `docs/handover/` (newest first; not part of the start-up reading).
New entries: a change fragment in docs/changes/ – the hub folds it into the month file.

- [2026-12](handover/2026-12.md)
- [2026-11](handover/2026-11.md)
