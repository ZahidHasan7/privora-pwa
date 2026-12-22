# PRIVORA (early prototype, AGPL-3.0)

End-to-end encrypted terminal chat for two people. **Not the Android app, and not independently reviewed. Don't rely on it for sensitive conversations.**

## Try it on one computer (Node 22, three terminals, start in this folder)

1. `cd relay && npm ci && npm run build && npm start`
2. `cd chat && npm ci && node chat.mjs alice invite`
3. `cd chat && node chat.mjs bob join PASTE_CODE_HERE`

Paste only the code, without the word INVITE. Later, resume with `node chat.mjs alice open`. `/verify` shows a safety number: compare it by voice or in person. `/quit` exits.

## Two computers
Both need this folder, with `npm ci` in `chat` and `npm ci && npm run build` in `relay`. One person runs the relay and, beside it, an HTTPS tunnel such as `cloudflared tunnel --url http://127.0.0.1:8080`. The inviter then sets the tunnel address:

- macOS/Linux: `RELAY=https://YOUR-TUNNEL node chat.mjs alice invite`
- Windows PowerShell: `$env:RELAY="https://YOUR-TUNNEL"; node chat.mjs alice invite`

The invite carries the address. A temporary tunnel address changes on restart, which breaks saved chats.

## Limits
- One contact per name. No message history is saved.
- The tunnel provider and relay operator can see IP addresses, timing and sizes, not message text.
- Your passphrase protects the keys on disk. Malware on your computer defeats it.
- Run only one window per name.

## Web app (installable PWA)

An installable web app is in [`pwa/`](pwa/README.md). The relay serves it at `/`, so one HTTPS tunnel gives both phones the app and the relay. Open the HTTPS address on each phone, install it (Android Chrome: **Install app**; iPhone Safari: **Share → Add to Home Screen**), then create and join an invitation. The app runs LibSignal in the browser and uses the same invite codes and message format as the terminal and Android clients.

It is a prototype, not security-reviewed, and stores its keys in browser storage without a passphrase. See [`pwa/README.md`](pwa/README.md) for steps and limits.

## Android application

A native Kotlin/Jetpack Compose Android client is available under [`android/`](android/README.md). It implements the existing one-to-one invitation and LibSignal encrypted-text-chat workflow, relay authentication, Android Keystore encrypted persistence, crash-recoverable outbox/pairing steps, safety-number display, and encrypted conversation close. Android and Node both pin LibSignal `0.108.7`.

This is a functional prototype source implementation, but it has not been compiled or security-reviewed in the current environment. There is no APK attached. Build and test it with Android Studio, JDK 21, Android SDK 35, and Gradle 8.10.2; the Android instrumentation suite includes a two-store LibSignal session/persistence test. The app currently polls while active and has no push notifications or reliable background delivery. It requires a deployed HTTPS relay. See [`android/README.md`](android/README.md) and [`docs/android-port-status.md`](docs/android-port-status.md) for build instructions and release gates.
