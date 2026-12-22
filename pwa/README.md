# PRIVORA web app (installable PWA)

This folder is an installable web app version of the PRIVORA one-to-one chat. It runs LibSignal in the browser (WebAssembly) and talks to the existing relay. It uses the same invitation code, relay routes and encrypted message format as `chat/` and `android/`.

**Prototype only. Not independently reviewed. Do not use it for sensitive conversations.**

## Test it on your phone with a friend

You need one computer to run the relay, and two phones (yours and your friend's). Both phones must open the same HTTPS address.

1. Install dependencies and start the relay from the project root:

   ```bash
   cd relay
   npm ci
   npm run build
   npm start
   ```

   The relay now serves both the API and the web app at `http://127.0.0.1:8080`.

2. In a second terminal, expose the relay with an HTTPS tunnel. For example, with `cloudflared`:

   ```bash
   cloudflared tunnel --url http://127.0.0.1:8080
   ```

   Copy the `https://...` address printed by the tunnel. Keep the relay and the tunnel running during the test.

3. On each phone, open that `https://` address in the browser:
   - **Android Chrome**: tap the "Install app" button in the app, or the browser menu, then "Install app" / "Add to Home screen".
   - **iPhone Safari**: tap Share, then "Add to Home Screen".

4. On your phone, tap **Create a one-time invitation**, then **Create secure invitation**. Copy the `INVITE ...` code and send it to your friend privately.

5. On your friend's phone, open the installed app, tap **Join with an invitation code**, paste the code, and tap **Connect securely**. Keep both apps open until they show **CONNECTED**.

6. Tap **Verify safety number** on both phones. The numbers must be identical. Compare them by voice or in person, not inside this chat.

7. Send messages in both directions. Tap **End conversation** on one phone to close it on both. **Discard conversation on this device only** removes local state without contacting the relay (use it if the tunnel address is gone).

## Requirements

- A modern browser with WebCrypto (SHA-256, SHA-512, HKDF, AES-GCM) and BigInt support: Safari 14+, Chrome 80+, Firefox 78+. WebCrypto Ed25519 is not needed; relay signatures use the vendored `@noble/ed25519` library.
- An HTTPS URL (or `http://127.0.0.1` / `http://localhost` for local testing). Service workers and installation need a secure origin.
- Keep the tunnel address stable during a conversation. The invite code carries the relay address, so a new tunnel address breaks saved chats.
- Both phones need a working connection to the relay while the app is in the foreground. Polling runs every 2 seconds while the app is open; there is no push or background delivery.
- You can open the app in more than one tab or window on the same phone. The tabs share one saved conversation and lock state changes, so all open tabs show the same connection and messages. Close old tabs after an app update so they load the newest version.

## Using a permanent address instead of a temporary tunnel

Use a named tunnel, a small VPS with a TLS reverse proxy, or any HTTPS host that forwards to the relay. The relay serves `pwa/` from the repository. If you copy the relay folder elsewhere, keep the `pwa/` folder next to it (two levels up from `relay/dist/src/`), or the relay serves the API only and prints `PWA folder not found; serving relay API only`.

## What is stored on the phone

- One IndexedDB record holds the conversation and a snapshot of the LibSignal stores (identity key pair, sessions, pre-keys, outbox).
- The browser app does not encrypt this record with a passphrase. Device screen lock and browser profile protection are the only protection at rest. Do not clear site data unless you want to lose the keys and history.
- Chat messages are stored in this record. The relay stores ciphertext only.
- Private browsing tabs can discard the data when they are closed.

## Interoperability and limits

- Message encryption, invitation envelopes and safety numbers use the same libsignal wire format as the Node client. The browser engine was tested against `chat/device.mjs` in both directions.
- Safety numbers need both participants to know the other identity key. The web app sends its identity key in the pairing reply, so two web app users can verify. A Node or Android inviter does not receive a browser joiner's safety number because those clients do not send their identity key in the reply; messaging still works.
- One conversation per app profile. No groups, files or accounts. No message history sync across devices.
- The browser stores the LibSignal state snapshot without the trusted-identity map (the wasm package does not expose it). The app checks that the contact identity key does not change in the invite/bundle and pairing reply, but it cannot detect every cross-session identity change. Re-verify the safety number if anything looks wrong.
- The relay sees IP addresses, timing and packet sizes, not message text. See `../docs/security/threat-model.md`.
- Running the relay update and PWA test:

  ```bash
  cd relay && npm ci && npm test && npm run build
  cd ../pwa && npm test
  ```

The encryption library is `@getmaapp/signal-wasm` 0.109.1, vendored in `vendor/` with its AGPL-3.0 licence. See `vendor/README.md`.
