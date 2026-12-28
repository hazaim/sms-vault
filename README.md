# SMS Vault

Back up your Android SMS to **your own mailbox** — Gmail, Yahoo, Outlook,
iCloud, AOL, Zoho, or any IMAP server — as readable, searchable emails,
one per conversation, with the actual sender shown. No server, no ads,
no tracking.

Inspired by [SMS Backup+](https://github.com/jberkel/sms-backup-plus);
built fresh in native Java.

## Features
- One-tap backup + daily/weekly scheduled auto-backup with failure alerts
- Searchable per-conversation emails, or private passphrase-encrypted
  backup files (AES-256-GCM, PBKDF2-HmacSHA256 600k iterations)
- Incremental backups (only new messages), duplicate-proof Message-IDs
- Folder backup (Google Drive / NAS / USB / local via file picker)
- Call-log backup, SMS search, HTML/CSV export, restore to a new phone
- Splash + first-run intro, bottom navigation, themes (light/dark/AMOLED),
  two 60-30-10 colour combos, large text, high contrast, app lock
- Home-screen widget, backup-health status

## Limits (Android platform rules)
- RCS chats (including RCS for Business) and MMS pictures cannot be read
  by third-party apps and are not backed up. SMS only.
- No iPhone version is possible: iOS gives no app SMS access.
- Personal Outlook.com app-password IMAP is disabled by Microsoft;
  Gmail/Yahoo/iCloud app passwords work.

## Install
Download the latest APK from Releases and install it. Play Protect may
block sideloaded SMS apps; install via a trusted route and re-enable
Play Protect scanning afterwards.

## Build
Android Studio / Gradle (JDK 17, SDK 35):
`./gradlew assembleRelease` — copy `keystore.properties.example` to
`keystore.properties` and point it at your own keystore.
Tests: `./tests/run-tests.sh` (47 JVM unit/negative/mock-server tests).

- Package: `com.haz.smsvault` · Min Android 8.0 (API 26) · Target API 35

## Privacy
Messages go only to your mailbox/folder. Mailbox keys are stored
encrypted with an Android Keystore key. See PRIVACY_POLICY.md.

## Licence
MIT — see LICENSE.
