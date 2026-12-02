# AGENTS.md — read this first (for any new Claude session or sub-agent)

## What this repo is
**Bondhu (বন্ধু)**: a free, standalone Android "best friend + agentic assistant" for ordinary, non-technical Indians
(farmers, Rapido drivers, shop owners). Local-model-first, Indian languages (Bengali first, then Hindi), casual friend
personality. Optional cloud "boost" later. Separate future product: **BYNQ Phone** (Android client of the BYNQ Harness),
which will share code with Bondhu. Since v0.3.0 (package `in.bynq.bondhu`) this repo is the **BonDhu companion app** for the owner's private
Yantra server (chat/voice, Policy HOLD approvals, ops monitor, opt-in UPI sync); the old **Bondhu Bench** lives in the Diagnostics tab.
The standalone local-model "best friend" app described below is still NOT built.

Read in this order: `docs/ARCHITECTURE.md` (target design + honest status), `docs/DECISIONS.md` (what is decided / open),
`docs/ROADMAP.md`. Older Gemini-built docs and code live in Google Drive ("Our Apps (Products)/BonDhu"); they were never
compiled, so treat them as ideas, not truth.

## Who you work for
The project owner (a beginner in coding/ML) writes casual Bengali. Private working notes about the owner are kept outside this public repo.
- Reply in Bengali (simple words, English technical terms are fine). Be direct and honest, no fluff.
- Say clearly what is done, what is NOT done, and what is unverified. Never say something works unless it was run.
- He likes collaborative iteration. Plan as the "brain", delegate execution to cheaper/smaller subagents.
- Prefer free tiers; ask before anything that costs money.

## Hard rules
1. **Privacy**: never store/send message text, contacts, audio, or numbers in logs. Failure logs = events only
   (code, short technical message, phone model, Android SDK). Reporting needs user opt-in. Sensitive topics
   (emotional, money, health) are local-only unless the user opts in; identifiers are masked before any cloud call.
2. **No secrets in the repo or APK.** API keys live only on a server. Signing keystore lives in GitHub Secrets
   with a backup the user keeps in his Drive.
3. **Self-improvement limits**: the system may only update prompts, templates and config that we sign and ship.
   It must never modify its own code or grant itself permissions.
4. **Safety**: no pretending to be a doctor/lawyer; crisis signals hand off to helplines (verify numbers before shipping,
   e.g. 112, Tele-MANAS 14416). The agent never uses bank accounts/PINs; wallet money only.
5. **18+ only in version 1.0.** A separate parent-linked "Bondhu Junior" comes later (India DPDP Act needs verifiable
   parental consent; verify before building).
6. Do not claim legal/ToS facts as settled (Google API resale terms, GST, DPDP rules, virtual-number KYC): mark as "verify".

## How to build and verify
- The Claude workspace has no Android SDK preinstalled, but one can be installed (dl.google.com is reachable) to run
  `./gradlew testDebugUnitTest assembleDebug` locally. CI: `.github/workflows/build-apk.yml`. The Actions API is blocked
  through the session proxy; read CI status with `gh api repos/anishghosh-art/bondhu-app/commits/<sha>/check-runs` and
  annotations with `.../check-runs/<id>/annotations`.
  Licence: AGPL-3.0 (see `LICENSE`). GraphQL-based `gh` commands are blocked here.
- Artifact storage quota is full, so CI publishes the signed APK to the GitHub Release `bondhu-latest` (main only, permanent key only).
- PUBLIC REPO: never put server URLs, domains, e-mails or tokens in code/tests/docs. `scripts/secret-scan.sh` enforces it.
- Kotlin root package is `` `in`.bynq.bondhu `` (`in` is a Kotlin keyword, so backticks); bench code stays in `.bench`.
- Commits end with the attribution lines the session asks for. Push only when the user has asked for it.

## Current status (2026-12-02)
- v0.4.0 (Phase 4E): remoteOnly/withLocalAi flavors (CI publishes remoteOnly, R8-shrunk, ~3.4 MB), drawer + shared session history, tool_log pill, Stop button, voice-note STT, Social Vault approvals + Quiet Digest, opt-in WhatsApp Assist. Not yet field-tested on a phone.
- v0.3.1: tap-to-start/stop dictation (no cutoff), Bengali TTS pronunciation map, per-agent voices + Settings override, mic/TTS stop on background.
- v0.3.0 (Phase 4D): Yantra settings + dual-road failover, voice/chat hub, ops + HOLD approvals, UPI sync, signed release.
  120 JVM unit tests (v0.4.0). Field test on the owner's phone still pending (see `docs/ARCHITECTURE.md` status table).
- Permanent signing key created 2026-12-02 (cert SHA-256 in README). Backup is in the owner's Drive, never in git.
- Not built: the standalone local-model Bondhu app (see `docs/ARCHITECTURE.md`).

## Open verification items (do these before relying on them)
See `docs/DECISIONS.md` section "Unverified / to research".
