# SMS Vault — Deep-Dive Test Report

Version tested: 1.0.1 (versionCode 2), package `com.haz.smsvault`
Date: 23 December 2026

## Summary

| Area | Result |
|---|---|
| Automated unit + negative tests (JVM) | **36 passed, 0 failed** |
| Gmail API client vs local mock server | Pass (success, retry, 401/403, malformed, offline) |
| Encryption (incl. streaming + fuzz) | Pass |
| Backup JSON format (incl. fuzz) | Pass |
| MIME construction + independent Python email parser | Pass, no defects |
| Android lint | No real errors (see notes) |
| Static security scan | Clean |
| APK verification (signature, zipalign, manifest) | Pass |
| Accessibility audit (contrast, targets, TalkBack semantics) | Pass after fixes |
| Performance benchmark (50,000 SMS) | Pass; streaming added for file mode/export |
| Emulator UI test | See "Emulator" section |
| Real-device + live Gmail test | **Not yet done — needs the owner's phone + Google Cloud setup** |

## Bugs found by testing and fixed

1. Long unicode subjects produced a single RFC 2047 encoded-word of 584 chars
   (limit 75) — subjects could be truncated/mangled by strict parsers.
   Fixed by chunking encoded-words.
2. MIME base64 bodies used bare LF line endings instead of CRLF.
   Fixed.
3. Success-green status text failed WCAG AA contrast on white (3.39:1).
   Darkened to 5.69:1 (light) / 8.69:1 (dark).
4. Status refresh could run on a background thread after a Gmail error
   (potential `CalledFromWrongThreadException`). Fixed to post to UI thread.
5. Rotation during backup would recreate the activity and lose progress/cancel.
   Fixed with `configChanges` handling.
6. Nested Gmail labels (`Backup/SMS`) might fail if the parent didn't exist.
   Parent labels are now created first.
7. Reserved label names (`INBOX`, `TRASH`, …) and malformed names are now
   rejected in-app with a clear message instead of a raw API error.
8. Network failures produced cryptic errors. Now a friendly message explains
   how to resume.
9. Passphrase stayed in the text field after a successful backup/export.
   Now cleared on success.
10. Disconnect / Connect could be tapped mid-backup. Now guarded.
11. `MmsReceiver` didn't verify the protected broadcast action (lint).
    Fixed. Monochrome launcher icon added (lint).

## Automated tests (36)

Run: `tests/run-tests.sh` (JDK 17; sources in `tests/src/`).

Positive: crypto round-trips (unicode, empty, 1 MB, streaming, cross-format),
random salt/IV, backup JSON round-trip, MIME structure/attachment integrity,
SHA-256 known vector, planner chunking/grouping/checkpoint boundaries, label
validation, Gmail list/create/insert against a mock server, dedup keys.

Negative: wrong passphrase, tampered ciphertext (GCM), truncated/garbage
files, malformed/wrong-format backup JSON, missing fields, header injection
via crafted SMS address (`Bcc:` injection neutralised by base64 subject),
over-long encoded-words, bare-LF MIME, reserved/invalid labels, Gmail
429-retry, 401 fail-fast, 403 explanation, malformed API JSON, offline error.

Fuzz: 50 random crypto round-trips with bit-flip rejection; 500 random
messages (control chars, emoji, quotes, newlines) JSON round-trip.

Known format limit: lone UTF-16 surrogates in a message body cannot be
represented in JSON and would be replaced. Real SMS bodies do not contain
these.

## Gmail mock-server tests

A local HTTP mock stands in for `gmail.googleapis.com` and verifies request
paths, `Authorization: Bearer` header, `labelIds` payload, base64url `raw`
decoding, nested-label creation order, and error handling. This does **not**
replace a live test against Google with a real OAuth client.

## Static analysis & security scan

- No API keys, client secrets, private keys, analytics/ads SDKs in source.
- OAuth token is never persisted (grep-verified); passphrase never stored.
- Network endpoints in code: Gmail API + Google account permissions page only.
- Exported components: launcher activity; SMS/MMS receivers and headless-send
  service protected by system permissions; Google sign-in activities not
  exported; revocation service permission-protected.
