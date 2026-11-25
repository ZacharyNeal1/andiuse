# Google Play release checklist

Status as of 2026-10-27. This is the working list for shipping the 20-person
internal-testing pilot. It is not a roadmap: items are either done, blocked on
a decision, or a concrete Play Console form still to fill in.

The account/Integrity procedure is in [PLAY_SETUP.md](PLAY_SETUP.md).

## Decisions

| # | Decision | State |
|---|---|---|
| 1 | Package name | Fixed at `com.nealware.andiuse`. Permanent at first upload; also the package Play Integrity checks and the account ledger sees. |
| 2 | AccessibilityService | Play prohibits "any use of the Accessibility API that enables an app to autonomously initiate, plan, and execute actions or decisions". The agent loop is that. Internal testing is not a policy exemption; Google can act on violations found later. |

Everything else is done or is a form to type into Play Console.

## Pilot scope

- 20 internal testers plus the owner. One Google account per person, one phone
  per account by default.
- **$0.50 lifetime** per Google account, shared across that account's devices.
  No resets, grants, or top-ups. The server enforces a $0.05 failure buffer and
  an $11.55 global ceiling.
- Google Sign-In and Play Integrity are mandatory at enrollment and at every
  session refresh. `MEETS_DEVICE_INTEGRITY` means emulators cannot enroll; each
  tester needs a physical, Play Protect certified phone.
- The owner's current debug-signed install cannot enroll (its certificate is not
  the Play signing certificate). It gets a **one-time uninstall/reinstall** to
  the Play-signed build, which discards local app data for that install only.

## Done in the repo

- [x] **Target API 36.** `compileSdk`/`targetSdk` 36, AGP 8.9.1, Gradle 8.11.1.
- [x] **Unused dangerous permissions removed.** `READ_CONTACTS`,
      `WRITE_CONTACTS` and `QUERY_ALL_PACKAGES` are gone. The narrow `<queries>`
      block (launcher intents, `smsto`) stays.
- [x] **Upload key.** `keystore/upload.jks` and the gitignored
      `keystore.properties`. **Back both up before uploading.**
- [x] **Release build type.** R8, resource shrinking, upload-key signing.
      `bundleRelease` fails if `keystore.properties`, `googleClientId`, or
      `playIntegrityProjectNumber` is missing.
- [x] **Real adaptive app icon.** Amber four-point mark on `#101010`.
      Listing asset at `store/icon-512.png`.
- [x] **Version 0.6.0 (code 24)** with Google sign-in, Play Integrity sessions,
      the account card, the $0.50 balance, and Stop notifying the worker.
- [x] Backend account ledger and admin API; 36 backend tests and Android
      unit/lint/debug-assemble checks pass.

## Before the first upload

1. Complete [PLAY_SETUP.md](PLAY_SETUP.md): OAuth clients, Play Integrity API,
   service account, Play Console cloud-project link, app-signing SHA-256,
   Worker secrets, Gradle properties.
2. Build the bundle with the real values:

   ```powershell
   ./gradlew.bat :app:bundleRelease `
     "-PgoogleClientId=<web-client-id>" `
     "-PplayIntegrityProjectNumber=<cloud-project-number>"
   ```

3. Verify the certificate Play shows under **Test and release → Setup → App
   signing** matches `PLAY_APP_CERT_SHA256`. A mismatch makes every enrollment
   fail with `integrity_failed`.
4. Confirm `/health` reports `ready: true` and the expected model.
5. Install the signed build on one physical phone and complete one real task
   before inviting testers.

## Play Console: account

- [ ] Developer identity verification complete. Publishing is blocked until it
      is, and the $25 fee does not cover it.
- [ ] No payments profile needed — the app is free.

**Account type is personal**, so the production gate below applies. Internal
testing does not require it.

## Play Console: create the app

- App name: `Andiuse`. Default language, app, free.
- Accept the developer program policies and US export declarations.
- Keep Play App Signing on. Upload with `keystore/upload.jks`; Google holds the
  real signing key, and its SHA-256 is the one Play Integrity checks.

## Play Console: app content forms

| Form | Answer |
|---|---|
| Privacy policy | Required. Public URL. Draft in `store/privacy-policy.md`; add the Google account and pilot-credit language. |
| Ads | No ads. |
| Content rating | IARC questionnaire. Utility/productivity, not a game. No user-generated content shown to other users. |
| Target audience | **18+ only.** No child age band. |
| News / government / financial / health | No. |
| Data safety | Must be filled honestly — screen content and a Google account identifier leave the device. See below. |
| App access | **Restricted.** Nothing works until the user signs in with Google, enables accessibility, and grants overlay. Reviewers need step-by-step instructions and a test account with credit. |
| Foreground service (`specialUse`) | Justification: user-started task with a persistent Stop notification and physical volume-button cancellation. |
| AccessibilityService | Declaration required (targetSdk ≥ 31). This is the blocked one. |
| AI-generated content | Review whether the task summary counts as generated content. If reviewers disagree, an in-app report path may be needed. |

## Data safety (draft — confirm against the final backend)

| Data type | Collected | Shared | Purpose | Notes |
|---|---|---|---|---|
| App activity → other user actions | Yes | Yes | App functionality | Task request and public action log. |
| App activity → other in-app content | Yes | Yes | App functionality | UI text read from the screen, including other apps. |
| Photos → photos | Yes | Yes | App functionality | Screenshots only as fallback; not persisted. |
| Personal info → email address | Yes | Yes | App functionality, account management | Google account email for support and the one-account ledger. |
| Device or other IDs | Yes | Yes | App functionality, fraud prevention | Keystore public key, keyed Android ID hash, Play Integrity verdicts. Raw Android ID is not stored. |
| Messages, contacts, location, health, financial info | **No** | No | — | Not collected directly, but screen content can contain any of it in transit. |

Also declare: encrypted in transit (HTTPS); deletion available on request. The
backend keeps a keyed account record so a used allowance cannot be recreated;
local history is removed by clearing app storage.

## Testing tracks

1. **Internal testing** — up to 100 testers, no standard review queue. Use it
   for the 20-person pilot. Not a policy exemption.
2. **Closed testing** — reviewed. The accessibility issue becomes fatal here.
3. **Open testing** — optional. Same review.
4. **Production** — gated for personal accounts.

### Personal-account production gate

Personal accounts created after 2023-11-13 must run a closed test with **at
least 12 testers opted in continuously for 14 days** before applying for
production access. The clock starts when the 12th tester opts in; internal
testing does not count; each app needs its own cycle. Keep a log of tester
feedback from day one.

## Rollout procedure

1. Upload the AAB to **Internal testing**. Bump `versionCode` for every upload.
2. Add the 20 tester Google accounts to the email list.
3. Send each tester the opt-in link and these steps:
   - Install from the Play link.
   - Sign in with the Google account that was invited.
   - Enable Accessibility and Display over other apps.
   - Run one short task and report anything that fails.
4. Owner: uninstall the debug build once, then install from the same Play link.
   This is the only planned uninstall.
5. Watch `GET /admin/status` for enrollments, balance use, and uncertain
   requests. `GET /admin/audit` shows enrollments, rebinds, and revocations.

## Blockers and drift

- **Accessibility policy.** Unresolved by decision. Nothing makes a closed or
  open track pass review while the app plans and executes with the Accessibility
  API.
- **Feature graphic** (1024×500) not produced yet.
- **Screenshots** not captured yet — need a final UI and at least 2 phone shots.
- **No phone run of 0.6.0 yet.** All current validation is unit/lint/build only.
