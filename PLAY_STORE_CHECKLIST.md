# Google Play distribution checklist

Direct APK installation works today. Publishing on Google Play is possible but
requires passing two separate Google reviews. **Approval cannot be guaranteed
by anyone** — plan for review time and possible changes.

## 1. SMS permissions declaration (Play Console → App content)

`READ_SMS` / `WRITE_SMS` are restricted. Relevant permitted use:

- **Backup and restore for users** — "User content backup, restore, and cloud
  storage. Apps must demonstrate the ability to restore data back to the
  device's original default handler for call or SMS message functionality."

What to prepare:

- [ ] Store listing that clearly presents SMS backup **and restore** as the
      core functionality (screenshots + description must match the declaration).
- [ ] A demo video / reviewer instructions showing: grant permission → back up
      to Gmail label → restore from file → switch default SMS app back.
- [ ] Explain every declared SMS permission. This app declares `READ_SMS`,
      `WRITE_SMS`, plus `RECEIVE_SMS` / `RECEIVE_MMS` / `RECEIVE_WAP_PUSH` /
      `SEND_SMS` solely so Android accepts it as the temporary default SMS
      handler during restore. It never sends messages. Be ready for Google to
      ask about these; keep the explanation in the declaration form.
- [ ] Prominent in-app disclosure before the permission request (already in
      the app) and a privacy policy URL.

Policy reference:
https://support.google.com/googleplay/android-developer/answer/10208820

## 2. Gmail restricted scope verification (Google Cloud / OAuth)

`https://www.googleapis.com/auth/gmail.insert` is a **restricted scope**
(`gmail.labels` is non-sensitive). For public distribution you need:

- [ ] OAuth consent screen completed with app name, logo, homepage, and
      privacy policy on a verified domain.
- [ ] Restricted-scope verification: justify why `gmail.insert` is required
      (adding backup emails to the user's own mailbox under a label) and why a
      narrower scope cannot do it.
- [ ] Security assessment (CASA) by a Google-approved assessor, renewed
      annually, if Google requires it for your use case.
- [ ] Demo video showing the OAuth flow and how the scope is used.
- [ ] Add the Play App Signing SHA-1 (Play Console → App integrity) as an
      additional Android OAuth client, alongside the upload-key SHA-1 —
      otherwise Gmail sign-in fails for Play-installed builds.

Scope reference:
https://developers.google.com/workspace/gmail/api/auth/scopes

Until verification completes, the app can run with an unverified consent
screen for up to 100 users — fine for personal/family use, not public launch.

## 3. Standard Play requirements

- [ ] Play developer account ($25 one-time) and identity verification.
- [ ] Upload an **AAB** (Android App Bundle), not an APK:
      `gradle bundleRelease`
- [ ] Target API level current per Play requirements (this build targets 35).
- [ ] Data safety form: declare SMS data collected/shared — accurately state
      it is transferred to the user's own Gmail at their direction, encrypted
      in transit, not sold, not used for ads. (Review the current form wording
      carefully; "shared" definitions matter.)
- [ ] Privacy policy hosted at a public URL (`PRIVACY_POLICY.md`).
- [ ] Content rating questionnaire, store listing assets, screenshots.
- [ ] Closed testing track requirements for new personal developer accounts
      (check current Play rules — e.g. tester count/duration before production).

## 4. Apple App Store

Not possible: iOS provides no API for apps to read SMS. There is no compliant
way to build this app for iPhone.
