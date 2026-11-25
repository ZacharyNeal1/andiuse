# Privacy policy (draft)

> **Must be hosted at a public URL before it can be entered in Play Console.**
> The URL goes in the Data safety form and in the store listing. A Cloudflare
> Worker route on the existing backend is the cheapest option; GitHub Pages
> works too. Replace every `<...>` placeholder first.

**Last updated:** <DATE>

## Who we are

Andiuse is an Android application developed by <LEGAL ENTITY / YOUR NAME>
("we", "us"). Contact: <SUPPORT EMAIL>.

## What Andiuse does

Andiuse is an agent that operates your phone on your behalf. You describe a
task; Andiuse reads the current screen, plans steps, and performs taps, swipes,
scrolling and text entry to carry it out.

To do that it needs the Android Accessibility service and permission to display
over other apps. Both are optional and can be revoked at any time in Android
Settings. Andiuse does nothing until you start a task.

## The pilot account

The current build is a limited pilot. Before the first task you sign in with a
Google account. Google gives the app an ID token, which our backend verifies to
confirm the account email and a stable account identifier. We store the email
and a keyed hash of the Google account identifier, never the raw identifier.
The account receives a one-time **$0.50** usage allowance for the pilot; it is
not a subscription and is never reset or topped up.

We also ask Google Play Integrity whether the install is a genuine, unmodified
build distributed by Google Play on a certified device. The verdict is checked
on our backend and is not stored as screen content. One Google account is bound
to one phone using a keyed hash of Android's app-scoped device ID; the raw ID is
not stored.

## What we process

| Data | When | Why | Leaves your device |
|---|---|---|---|
| Google account email and a keyed account hash | At sign-in | Pilot access, support, one allowance per person | Yes |
| Google ID token and Play Integrity token | At sign-in and hourly session refresh | Verify the account and that the app is a genuine Play install | Yes |
| A device key generated in the Android Keystore | On first use | Prove requests come from the enrolled phone; prevent replay | Yes, as a public key / signature |
| A keyed hash of the app-scoped Android device ID | At enrollment | Keep one Google account per phone | Yes, as a keyed hash |
| The task text you type | Every task | To plan the task | Yes |
| Screen structure — visible text labels, control types, positions, enabled/selected state | While a task runs | To decide what to tap and to verify the result | Yes |
| Screenshots | Only when the screen structure is insufficient to act safely | To interpret the screen | Yes |
| Task history — request, public action and result log, timings, token usage | Every task | Shown in the app's Log and kept for your reference | No, stored on your device only |
| Credit balance and usage totals | Continuously | Enforce the pilot allowance and show what is left | Yes |

We do not collect your name, contacts, calendar, location, health data, or
advertising identifiers. We do not run analytics or advertising SDKs and we do
not sell data.

## Where it goes

- **Our backend**, hosted on Cloudflare, which verifies the account, routes
  planning requests, and keeps the allowance ledger.
- **Google Gemini**, which receives the task text and the screen content needed
  to plan the next actions.
- **Google Play Integrity**, which returns a device and app verdict to our
  backend.

These are used only to carry out the task you started and to operate the pilot.
We do not use your screen content to train models.

## What we do not store

- Screenshots are held in memory during a task and are not written to disk by
  the app.
- UI dumps are temporary and deleted after they are read.
- Password field text and descriptions are redacted before any screen content
  is sent. Andiuse is not a password manager and does not attempt to read
  credentials.
- We do not keep a server-side copy of your screen content after the planning
  request completes.
- Server logs contain fixed error codes, HTTP statuses, sizes, and timings, not
  prompts or model output.

## Retention

- Local task history remains on your device until you clear app storage or
  uninstall the app.
- The backend keeps the account email, keyed account and device hashes, and
  spend totals for the life of the pilot so a used allowance cannot be
  recreated by reinstalling.
- Planning requests are transient. Google's provider retention is governed by
  its API terms. <CONFIRM: state the exact provider retention window, or state
  that no request content is retained.>

## Your controls

- Stop a running task at any time with either volume button, the in-app Stop
  button, or the notification action.
- Turn off the screen access service in Android Settings → Accessibility.
- Revoke the overlay permission in Android Settings → Display over other apps.
- Delete local history by clearing the app's storage.
- Request deletion of the backend account record by emailing <SUPPORT EMAIL>.
  Deleting the record ends pilot access; it does not restore or reset the used
  allowance.

## Security

All traffic between the app and our backend uses HTTPS. The device key is
generated in and never leaves the Android Keystore; only its public half is
sent. Requests are signed and expire quickly. Google credentials and Play
Integrity tokens are verified server-side, and the Google account identifier is
stored only as a keyed hash.

## Children

Andiuse is not directed at children under 18 and we do not knowingly collect
data from them.

## Changes

If this policy changes materially we will update the date above and surface the
change in the app before the next task.

## Contact

<SUPPORT EMAIL>
