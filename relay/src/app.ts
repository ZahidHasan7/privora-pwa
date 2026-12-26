import Fastify, { FastifyRequest } from 'fastify';
import rateLimit from '@fastify/rate-limit';
import { createHash, createPublicKey, randomBytes, verify } from 'node:crypto';
import type { PushSender } from './push.js';

export interface Db { query(sql: string, params?: unknown[]): Promise<{ rows: any[] }> }

export const SCHEMA: string[] = [
  `CREATE TABLE IF NOT EXISTS queues(recipient_id text PRIMARY KEY, sender_id text UNIQUE NOT NULL,
   recipient_key text NOT NULL, sender_key text, bind_hash text NOT NULL, bundle bytea, invite_expires_at timestamptz NOT NULL)`,
  `CREATE TABLE IF NOT EXISTS messages(seq bigserial, id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
   recipient_id text NOT NULL REFERENCES queues ON DELETE CASCADE, body bytea NOT NULL, body_hash text NOT NULL,
   expires_at timestamptz NOT NULL, UNIQUE(recipient_id, body_hash))`,
  `CREATE TABLE IF NOT EXISTS nonces(key text, nonce text, expires_at timestamptz NOT NULL, PRIMARY KEY(key, nonce))`,
  `CREATE TABLE IF NOT EXISTS deleted_queues(recipient_id text PRIMARY KEY, recipient_key text NOT NULL, expires_at timestamptz NOT NULL)`,
  // Added after the first release. Each queue stores one push token of its recipient device.
  `ALTER TABLE queues ADD COLUMN IF NOT EXISTS push_token text`,
];

const SKEW_MS = 5 * 60_000;
const MESSAGE_TTL_MS = 7 * 86_400_000;
const DELETED_QUEUE_TTL_MS = 365 * 86_400_000;
export const sha256 = (data: Buffer | string): string => createHash('sha256').update(data).digest('base64url');
export const signingInput = (method: string, url: string, ts: string, nonce: string, body: Buffer): Buffer =>
  Buffer.from(['privora-relay-v1', method, url, ts, nonce, sha256(body)].join('\n'));
const fail = (statusCode: number): Error => Object.assign(new Error(), { statusCode });
const key43 = { type: 'string', pattern: '^[A-Za-z0-9_-]{43}$' } as const;

export async function purge(db: Db, now: number): Promise<void> {
  const at = [new Date(now)];
  await db.query('DELETE FROM messages WHERE expires_at <= $1', at);
  await db.query('DELETE FROM nonces WHERE expires_at <= $1', at);
  await db.query('DELETE FROM deleted_queues WHERE expires_at <= $1', at);
  await db.query(
    `WITH removed AS (
       DELETE FROM queues WHERE sender_key IS NULL AND invite_expires_at <= $1
       RETURNING recipient_id, recipient_key
     )
     INSERT INTO deleted_queues(recipient_id, recipient_key, expires_at)
     SELECT recipient_id, recipient_key, $2 FROM removed
     ON CONFLICT(recipient_id) DO NOTHING`,
    [at[0], new Date(now + DELETED_QUEUE_TTL_MS)],
  );
}