- No `Runtime.exec`, dynamic code loading, WebView, world-readable files,
  cleartext traffic, or `allowBackup=true`.
- Binary manifest: `allowBackup=false`, `fullBackupContent=false`,
  `usesCleartextTraffic=false`, not debuggable.
- APK: v2+v3 signatures verify, zipalign verified, no secrets in dex,
  5,171 defined methods after R8 shrink (was 37,286), APK 2.4 MB → 541 KB.

Android lint (standalone, without Gradle/library classpath): the only errors
were false-positive `MissingClass` for Google Play services classes (verified
present in the dependency jars and in the final dex) and `SetTextI18n`
warnings — UI strings are English-only in v1; localisation is future work.

## Accessibility audit

- Contrast (WCAG): body 17.7:1 light / 15.2:1 dark; muted 6.0:1 / 8.9:1;
  primary button 6.2:1; secondary 5.6:1 / 7.3:1; header 10.3:1;
  success 5.7:1 / 8.7:1. All pass AA for normal text.
- Touch targets: buttons 52 dp min height; radio buttons/checkboxes 48 dp.
- Text in `sp` (respects system font scaling); single scrollable column works
  at large font sizes and on small screens; supports small→xlarge screens.
- TalkBack: card titles are accessibility headings; status log is a polite
  live region; progress bar and text fields have content descriptions;
  status is conveyed by symbol + words, not colour alone.
- Dark mode: full palette switch with system theme; theme follows system
  light/dark instead of forcing light.
- RTL: `supportsRtl=true`, start-aligned programmatic layout.

## Performance / mobile optimisation

Benchmark (desktop JVM, 50,000 SMS): planning 65–96 ms; JSON serialise
~1.4 s (9.8 MB); encrypt ~1.2 s. On a phone these are slower but one-off.

Optimisations applied:
- Preview streams a cursor (counts only, bodies never loaded).
- File-mode Gmail backup streams in 3,000-message batches; checkpoint
  advances per uploaded part. Memory stays flat for huge inboxes.
- Local export streams to a temp file (streaming AES-GCM when encrypted).
- Restore de-duplication preloads existing keys in one query instead of one
  query per message.
- R8 shrink: APK 541 KB, dex 702 KB, ~5.2k methods — fast install/startup.
- Single activity, programmatic UI, no image assets beyond vector icon;
  Google sign-in library initialises on demand.
- Backup throttled to ~8 Gmail inserts/sec (quota-friendly); screen kept on
  only during backup/restore.

Remaining known limits:
- Searchable-conversation mode loads all messages to group them (needed for
  grouping); very large inboxes (100k+ SMS) on low-RAM phones may be slow.
  File mode is the recommended path for huge inboxes.
- Restore loads the backup file into memory to parse it.
- Access token lasts ~1 hour; a backup running longer will pause with a
  reconnect message and can resume incrementally without duplicates
  (file mode) — conversation mode may duplicate already-uploaded emails.

## Emulator

An Android 11 (API 30) x86_64 Google APIs emulator was set up and SMS Vault
1.0.1 **installed successfully** (`pm install` completed, package registered).
However, this build machine has no hardware virtualisation (/dev/kvm absent),
so the emulator ran under full TCG software emulation. Under that load the
guest system_server repeatedly died/restarted (`DeadSystemException` in
SystemUI/phone, activity service unavailable, load average >20), so a
reliable UI walkthrough (screenshots, taps, permission flow) could not be
completed here. No SMS Vault crash appeared in logcat; the failures were the
emulated Android system itself, not the app. UI verification therefore rests
on the accessibility/contrast/touch-target audit above plus a real-device
check by the owner.

## Not tested / cannot test here

- Live Gmail backup with a real Google account (needs owner's OAuth client).
- Real SMS provider behaviour on Samsung One UI (owner's S25 Ultra),
  including RCS-heavy inboxes and dual-SIM metadata.
- Default-SMS-role restore flow on a real device.
- Play Protect / sideload prompts on the owner's phone.
- Google Play review and restricted-scope verification outcomes.
