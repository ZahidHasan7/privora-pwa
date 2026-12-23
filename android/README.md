# PRIVORA Android

Native Android client for the existing PRIVORA one-to-one encrypted chat protocol. The app is Kotlin + Jetpack Compose and is designed to interoperate with the project's Node terminal client through the same Fastify relay and LibSignal wire formats.

## Included functionality

- Light and dark themes that match the PWA. The app follows the system theme until the user presses the **Dark / Light** button in the header; that choice is saved in the encrypted local store.
- Create a one-time, 24-hour invitation and share the `INVITE` code.
- Join an invitation by pasting its code; verify the bundled identity-key hash before establishing a session.
- Establish one-to-one LibSignal sessions using the project's six-field Curve25519 + Kyber pre-key bundle format.
- Send and receive end-to-end encrypted text messages; the relay stores ciphertext only.
- Record, send, and play end-to-end encrypted voice messages (up to 30 seconds) in the same `voice` payload format as the PWA. Recording needs the microphone permission; audio is never written outside the app cache and is deleted after sending or playing.
- Send and view end-to-end encrypted pictures in the same `image` payload format as the PWA. Pictures are resized and re-encoded as JPEG when needed so each one fits the 128 KB limit.
- Persist identity, session, pre-key, signed-pre-key, Kyber-pre-key, outbox, and chat state in an AES-GCM encrypted file whose AES-256 key is held by Android Keystore.
- Commit Signal ratchet changes and the local encrypted outbox/message state in one encrypted-store transaction before sending or acknowledging relay messages.
- Restore sessions after process recreation, compare LibSignal's numeric safety number, and send an encrypted conversation-close message.
- Authenticate relay polling, message send, acknowledgement, and queue deletion with Ed25519 signatures.
- Block screenshots, disable Android backup/device transfer for app data, and reject cleartext relay URLs.

The Android LibSignal artifacts are pinned to `0.108.7`, the same release used by `chat/package.json` in this repository. Signal publishes the Java/Android artifacts in its Maven repository and requires both `libsignal-client` and `libsignal-android` for Android apps. See the [official LibSignal README](https://github.com/signalapp/libsignal#javaandroid). The upstream project says external use is unsupported and APIs may change, so keep this dependency pinned and review upgrades carefully.

## Build

Requirements:

- Android Studio with Android SDK Platform 35 installed.
- JDK 21.
- Android NDK 27.1 (optional; set `ANDROID_NDK_HOME` to strip native debug symbols and reach the smaller sizes above).
- Android Gradle Plugin 8.8.2, Kotlin 2.2.21, and Gradle 8.10.2.
- Android 13 / API 33 or newer (the relay signer uses the platform Ed25519 provider).

Enter the relay HTTPS origin (for example, `https://relay.example.com`) without a path prefix, query or fragment. Open the `android/` folder in Android Studio and allow Gradle sync to complete. The repository includes `gradle/wrapper/gradle-wrapper.properties`; the wrapper launcher/JAR are not included. On a machine with Gradle 8.10.2 installed, generate them once from this directory:

```bash
gradle wrapper --gradle-version 8.10.2
```

Then run:

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:connectedDebugAndroidTest
./gradlew :app:assembleDebug
```

The instrumentation test `LibSignalProtocolEngineTest` uses two independent encrypted stores to exercise pre-key session establishment, bidirectional encryption/decryption, safety-number agreement, and persistence across store recreation. It must be run on an Android emulator/device with API 33+; it has not been executed in this build environment.

The repository GitHub Actions workflow runs the JVM tests, assembles the debug APK, runs the LibSignal instrumentation test on an API 35 emulator, and uploads the debug APK as the `privora-debug-apk` workflow artifact (retained for 14 days).

## Install the APK on a phone

To build a smaller APK for a 64-bit phone (arm64-v8a), run in `android/`:

```bash
gradle -PphoneApk=true :app:assembleRelease
gradle -PphoneApk=true :app:bundleRelease
```

The APK is `app/build/outputs/apk/release/app-release.apk` (about 12 MB with `phoneApk=true`; the default build with all CPU types is much larger). The build leaves out LibSignal's test library (`libsignal_jni_testing.so`), strips debug symbols from native libraries, shrinks the app code and resources with R8, and signs with the debug key, so use this APK for testing only.

An Android App Bundle is also produced at `app/build/outputs/bundle/release/app-release.aab` (about 8 MB). Upload it to Google Play to get per-device split APKs.

1. Copy the APK to the phone with a USB cable, a cloud drive or a file sharing app.
2. On the phone, tap the APK file. If Android asks, allow the file app to install unknown apps.
3. Tap **Install**, then open **PRIVORA**.
4. Enter the HTTPS relay address (for example `https://YOUR-TUNNEL`) and create or join an invitation.

With `adb` and USB debugging, run `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

The app needs Android 13 (API 33) or newer. It installs beside the web app; the two apps keep separate data.

## Relay deployment

The app requires an HTTPS deployment of the existing Fastify/PostgreSQL relay. For local relay development:

```bash
cd ../relay
npm ci
npm test
npm run build
npm start
```

For phones, place the relay behind a properly configured TLS reverse proxy and provide the resulting `https://` base URL in the app. Do not expose the relay's plain HTTP listener directly to the internet. Review `../relay/README.md` for database, proxy, queue retention, and abuse-control limitations.

## Scope and remaining release gates

This is a functional source implementation of the existing prototype's **one-to-one text chat** workflow, not a production release. The following are intentionally outside the prototype's scope or still require verification:

- No accounts, username/contact discovery, group chats, general file attachments, or cloud backups. Voice messages and pictures are supported; the other clients must use a matching version to read them.
- No QR scanner; invite codes are pasted/shared manually.
- Foreground polling is used (2-second interval while the app process is active). Push notifications and reliable background delivery need a push service and matching relay changes.
- Only one active conversation is supported by the original protocol design.
- No Android APK was produced in this environment. The Android SDK/Gradle toolchain and remote dependency resolution were unavailable; the Gradle build, instrumentation test, and two-physical-device relay test must be run before use.
- The relay and mobile app have not undergone an independent security review, penetration test, or production load test. Do not use for high-risk or life-critical communications until those reviews and tests are completed.
- The relay currently does not purge bound but abandoned queues automatically. The operator should add an authenticated lifecycle/retention mechanism before production deployment.

## Security and licence

The protocol uses LibSignal rather than a custom message cipher. Keep the fail-closed identity checks and transactional ratchet/outbox ordering. Safety numbers should be compared in person or over another trusted channel; a green/connected state alone does not authenticate the human contact.

The root project is AGPL-3.0-only; LibSignal is also distributed under AGPLv3. Review licence and distribution obligations before releasing a modified app. Consult local rules governing cryptographic software where it will be distributed or used.
