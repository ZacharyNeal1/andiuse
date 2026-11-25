# Pilot setup runbook

One-time setup for the 20-person Google Play internal-testing pilot. Do these in
order. Nothing in this document has been run yet.

Package: `com.nealware.andiuse` · Worker: `andiuse-beta` · Allowance: $0.50 per
Google account · Accounts: 21 · Devices: 100

## 0. What you need

- Google Play Console access for the app, with Play App Signing enabled.
- A Google Cloud project you can create service accounts in.
- `wrangler` logged in to the Cloudflare account that owns `andiuse-beta`.
- The upload keystore (`keystore/upload.jks`) and `keystore.properties`.
- At least one physical, Play Protect certified Android phone. Emulators fail
  `MEETS_DEVICE_INTEGRITY`.

## 1. Build the Android OAuth client

Google sign-in needs two OAuth clients in the same Cloud project.

### 1a. Web client

1. Google Cloud Console → **APIs & Services → OAuth consent screen** (now
   **Google Auth Platform**).
2. User type **External**. Fill app name, support email, developer email.
3. Scopes: only `openid`, `email`, `profile`. These are non-sensitive, so
   publishing does not need verification.
4. Set publishing status to **In production** before inviting testers. If you
   leave it in **Testing**, every tester must be added as a test user, and
   sign-in fails for anyone else.
5. **Credentials → Create credentials → OAuth client ID → Web application**.
   Name it `Andiuse pilot server`. No redirect URI is needed.
6. Copy the client ID. This is both `serverClientId` in the app and the `aud`
   the Worker checks. It is not a secret.

### 1b. Android client

Credential Manager also needs an Android OAuth client registered for the app's
package and signing certificate.

1. Play Console → **Test and release → Setup → App integrity → App signing**.
2. Copy the **SHA-1** fingerprint of the app signing key. (The upload key's
   SHA-1 is not the one testers run.)
3. Google Cloud Console → **Credentials → Create credentials → OAuth client ID
   → Android**.
4. Package name `com.nealware.andiuse`; paste the Play app-signing SHA-1.
5. Create. No client ID needs to be copied; Google matches it by package and
   certificate.

If you later change signing keys, update this client or sign-in breaks while
Play Integrity may still pass.

## 2. Enable and link Play Integrity

1. In the Cloud project, **APIs & Services → Library → Play Integrity API →
   Enable**.
2. Note the **project number** (Project info). It is a number, not the project
   ID. This is `playIntegrityProjectNumber` in Gradle and is not secret.
3. Play Console → **Protected with Play** (older layouts: **Test and release →
   Setup → App integrity → Play Integrity API**) → **Get started / Link
   existing project** → choose the same Cloud project → **Link**.
4. In the same Cloud project, **IAM & Admin → Service accounts → Create service
   account**. Name it `andiuse-integrity`. No project-level role is required to
   call Play Integrity; keep it least-privileged.
5. Open the service account → **Keys → Add key → JSON** and download it. This
   file is a secret. Delete it from disk after storing it in Cloudflare.

Play Integrity's first verdicts can lag a few minutes after a fresh install from
the internal-testing track. If the first sign-in fails, wait five minutes and
retry before debugging.

## 3. Get the Play signing certificate

Play Console → **Test and release → Setup → App integrity → App signing key
certificate → SHA-256 fingerprint**.

Paste it exactly as shown (colon-separated hex is fine; the Worker normalizes it
to base64url). Do not use the upload key's SHA-256. A wrong value makes every
enrollment return `integrity_failed`.

## 4. Set Worker secrets

From `app/backend`:

```powershell
wrangler secret put GEMINI_API_KEY
wrangler secret put IP_HASH_KEY
wrangler secret put IDENTITY_HASH_KEY
wrangler secret put ADMIN_TOKEN
wrangler secret put GOOGLE_CLIENT_ID
wrangler secret put PLAY_APP_CERT_SHA256
Get-Content -Raw .\play-integrity-service-account.json |
  wrangler secret put PLAY_INTEGRITY_SERVICE_ACCOUNT
```

Generate the random values rather than choosing them:

```powershell
$bytes = New-Object byte[] 32
[Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
[Convert]::ToBase64String($bytes).Replace('+','-').Replace('/','_').TrimEnd('=')
```

Use a fresh value for `IDENTITY_HASH_KEY` and `IP_HASH_KEY`. Store
`ADMIN_TOKEN` in your password manager; it can be any 16+ character random
string. `GEMINI_API_KEY` is the existing Gemini key. `GOOGLE_CLIENT_ID` is the
Web client ID from step 1a.

Keep `PLAY_INTEGRITY_PACKAGE_NAME=com.nealware.andiuse` and
`GLOBAL_ALLOWANCE_NANODOLLARS=11550000000` as they are in `wrangler.jsonc`
($11.55 = 21 accounts × ($0.50 + $0.05)).

Do **not** deploy until `npm run check`, `npm test`, and `npm run dry-run` pass
and the configuration is complete. The dry run does not change the live Worker.

After deploying:

```powershell
Invoke-RestMethod https://andiuse-beta.customerreplytemplates.workers.dev/health
```

`ready` must be `true`, `provider` `gemini`, `model` `gemini-3.5-flash-lite`.

## 5. Build and upload

Put the two public build values in your user-level Gradle properties
(`%USERPROFILE%\.gradle\gradle.properties`), or pass them with `-P`:

```properties
googleClientId=1234567890-abc.apps.googleusercontent.com
playIntegrityProjectNumber=1234567890
```

```powershell
cd app
./gradlew.bat :app:bundleRelease
```

The build fails if these, `keystore.properties`, or the upload key are missing.
Upload `app/build/outputs/bundle/release/app-release.aab` to **Internal
testing**. Bump `versionCode` for every upload.

## 6. Invite the testers

1. Play Console → **Testing → Internal testing → Testers**. Create an email
   list with the 20 tester Google accounts plus the owner.
2. Roll out the release to internal testing.
3. Send each tester the opt-in link and the steps:
   - Install from Play, not from a file.
   - Open Andiuse, accept the disclosure.
   - Setup → **Sign in with Google**, using the invited account.
   - Enable **Accessibility Service** and **Display over other apps**.
   - Run one short task; report what happened.
4. **Owner only:** the existing debug-signed install cannot enroll because its
   certificate differs from Play's. Uninstall it once, then install from the
   same Play link. This is the single planned uninstall; it clears that
   install's local data.

One Google account per phone. A second account on the same phone is rejected
with `device_bound`; the first account keeps the device.

## 7. Admin operations

All calls need `Authorization: Bearer <ADMIN_TOKEN>`.

```powershell
$base = "https://andiuse-beta.customerreplytemplates.workers.dev"
$h = @{ Authorization = "Bearer $env:ADMIN_TOKEN" }

# Capacity, configuration, every account, device IDs, uncertain requests
Invoke-RestMethod "$base/admin/status" -Headers $h

# Enrollment, rebind, revoke, pause history
Invoke-RestMethod "$base/admin/audit" -Headers $h

# Stop all work immediately
Invoke-RestMethod "$base/admin/pause" -Headers $h -Method Post `
  -ContentType "application/json" -Body '{"paused":true}'

# Move a device to a different account (after a support request)
Invoke-RestMethod "$base/admin/rebind" -Headers $h -Method Post `
  -ContentType "application/json" `
  -Body '{"deviceId":"<uuid from /admin/status>","email":"tester@example.com"}'

# Revoke one phone; the account and its spend are kept
Invoke-RestMethod "$base/admin/devices/<deviceId>" -Headers $h -Method Delete

# Disable one account
Invoke-RestMethod "$base/admin/accounts/<accountId>" -Headers $h -Method Delete

# Convert stale provider holds to refunded failures
Invoke-RestMethod "$base/admin/reconcile" -Headers $h -Method Post `
  -ContentType "application/json" -Body '{"confirm":true}'
```

There is deliberately **no grant, reset, or top-up route**. A used allowance
stays used, including after a rebind, a revoke, a reinstall, or a factory reset.

### Choosing between rebind and revoke

- **Rebind** when the person is legitimate but changed phones or reinstalled
  after a Keystore loss. The device keeps its ID, the account keeps its balance.
- **Revoke** when a phone is lost, stolen, or being abused. The account cannot
  use that device again unless an admin rebinds it.
- **Disable account** for a tester who should stop entirely. Their devices stop
  authenticating; the ledger stays for the global total.

## 8. Failure codes

| Code | Meaning |
|---|---|
| `not_configured` | A required Worker secret is missing. Check `/admin/status → configuration`. |
| `integrity_failed` | Verdict did not meet device/app/license checks. Usually sideloaded, emulator, uncertified phone, or wrong signing certificate. |
| `integrity_unavailable` | Google's decoder or token request failed. Retry; check the service account and linked project. |
| `integrity_required` | Session older than one hour. Reopen the app. |
| `device_bound` | This phone already belongs to another Google account. Rebind deliberately or refuse. |
| `device_limit` / `pilot_full` | Capacity reached. Decide whether to revoke an unused account; the code cannot mint more. |
| `allowance_exhausted` | The $0.50 lifetime credit is gone. No reset exists. |
| `allowance_insufficient` | The next request's conservative hold exceeds what is left. |
| `device_busy` | The same phone already has a request in flight. |
| `server_busy` | 32 concurrent provider calls. Wait and retry. |
| `model_not_allowed` | Old or modified client. Install the current Play build. |

## 9. Before inviting anyone

- [ ] `GET /health` returns `ready: true`.
- [ ] `/admin/status` shows all `configuration` fields true and a
      `globalAllowanceUsd` of 11.55.
- [ ] A physical phone installed from internal testing can sign in, enroll, run
      one task, and show a balance below $0.50.
- [ ] Stop from the app and from the volume button both end the task and refresh
      the balance.
- [ ] A second Google account on the same phone is refused.
- [ ] The debug build is not distributed to testers.