export async function buildApp(
  db: Db,
  opts: { now?: () => number; rateMax?: number; queueCap?: number; pushSender?: PushSender } = {},
) {
  const now = opts.now ?? Date.now;
  const app = Fastify({ logger: false, bodyLimit: 384 * 1024, trustProxy: '127.0.0.1' }); // no request logs, so no IPs or queue IDs
  // Limit API routes only; static PWA files served by main.ts are not rate limited.
  // 300/min leaves room for the PWA's 2-second polling (two requests per poll) on a shared IP.
  const rateLimitConfig = { rateLimit: { max: opts.rateMax ?? 300, timeWindow: 60_000 } };
  await app.register(rateLimit, { global: false });
  app.addContentTypeParser('application/octet-stream', { parseAs: 'buffer' }, (_req, body, done) => done(null, body));
  app.setErrorHandler((e: { statusCode?: number }, _req, reply) => reply.code(e.statusCode ?? 500).send({ error: 'request_failed' }));

  async function authorize(
    req: FastifyRequest,
    column: 'recipient' | 'sender',
    id: string,
    allowDeletedRecipient = false,
  ) {
    let q = (await db.query(`SELECT recipient_id, ${column}_key AS key FROM queues WHERE ${column}_id = $1`, [id])).rows[0];
    if (!q && allowDeletedRecipient && column === 'recipient') {
      q = (await db.query(
        'SELECT recipient_id, recipient_key AS key FROM deleted_queues WHERE recipient_id = $1 AND expires_at > $2',
        [id, new Date(now())],
      )).rows[0];
    }
    const { 'x-ts': ts, 'x-nonce': nonce, 'x-sig': sig } = req.headers as Record<string, string | undefined>;
    if (!q?.key || !ts || !sig || !nonce || !/^[\w-]{16,64}$/.test(nonce) || !(Math.abs(now() - Number(ts)) <= SKEW_MS)) throw fail(401);
    const body = Buffer.isBuffer(req.body) ? req.body : Buffer.alloc(0);
    const publicKey = createPublicKey({ key: { kty: 'OKP', crv: 'Ed25519', x: q.key }, format: 'jwk' });
    if (!verify(null, signingInput(req.method, req.url, ts, nonce, body), publicKey, Buffer.from(sig, 'base64url'))) throw fail(401);
    const fresh = await db.query('INSERT INTO nonces VALUES($1,$2,$3) ON CONFLICT DO NOTHING RETURNING 1',
      [q.key, nonce, new Date(now() + 2 * SKEW_MS)]);
    if (!fresh.rows.length) throw fail(401);
    return q.recipient_id as string;
  }

  app.post<{ Body: { recipientKey: string; bindHash: string; bundle: string; ttlSeconds: number } }>('/queues', {
    config: rateLimitConfig,
    schema: { body: { type: 'object', required: ['recipientKey', 'bindHash', 'bundle', 'ttlSeconds'], properties: {
      recipientKey: key43, bindHash: key43, bundle: { type: 'string', maxLength: 16000 },
      ttlSeconds: { type: 'integer', minimum: 60, maximum: 86400 } } } },
  }, async (req, reply) => {
    const b = req.body;
    const recipientId = randomBytes(24).toString('base64url'), senderId = randomBytes(24).toString('base64url');
    await db.query('INSERT INTO queues VALUES($1,$2,$3,NULL,$4,$5,$6)', [recipientId, senderId, b.recipientKey,
      b.bindHash, Buffer.from(b.bundle, 'base64'), new Date(now() + b.ttlSeconds * 1000)]);
    return reply.code(201).send({ recipientId, senderId });
  });

  app.get<{ Params: { sid: string } }>('/queues/:sid/bundle', { config: rateLimitConfig }, async (req) => {
    const q = (await db.query('SELECT bundle FROM queues WHERE sender_id=$1 AND bind_hash=$2 AND sender_key IS NULL AND invite_expires_at>$3',
      [req.params.sid, sha256(String(req.headers['x-bind-token'] ?? '')), new Date(now())])).rows[0];
    if (!q) throw fail(404);
    return { bundle: Buffer.from(q.bundle).toString('base64') };
  });

  app.post<{ Params: { sid: string }; Body: { senderKey: string; bindToken: string } }>('/queues/:sid/key', {
    config: rateLimitConfig,
    schema: { body: { type: 'object', required: ['senderKey', 'bindToken'], properties: { senderKey: key43, bindToken: key43 } } },
  }, async (req, reply) => {
    // Binding is idempotent for the same sender key. This lets mobile clients safely
    // recover if the relay committed the bind but the response was lost before local state was saved.
    // A different sender key can never replace the first binding.
    const r = await db.query(`UPDATE queues SET sender_key=$1, bundle=NULL WHERE sender_id=$2 AND bind_hash=$3
      AND ((sender_key IS NULL AND invite_expires_at>$4) OR sender_key=$1) RETURNING 1`,
      [req.body.senderKey, req.params.sid, sha256(req.body.bindToken), new Date(now())]);
    if (!r.rows.length) throw fail(404);
    return reply.code(204).send();
  });

  app.post<{ Params: { sid: string } }>('/queues/:sid/messages', { config: rateLimitConfig }, async (req, reply) => {
    const rid = await authorize(req, 'sender', req.params.sid);
    if (!Buffer.isBuffer(req.body) || !req.body.length) throw fail(400);
    const bodyHash = sha256(req.body);
    // An exact retry must remain successful even when the queue is full. The mobile
    // sender persists ciphertext before POST and retries it after a lost response.
    const duplicate = await db.query(
      'SELECT 1 FROM messages WHERE recipient_id=$1 AND body_hash=$2 LIMIT 1',
      [rid, bodyHash],
    );
    if (duplicate.rows.length) return reply.code(202).send();

    const count = (await db.query('SELECT count(*)::int AS n FROM messages WHERE recipient_id=$1', [rid])).rows[0].n;
    if (count >= (opts.queueCap ?? 500)) throw fail(429);
    await db.query('INSERT INTO messages(recipient_id,body,body_hash,expires_at) VALUES($1,$2,$3,$4) ON CONFLICT DO NOTHING',
      [rid, req.body, bodyHash, new Date(now() + MESSAGE_TTL_MS)]);
    if (opts.pushSender) await notifyPush(opts.pushSender, rid);
    return reply.code(202).send();
  });

  async function notifyPush(pushSender: PushSender, recipientId: string): Promise<void> {
    const row = (await db.query('SELECT push_token FROM queues WHERE recipient_id=$1', [recipientId])).rows[0];
    const token = typeof row?.push_token === 'string' ? row.push_token : '';
    if (!token) return;
    // A push failure must never fail the message send. Remove tokens FCM no longer knows.
    void pushSender(token).then(async (result) => {
      if (result === 'invalid') {
        await db.query('UPDATE queues SET push_token=NULL WHERE recipient_id=$1 AND push_token=$2', [recipientId, token]);
      }
    }).catch(() => {});
  }

  app.post<{ Params: { rid: string } }>('/queues/:rid/push', { config: rateLimitConfig }, async (req, reply) => {
    const rid = await authorize(req, 'recipient', req.params.rid);
    const token = Buffer.isBuffer(req.body) ? req.body.toString('utf8').trim() : '';
    if (!/^[A-Za-z0-9:_-]{20,4096}$/.test(token)) throw fail(400);
    await db.query('UPDATE queues SET push_token=$1 WHERE recipient_id=$2', [token, rid]);
    return reply.code(204).send();
  });

  app.delete<{ Params: { rid: string } }>('/queues/:rid/push', { config: rateLimitConfig }, async (req, reply) => {
    const rid = await authorize(req, 'recipient', req.params.rid);
    await db.query('UPDATE queues SET push_token=NULL WHERE recipient_id=$1', [rid]);
    return reply.code(204).send();
  });

  app.get<{ Params: { rid: string } }>('/queues/:rid/messages', { config: rateLimitConfig }, async (req) => {
    const rid = await authorize(req, 'recipient', req.params.rid);
    const r = await db.query('SELECT id, body FROM messages WHERE recipient_id=$1 AND expires_at>$2 ORDER BY seq LIMIT 50', [rid, new Date(now())]);
    return { messages: r.rows.map((m) => ({ id: m.id, body: Buffer.from(m.body).toString('base64') })) };
  });

  app.delete<{ Params: { rid: string; id: string } }>('/queues/:rid/messages/:id', { config: rateLimitConfig }, async (req, reply) => {
    const rid = await authorize(req, 'recipient', req.params.rid);
    await db.query('DELETE FROM messages WHERE recipient_id=$1 AND id::text=$2', [rid, req.params.id]);
    return reply.code(204).send();
  });

  app.delete<{ Params: { rid: string } }>('/queues/:rid', { config: rateLimitConfig }, async (req, reply) => {
    const recipientId = await authorize(req, 'recipient', req.params.rid, true);
    await db.query(
      `WITH removed AS (
         DELETE FROM queues WHERE recipient_id = $1 RETURNING recipient_id, recipient_key
       )
       INSERT INTO deleted_queues(recipient_id, recipient_key, expires_at)
       SELECT recipient_id, recipient_key, $2 FROM removed
       ON CONFLICT(recipient_id) DO NOTHING`,
      [recipientId, new Date(now() + DELETED_QUEUE_TTL_MS)],
    );
    return reply.code(204).send();
  });
  return app;
}
