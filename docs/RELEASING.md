# Releasing

Remotey is published on Google Play as an Android App Bundle. Play's rules change; the ones below
were checked on **16 December 2026** against the linked pages. Check them again before you rely on
them.

## Once: the upload key

Google Play App Signing keeps the key that signs what users install. You keep an **upload key**
that proves a bundle came from you.

```sh
mkdir -p ~/keys
keytool -genkeypair -v -keystore ~/keys/remotey-upload.jks -alias upload \
  -keyalg RSA -keysize 4096 -validity 10000
```

Keep the file and its password in a password manager, with a backup. Never commit it (`*.jks` and
`*.keystore` are ignored). A lost upload key can be reset through Play Console support.

## Once: signing properties

Put these in `~/.gradle/gradle.properties`, outside the repository, or set them as environment
variables with the same names:

```properties
REMOTEY_KEYSTORE=/absolute/path/to/remotey-upload.jks
REMOTEY_KEYSTORE_PASSWORD=...
REMOTEY_KEY_ALIAS=upload
REMOTEY_KEY_PASSWORD=...
```

Use an absolute path; `~` is not expanded. With the default keystore type, the key password is the
store password. Without `REMOTEY_KEYSTORE`, release builds are unsigned and Play rejects them.

## Every release

1. In `app/build.gradle.kts`, raise `versionCode` by one (Play never accepts a used number) and set
   `versionName` (`major.minor.patch`).
2. Write `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`, at most 500 characters.
3. Update the listing text, `PRIVACY.md` and `NOTICE.md` if anything they describe changed.
4. Build and check:

   ```sh
   ./gradlew lint testDebugUnitTest :tvsim:test bundleRelease
   jarsigner -verify app/build/outputs/bundle/release/app-release.aab
   ```

   `jarsigner` must say `jar verified`. A warning about a self-signed certificate is normal.
5. Install a release build on a real phone and try it with a real TV. Code shrinking only happens
   in release builds.
6. Upload `app/build/outputs/bundle/release/app-release.aab` to a testing track, then promote it.
7. Commit, tag `v<versionName>` and push the tag. The GPL requires the source of what you ship to
   be available, so never publish a build made from uncommitted or unpublished code.

## First publication

### Developer account

- Registration costs US$25 once and needs identity verification. Personal accounts must also
  verify access to an Android device with the Play Console mobile app
  ([Get started](https://support.google.com/googleplay/android-developer/answer/6112435)).
- Google shows some developer details on the listing, including a contact email. Use an address you
  are happy to publish.
- Check the Play Console home page that the package `app.remotey` is registered under Android
  developer verification.

### Testing before production

Personal accounts created after 13 November 2023 must run a **closed test with at least 12 testers
opted in continuously for 14 days**, then apply for production access and answer questions about
the test
([App testing requirements](https://support.google.com/googleplay/android-developer/answer/14151465)).

1. Use **internal testing** first, for quick checks.
2. Finish the app setup tasks below.
3. Start a **closed test**, add testers, and send them the opt-in link. Recruit more than 12, so
   one leaving does not take you below the minimum. Ask them for TV reports.
4. After 14 days, apply for production access from the Dashboard.

### Target API level

Since 31 August 2026, new apps and updates must target Android 16 (API 36) or higher
([Target API requirements](https://support.google.com/googleplay/android-developer/answer/11926878)).
Remotey targets 36. Expect the requirement to rise each year.

**Before raising `targetSdk` to 37:** Android 17 blocks local network access for apps that target
it unless they declare and request `ACCESS_LOCAL_NETWORK`
([Local network permission](https://developer.android.com/privacy-and-security/local-network-permission)).
Without that work, Remotey finds and controls nothing.

### App content forms

| Form | Answer |
| --- | --- |
| Privacy policy | `https://github.com/WalidZein/remotey/blob/main/PRIVACY.md` (the repository must be public) |
| Ads | No ads |
| Sign in details (was App access) | Yes, restricted: Google counts pairing codes and actions on another device. No username or password. Say that the app needs a supported TV on the same Wi-Fi, and how each brand pairs |
| Target audience | 13 and over. Choosing younger ages brings in the Families policy |
| Government, financial, health, news | None of these |

### Data safety

Answer: **the app does not collect or share any user data.**

Why, using Google's definitions
([Data safety](https://support.google.com/googleplay/android-developer/answer/10787469)):
"collect" means sending data off the device, and Remotey sends nothing to the developer or to any
third party. Saved TVs, pairing secrets and settings stay on the phone, and on-device processing is
not declared. What is sent to the user's own TV, such as typed text, goes to the user's device at
their request. That last point is our reading, not a statement from Google.

This stops being true if you add analytics, crash reporting, ads or any server. Update the form and
`PRIVACY.md` in the same release.

### Content rating

Fill in the IARC questionnaire as a utility app. Remotey has no violence, sexual content,
language, drugs, gambling, user-to-user communication, location sharing or purchases. Expect the
lowest rating (Everyone / PEGI 3). It controls a TV but does not supply or show any of its content.

### Store listing

Text is in `fastlane/metadata/android/en-US/`. The icon, feature graphic and phone
screenshots are in its `images/` folder. Category: Tools. Do not add ranking or price claims, or
lists of brand names beyond the factual compatibility statement and its disclaimer
([Metadata policy](https://support.google.com/googleplay/android-developer/answer/9898842)).
Do not use TV makers' logos.
