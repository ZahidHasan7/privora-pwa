# PRIVORA relay

`npm ci && npm test` (embedded PostgreSQL; set `DATABASE_URL` to use a server). `npm run build && npm start` (stores data in `./relay-data` unless `DATABASE_URL` is set).

When the repository's `../pwa` folder is present, `npm start` also serves the installable web app at `/`. API routes are rate limited per IP (default 300 requests per minute to allow PWA polling); static files are not counted. To test the PWA on phones, put one HTTPS tunnel in front of the relay and open the same address on both phones. See `../pwa/README.md`.

Signed requests: headers `x-ts` (ms), `x-nonce`, `x-sig` = Ed25519 over the newline-joined `privora-relay-v1, METHOD, URL, ts, nonce, base64url(SHA-256(body))`.
`bindToken` must be derived from the invite secret under a different label than the bundle encryption key.

Known limits:
- No TLS here. Run behind a reverse proxy on the same host that terminates TLS, overwrites `X-Forwarded-For` and keeps no access logs.
- Queue creation is open; only per-IP rate limits and invite expiry bound abuse.
- Exact ciphertext retries are deduplicated while the matching queued message is retained; concurrent distinct sends can slightly exceed the queue cap.
- Bound but abandoned queues are never removed automatically. Client deletion and expiry of unbound invitations leave a signed tombstone for one year so clients can safely retry cleanup after a crash.
- Polling only; no long-lived connection yet.
- Not independently reviewed or load-tested.
