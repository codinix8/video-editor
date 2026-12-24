# Change fragment 2026-12-13 (evening) – Play organisation account for ZaPro UG, domain verification

## Handover
- Goal (owner, chat 13.12.): the public developer profile must show the company, not a private address.
  Plan: new Play Console **organisation account** for ZaPro UG (haftungsbeschränkt), then transfer BabaCut
  from "Dev Team Z" (`zamannproducts@gmail.com`, developer ID 9190209253211992615).
- Internal test rolled to **86 (1.2.0)** on 13.12. 18:51 (owner uploads the AAB; the agent session cannot
  download GitHub artifacts). Owner lost Pro after installing the GitHub APK (upload signature ≠ Play App
  Signing) → reinstall from the Play Store, "Restore purchases". Rule: only deliver `.aab` via the internal track.
- **za-pro.com verified for Google Workspace** (13.12. 21:30): TXT `google-site-verification=…` added in the
  Hosteurope KIS (AutoDNS). Note: the domain's nameservers are `ns71/ns72.domaincontrol.com` – that is
  Hosteurope's own AutoDNS platform (GoDaddy group), the KIS entries are live. Outlook MX/SPF untouched;
  Workspace step "Gmail aktivieren" deliberately **not** done (would move MX away from Microsoft 365).
- Workspace admin console (`info@za-pro.com`): Play Console, Google Pay, Pay for Business already enabled;
  earlier redirects to admin.google.com were caused by the unverified domain. 2-step verification turned on by
  the owner (required for Play signup).
- **New Play developer account created (13.12. ~22:20):** "ZaPro UG", organisation account,
  **ID 8813412734356128145**, owner `info@za-pro.com`. Developer name "ZaPro" was taken (old closed account
  8905946649699387706, closed 7.4.2024, never used – do not transfer anything there).
  Payment profile: the existing "ZaPro" profile was updated with D-U-N-S **314383270**; Google took name and
  address from D&B → ZaPro UG (haftungsbeschränkt), Siedlerstr. 7, 68623 Lampertheim (replaces the previous
  address, also for Workspace invoices – owner decision). Organisation 1–10 people, website
  https://babacut.io, public e-mail `info@za-pro.com`, Google contact `support@babacut.io` (must differ from
  the account mail and match the website domain), language German. "About me" declares the existing
  Dev Team Z account (e-mail code verified) so the later transfer is not read as circumvention.
  Registration fee 25 $ paid by the owner.
- Post-signup tasks: **trader status** declared (DSA; public: company name/address, info@za-pro.com, phone,
  D-U-N-S – owner ticked the two legal boxes himself); **website verified** (babacut.io registered as a
  Search Console domain property under info@za-pro.com via TXT at Hosteurope, then "Bestätigungsanfrage
  senden" in the console → instantly verified because the same account owns the property).
  **Identity verification submitted by the owner on 15.12. (~14:30), status "in review"** (organisation document +
  personal ID). Still open: Google's approval, then **phone verification** (unlocked afterwards).
- 14.12.: Pro page active state redesigned (PR #77, versionCode 87, release-1.2.0-13); owner to upload the AAB to
  the internal track.
- Not done yet: the app transfer itself (needs the new account's verification finished and the 25 $
  transaction ID), merchant/payment profile check for subscriptions in the new account, imprint on babacut.io.

- 17.12.: owner reports the new account is fully verified. Browser-agent runbook for the end-to-end transfer:
  `docs/BROWSER_AGENT_APP_TRANSFER.md` (German, owner fills in the 25 $ transaction ID).

- 24.12.: transfer accepted by ZaPro UG, status "Pending" in Dev Team Z, app not visible in the target yet. The
  target's bank account is still unverified. PR #77 merged (76a4d9a). No uploads until the transfer is complete.

## Roadmap
- [x] Owner: identity verification submitted (15.12.), account verified (17.12.).
- [ ] Transfer BabaCut (app ID 4974426727774548327) from Dev Team Z → ZaPro UG: Setup → App transfer,
      needs new account ID + 25 $ transaction ID; subscription `babacut_pro` moves with the app.
- [ ] After the transfer: check payments profile/merchant settings in the new account (subscription payouts),
      update store contact/imprint, website imprint with company data.
- [ ] After the transfer: set up the internal test again in ZaPro UG and invite testers, upload 91 (1.3.2),
      device test, staged rollout 20 % → 100 %.

## Decisions
- 2026-12-13 (owner, chat): move BabaCut to a company account instead of changing the private account; address
  Siedlerstr. 7 may be public. Use the existing Google payment profile "ZaPro" and update it with the D-U-N-S
  (affects Workspace billing too) rather than creating a second profile.
- 2026-12-13 (owner, chat): the Google verification TXT for za-pro.com goes into the Hosteurope KIS
  ("Du kannst den TXT-Eintrag auch bei Host Europe anlegen") – confirmed correct, see Knowledge.
- 2026-12-13 (agent): website for the Play organisation = https://babacut.io (we control its DNS and can
  verify it; za-pro.com has no site). Contact e-mail `support@babacut.io`.
- 2026-12-13 (agent): legal declarations (trader status self-certification, terms of service, payment) are
  left to the owner; the session prepares the forms and stops before them.

## Knowledge
- Hosteurope AutoDNS zones are served by `nsXX.domaincontrol.com` (GoDaddy group); the KIS DNS editor is the
  live zone even though the nameservers look like GoDaddy's. Changes propagate within ~1 minute.
- KIS: adding a second record for the same host asks "zusätzlich schreiben?" → "ja" keeps the existing records.
- The sandbox blocks raw DNS (UDP 53 → fake NXDOMAIN even for google.com) and `dns.google` via WebFetch
  (allowlist). Working alternative: open `https://dns.google/resolve?name=<host>&type=TXT` in the browser.
- Play organisation signup: 2-step verification mandatory; developer name must be globally unique; a payment
  profile with D-U-N-S is mandatory and Google overwrites the profile's legal name/address from D&B;
  the "Google contact e-mail" must differ from the login mail and match the organisation website's domain;
  each e-mail is verified by a 6-digit code. Website verification = Search Console ownership of the site
  under the same Google account.
- Play App Signing: an APK from the GitHub release workflow is signed with the upload key, so installing it
  over the Store build breaks purchases/Pro; always test Store builds through the internal track.

- App transfer: users, ratings, statistics and subscriptions move; test groups, promotions and bulk/payout reports do
  not; orders from before stay in the old account (Play Console Help 6230247). The target account must accept first.
- This repository is public: no private addresses, private mail accounts or phone numbers in the record.

## Known issues
- Bank account in the ZaPro UG payments profile is unverified (24.12.); needed for subscription payouts.
- The old closed account "ZaPro" (8905946649699387706) still exists under a private Google account of the owner; avoid
  logging the browser into it – it confused the Play Console account picker once.
- babacut.io imprint page still has placeholders; must carry ZaPro UG (haftungsbeschränkt), Siedlerstr. 7,
  68623 Lampertheim before the public launch.
