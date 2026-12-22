# PRIVORA Android implementation status

Date: 13 December 2026

## Scope

The Android client ports the existing single-contact terminal protocol: native app screens, one-time invitation, pair establishment, encrypted text messaging, numeric safety-number display, relay polling, and conversation teardown. It deliberately does not add accounts, groups, attachments, or push infrastructure.

## Implementation status

| Area | Source implementation | Verification status |
|---|---|---|
| Compose UI | Home, create invite, join invite, chat, safety-number screens | Source review only |
| Relay client | Create queue, fetch bundle, bind sender, send, poll, acknowledge, delete | Endpoint paths aligned to relay source; integration not run |
| Relay authentication | Ed25519 request signing | JVM test added; standalone Kotlin-to-Node signature verification passed; Android provider not run here |
| Invite envelope | AES-256-GCM, HKDF labels, identity hash verification | JVM tests added; HKDF labels cross-checked against Node in this workspace |
| LibSignal | Java/Android bindings for identity, sessions, prekeys, signed prekeys, Kyber prekeys, encryption/decryption and safety number | Android instrumentation test added; not run in this environment |
| Persistent protocol storage | Serialized records in an AES-GCM file with key held in Android Keystore | Source implemented; force-stop/reboot/device test not run |
| Send reliability | Ratchet state + outbox committed before relay POST; exact queued-ciphertext retries are accepted even at the queue cap | Source and relay regression test added; network fault-injection not run |
| Receive reliability | Decrypt + message/ratchet commit before relay acknowledgement | Source implemented; network fault-injection not run |
| Invitation handshake recovery | Pending bind/reply/hello persisted until encrypted packet/outbox transaction commits; relay binding is idempotent | Source implemented; app-kill tests not run |
| Close workflow | Encrypted close packet; local deletion is retried; relay keeps signed deletion tombstones for one year to make cleanup idempotent | Source implemented; relay integration not run |
| Backup/transport controls | Backup disabled, cleartext blocked, HTTPS required, screenshot blocking | Source review only |
| Background notifications | Not included | Requires push delivery infrastructure and relay changes |

## Protocol compatibility

- The Node prototype uses `@signalapp/libsignal-client` `0.108.7`; Android pins both `org.signal:libsignal-client` and `org.signal:libsignal-android` to `0.108.7`.
- The pre-key bundle preserves the original six fields and IDs used by `chat/device.mjs`.
- The relay route and signature format follow `relay/src/app.ts`.
- The Android relay binder can retry safely only because the relay now allows an identical sender key to bind again; a different key is still rejected. A corresponding regression test is in `relay/test/relay.test.ts`.

## Required release validation

The current workspace did not have Android SDK or Gradle installed and could not resolve the remote Android dependencies. Therefore no APK, Android Gradle build result, emulator test result, or two-phone test result is claimed. Before release:

1. Open `android/` in Android Studio with JDK 21 and SDK Platform 35; sync dependencies.
2. Run JVM unit tests and `connectedDebugAndroidTest`, including the two-store LibSignal session/persistence round trip.
3. Run `npm ci && npm test` in `relay/` against its embedded PostgreSQL test database, including the full-queue duplicate-send regression test.
4. Deploy the relay behind HTTPS and test invitation, pairing, both directions of messaging, app force-stop/restart, packet retry, safety-number agreement, and close from two physical Android devices.
5. Review queue retention, rate limiting, abuse controls, dependency updates, AGPL obligations, privacy disclosures, and the complete threat model.

This is a functional prototype source port, not a security-audited product. Signal states that external use of LibSignal is unsupported and that its APIs may change; keep versions pinned and evaluate every update.
