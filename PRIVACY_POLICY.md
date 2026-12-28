# Privacy Policy — SMS Vault

Last updated: 23 December 2026

SMS Vault ("the app") backs up your SMS messages to your own Gmail mailbox
(under a label you choose) or to a file you choose, and can restore SMS from
a backup file.

## Data the app accesses

- **SMS messages** on your device, only after you grant the SMS permission and
  only when you tap Back up, Preview, or Export.
- **Your Gmail mailbox**, only after you sign in with Google and approve access.
  The app requests only permission to add messages to your mailbox
  (`gmail.insert`) and to see/edit labels (`gmail.labels`). It cannot read,
  search, send, or delete your email, and it never sees your Google password.

## Where your data goes

- SMS content is sent **only** to your own Gmail account (over HTTPS to
  Google's Gmail API) or written to a local file you select.
- The developer operates **no server** and receives **no** data from the app.
- The app contains **no analytics, no advertising, and no trackers**.

## Data stored on your device

- Your chosen label name, backup options, and the date/ID of the last backed-up
  message (to support incremental backups).
- The Gmail access token is held in memory only and is not written to storage.
- Backup passphrases are never stored.
- App data is excluded from Android cloud backup and device transfer.

## Encryption

Backup-file mode can encrypt the backup with a passphrase you choose
(AES-256-GCM). If you lose the passphrase, that backup cannot be recovered —
the developer cannot decrypt it.

## Your controls

- Revoke the app's Gmail access at any time:
  https://myaccount.google.com/permissions
- Delete backups by deleting the labelled emails in Gmail or the exported files.
- "Disconnect Gmail & clear local data" in the app removes local settings and
  the last-backup checkpoint.
- Uninstalling the app removes its local data. It does not delete emails
  already in your Gmail.

## Children

The app is not directed at children.

## Contact

[Add your contact email here before publishing.]
