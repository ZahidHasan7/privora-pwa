# Vendored browser libraries

## LibSignal

Files in this folder are copied unchanged from the npm package `@getmaapp/signal-wasm` version `0.109.1`:

- `signal_wasm.js`
- `signal_wasm_bg.wasm`
- `LICENSE` (AGPL-3.0-only)

That package is a WebAssembly build of Signal's `libsignal` (v0.109.1) for browsers. It provides the same one-to-one Signal protocol operations as the Node `@signalapp/libsignal-client` package used in `chat/`.

Upgrade steps: download the new npm tarball, replace these files, run `npm test` in `pwa/` and `chat/`, and bump `CACHE_NAME` in `pwa/sw.js`. Check that message and safety-number tests still interoperate with the Node and Android clients.

`@getmaapp/signal-wasm` is not affiliated with or endorsed by Signal Technology Foundation.

## Ed25519

- `ed25519.js` is copied unchanged from `@noble/ed25519` version `2.3.0` (`index.js`).
- `ed25519.LICENSE` is the MIT licence from the same package.

It signs relay requests. It uses `crypto.getRandomValues` and `crypto.subtle.digest('SHA-512')` only, so it works on phone browsers without WebCrypto Ed25519.
