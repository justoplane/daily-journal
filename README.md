# Daily Journal

A personal, sideloaded Android app for a daily voice journal, driven from the notification
tray. Tap **Record**, talk, tap **Stop**. The app transcribes the audio with OpenAI, cleans it
up into readable paragraphs with metadata, and adds it to the top of `journal.md` in a Google
Drive folder, next to the original audio.

Not published on Google Play. APKs are installed by hand.

## How it works

| Package | Role |
| --- | --- |
| `notify` | Notification channels, daily exact alarm, reminder re-posted when swiped away, re-arming after reboot/time change |
| `record` | Microphone foreground service (`MediaRecorder` → crash-safe ADTS `.aac`), lossless remux/split to `.m4a` |
| `data` | Room `entries` table (the durable queue), DataStore settings, Keystore-encrypted OpenAI key |
| `pipeline` | One WorkManager queue worker: upload audio → transcribe → format → add to `journal.md`, oldest first, each step persisted and idempotent |
| `drive` | Google Identity `AuthorizationClient` tokens + a small Drive v3 REST client |
| `openai` | `gpt-transcribe` transcription and Responses API structured-output formatting |
| `ui` | The single settings/status screen and the Drive folder browser |

Model IDs, audio settings, the transcription prompt and keywords live in
[`Config.kt`](app/src/main/java/io/github/justoplane/dailyjournal/Config.kt).

## Building

Requirements: JDK 21 and the Android SDK (platform `android-37.2`, build-tools `37.0.0`).

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug   # tests + lint
./gradlew :app:assembleDebug                      # app/build/outputs/apk/debug/app-debug.apk
```

The debug build has the application ID `io.github.justoplane.dailyjournal.debug` and the name
"Daily Journal (debug)", so it installs next to the release build rather than over it.

### Release signing

The Google OAuth Android client is bound to the signing key's SHA-1, so every release APK must
be signed with the same key. The key is never committed. It is supplied either by:

- **GitHub Actions**: repository secrets `JOURNAL_KEYSTORE_BASE64` (the `.jks` file, base64) and
  `JOURNAL_KEYSTORE_PASSWORD`. The key alias is `dailyjournal` and the key shares the store
  password. Each push to `main` then builds a signed APK and publishes it on the `latest`
  GitHub release.
- **Locally**: a `keystore.properties` file outside the repo (`storeFile`, `storePassword`,
  `keyAlias`, `keyPassword`), passed with `-PjournalKeystoreProps=/path/to/keystore.properties`.

Print the SHA-1 for the OAuth client with
`keytool -list -v -keystore release.jks -alias dailyjournal`. The current release key's SHA-1 is
`F0:78:A2:E4:61:AF:7A:9E:0D:E8:23:E0:77:72:73:2A:61:07:92:29`.

## One-time manual setup

1. **OpenAI**: create an API key at platform.openai.com, add a payment method, and optionally
   set a low monthly budget.
2. **Google Cloud project**: create a project and enable the Google Drive API.
3. **Google Auth Platform** (formerly the OAuth consent screen): choose the **Personal** audience,
   which lets only the account that created the project authorize the app, with no verification
   and no "unverified app" screen. Create the project with the Google account whose Drive will
   hold the journal. Add the `https://www.googleapis.com/auth/drive` scope under Data Access.
   If Personal isn't offered: choose External, then **Publish app** so the status is
   **In production**, not Testing, where authorizations expire after 7 days. Expect the
   "unverified app" warning.
4. **Android OAuth client**: type Android, package `io.github.justoplane.dailyjournal`, and the
   release key's SHA-1. (For the debug build, add a second client with package
   `io.github.justoplane.dailyjournal.debug` and the debug key's SHA-1.)
5. **Phone**: allow installing apps from the browser or file manager you'll open the APK with.

Then, in the app: grant the permissions, paste and test the OpenAI key, connect Google, choose
the Drive folder, and set the reminder time.

## Status

All seven milestones from the build plan are implemented and compile; pure logic (entry
assembly, journal insertion, OpenAI request/response handling) is unit tested. Behavior on a
real phone has not been verified yet. Milestone 1 (start/stop recording from the notification
with the screen locked) is the go/no-go check.
