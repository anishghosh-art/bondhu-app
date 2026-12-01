# BonDhu (বন্ধু) — v0.3.0

Android companion for the owner's private **Yantra** agent server: voice/text chat with the agents, Policy HOLD approvals, a live ops monitor, and an opt-in UPI ledger sync. The earlier **Bondhu Bench** tools (phone test, on-device model bench) are kept under the **Diagnostics** tab.

License: AGPL-3.0, see the LICENSE file. Package: `in.bynq.bondhu`.

> **Public repo rule:** no server URLs, domains, e-mails, tokens or keys are in this code. Every address and credential is typed by the user in **Settings** and stored only on the phone in EncryptedSharedPreferences. `scripts/secret-scan.sh` runs in CI and fails the build if anything personal slips in.

## Tabs

### Chat
Agent chips **Sutra** (`default`), **Bondhu**, **Kriti**, **Bodhi**, each with its own saved session (**New Chat** resets it). Type, or tap 🎤 (Android speech recognizer, `bn-IN` / `en-IN` / `hi-IN`). Replies stream from `POST /api/v1/chat/stream` (status → message → done) and are read aloud with Android Text-to-Speech in the chosen language (**Stop** / **Replay**). Chat text stays in memory only.

### Ops
Live strip from `/api/v1/ops/stream` (RAM, CPU, VRAM, Premiere, queue, pending holds) while the tab is open. Pending Policy HOLD cards with **Approve** / **Reject**. After Approve, the one-time token is shown once in a screenshot-blocked dialog with a single sensitive copy; it is never logged or saved and is dropped when the dialog closes.

### UPI
Ledger card from `/api/v1/upi/summary` (today and month in/out, recent events), number of events still waiting on the phone, **Sync now**.

### Settings (Yantra Settings)
- **Primary URL** (private Tailscale HTTPS), **Backup URL** (Cloudflare tunnel HTTPS), **YANTRA_UI_TOKEN**, **CF-Access-Client-Id/Secret** (sent only to the Backup URL). https only.
- **Test Connection** checks both roads (`/health` + authenticated `/api/v1/holds`) and shows *Tailscale OK*, *Cloudflare OK*, *Auth Error* or *Unreachable*.
- **UPI Sync** switch (OFF by default) and the **Android 13+ sideload setup** card (App info → ⋮ → *Allow restricted settings*, then Notification access).

### Update
Checks the GitHub Release `bondhu-latest`, downloads the APK, verifies its SHA-256 against `latest.json`, shows progress, and hands it to Android's installer (Android always asks to confirm).

### Diagnostics
The old Bondhu Bench: **Phone test** and **Models** (download + LiteRT-LM bench), unchanged.

## How the connection works
- Every request tries the **Primary** first (2.5 s connect timeout). On a network error, timeout or HTTP 5xx it retries once on the **Backup**, then keeps using the Backup for **60 s** before trying the Primary again.
- Cloudflare Access headers are attached **only** to Backup requests. A 401/403 is reported, not failed over. Redirects are never followed, so tokens cannot be forwarded to another host.
- The badge in the top bar shows the road in use: **Tailscale**, **Cloudflare** or **Offline**.

## UPI Sync (opt-in)
When ON, a NotificationListenerService reads only GPay, PhonePe, Paytm, BHIM, bank apps and bank SMS (through the SMS app), extracts direction, amount, payer/merchant, app, UTR and `event_ts` (ISO-8601 IST from the notification time), and queues the event in a local SQLite outbox. WorkManager sends the queue to `POST /api/v1/webhooks/upi` with exponential backoff; 201 (recorded) and 200 (duplicate) both count as synced. Payment requests, promotions, failed payments, OTPs and reminders are ignored. The listener component is disabled in the manifest until the switch is turned on, and Android additionally requires Notification access to be granted by hand.

## First install (sideload)
1. Uninstall the old **Bondhu Bench** (package `in.bynq.bondhu.bench`) once — it has a different package and key.
2. Download `bondhu.apk` from the release `bondhu-latest` and install it.
3. Open **Settings**, enter the URLs and tokens, tap **Test Connection**.

## Privacy
- Internet is used for: your own Yantra server, model downloads (Diagnostics), and update checks on GitHub.
- Microphone only while you hold the mic (runtime permission). Audio is handled by Android's recognizer; BonDhu stores none.
- Settings are encrypted (Android Keystore). Backups and device-transfer are disabled for all app data.
- Failure log = events only (code, short technical message, phone model, Android version). Never messages, amounts, tokens or audio.

## Build (developer)
JDK 17 + Android SDK 35:
```
./gradlew testDebugUnitTest assembleDebug
bash scripts/secret-scan.sh
```
`.github/workflows/build-apk.yml` runs the secret scan, unit tests and debug build on every push. On `main`, when the permanent key is present, it builds the signed **release** APK, checks that its certificate matches the expected fingerprint, and publishes `bondhu.apk` + `latest.json` to the release `bondhu-latest`. The version code is the CI run number.

### Signing
Every build that is published is signed with one permanent key (RSA-4096, PKCS12), kept only in GitHub Secrets with a private backup outside this repo:
`BONDHU_KEYSTORE_B64`, `BONDHU_KEYSTORE_PASSWORD`, `BONDHU_KEY_ALIAS`, `BONDHU_KEY_PASSWORD`.
Public certificate SHA-256: `30:7C:EC:58:D0:FC:37:07:D0:3F:E7:E6:4A:84:47:8F:30:FC:E7:E2:A3:78:FA:4E:D0:5A:E8:B4:E9:A4:11:EF`.
Without the secrets, CI still builds and tests (debug key) but never publishes. Never commit a keystore.

## Code map (`app/src/main/java/in/bynq/bondhu/`)
- `BondhuApp.kt`, `MainActivity.kt` — app singletons, top bar with transport badge, tabs.
- `yantra/` — `YantraConfig(Store)` (encrypted settings), `YantraApiClient` (failover engine, SSE), `SseParser`, `YantraModels`, Settings screen.
- `chat/` — `VoiceChatViewModel` (stream, STT, TTS, sessions) and screen.
- `ops/` — live ops + Policy HOLD approvals.
- `upi/` — `UpiParser`, `UpiOutbox` (flush logic), `SqliteUpiOutbox`, `UpiSyncWorker`, `UpiNotificationListener`, ledger screen.
- `update/` — `Updater` (+ pure `UpdateLogic`), `UpdateViewModel`, `InstallResultReceiver`, screen.
- `bench/` — Diagnostics (former Bondhu Bench) and shared helpers (`FailureLog`, `HttpDownload`, `NetworkUtil`).
- Tests: `app/src/test/` — `YantraApiClientTest` (MockWebServer), `SseParserTest`, `UpiParserAndQueueTest`, `UpdaterTest`.
