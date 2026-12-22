# Architecture, draft 1

```mermaid
flowchart LR
  A[Android A: UI, use cases, crypto, encrypted DB] -->|TLS, ciphertext| R[Relay: Fastify + PostgreSQL]
  R -->|TLS, ciphertext| B[Android B]
```

## Android modules (start small)
`app`, `core:crypto` (only module touching libsignal), `core:database`, `core:network`, `core:design`, `domain` (pure Kotlin), `feature:*`.

## Pairwise queues
Each direction of each contact has its own one-way queue. No account table.

**Invitation:** the post-quantum prekey bundle is too large for a comfortably scannable QR. The QR holds: relay URL, invite queue ID, one-time secret, expiry, inviter identity-key hash. The bundle is fetched from the relay, encrypted under that secret with a standard AEAD, and checked against the hash. One use, revocable by deletion.

## Persistence rule
Ratchet state and the message row commit in **one transaction**. Send ciphertext only after commit; acknowledge to the relay only after commit.

## Local security
Room + SQLCipher; random database key wrapped by a Keystore AES-GCM key (StrongBox when present). Optional passcode adds an Argon2id-derived layer. `allowBackup=false` plus data extraction rules.

## API
| Call | Auth |
|---|---|
|`POST /queues`|rate limit; returns recipientId, senderId|
|`GET /queues/{senderId}/bundle`|bind token|
|`POST /queues/{senderId}/key`|bind token, once|
|`POST /queues/{senderId}/messages`|sender signature|
|`GET /queues/{recipientId}/messages`|recipient signature|
|`DELETE /queues/{recipientId}/messages/{id}`|recipient signature (ack)|
|`DELETE /queues/{recipientId}`|recipient signature|

Signatures cover method, path, body hash and a fresh nonce. The first sender key is bound using the invite secret.

## Data and identifiers
| Field | Why | Created by | Seen by | Lifetime / rotation |
|---|---|---|---|---|
|recipient_id|read address|relay, random|relay, owner|until queue deleted/rotated|
|sender_id|write address|relay, random|relay, contact|same|
|recipient_key, sender_key|authorize|client, per queue|relay gets public half|same|
|message_id|ack, dedupe|relay|relay, both ends|until ack or TTL|
|ciphertext (padded)|delivery|sender|relay|ack or 7 days|
|expires_at|cleanup|relay|relay|with row|

Disappearing timers travel inside the encrypted payload.

## Decisions (ADR summary)
1. No Redis: PostgreSQL covers the MVP queue.
2. No FCM in MVP: a foreground connection avoids Google metadata, at a battery and reliability cost.
3. Library: see `../research/library-evaluation.md`.
