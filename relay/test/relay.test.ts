import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createVerify, generateKeyPairSync, randomBytes, sign, KeyObject } from 'node:crypto';
import pg from 'pg';
import { PGlite } from '@electric-sql/pglite';
import { buildApp, purge, SCHEMA, sha256, signingInput, Db } from '../src/app.js';
import { createFcmSender } from '../src/push.js';

const pool = process.env.DATABASE_URL ? new pg.Pool({ connectionString: process.env.DATABASE_URL }) : null;
const db: Db = pool ?? (new PGlite() as unknown as Db);
for (const sql of SCHEMA) await db.query(sql);
test.after(async () => { await pool?.end(); });

const keys = () => { const k = generateKeyPairSync('ed25519'); return { priv: k.privateKey, pub: k.publicKey.export({ format: 'jwk' }).x! }; };
function signed(method: 'GET' | 'POST' | 'DELETE', url: string, priv: KeyObject, body = Buffer.alloc(0), ts = Date.now()) {
  const nonce = randomBytes(16).toString('base64url');
  const headers: Record<string, string> = { 'x-ts': String(ts), 'x-nonce': nonce,
    'x-sig': sign(null, signingInput(method, url, String(ts), nonce, body), priv).toString('base64url') };
  if (body.length) headers['content-type'] = 'application/octet-stream';
  return { method, url, headers, payload: body.length ? body : undefined };
}
async function setup(opts: Parameters<typeof buildApp>[1] = {}) {
  const app = await buildApp(db, opts);
  const recipient = keys(), sender = keys(), bindToken = randomBytes(32).toString('base64url');
  const q = (await app.inject({ method: 'POST', url: '/queues', payload: { recipientKey: recipient.pub,
    bindHash: sha256(bindToken), bundle: Buffer.from('opaque').toString('base64'), ttlSeconds: 600 } })).json();
  const bind = (token = bindToken) => app.inject({ method: 'POST', url: `/queues/${q.senderId}/key`, payload: { senderKey: sender.pub, bindToken: token } });
  const inbox = `/queues/${q.recipientId}/messages`, outbox = `/queues/${q.senderId}/messages`;
  const send = (text: string) => app.inject(signed('POST', outbox, sender.priv, Buffer.from(text)));
  const read = async () => (await app.inject(signed('GET', inbox, recipient.priv))).json().messages;
  return { app, q, recipient, sender, bindToken, bind, inbox, outbox, send, read };
}

test('invite, bind, send, fetch, acknowledge', async () => {
  const s = await setup();
  const bundle = () => s.app.inject({ url: `/queues/${s.q.senderId}/bundle`, headers: { 'x-bind-token': s.bindToken } });
  assert.equal((await bundle()).statusCode, 200);
  assert.equal((await s.bind()).statusCode, 204);
  assert.equal((await bundle()).statusCode, 404);
  assert.equal((await s.send('ciphertext-1')).statusCode, 202);
  const [m] = await s.read();
  assert.equal(Buffer.from(m.body, 'base64').toString(), 'ciphertext-1');
  assert.equal((await s.app.inject(signed('DELETE', `${s.inbox}/${m.id}`, s.recipient.priv))).statusCode, 204);
  assert.deepEqual(await s.read(), []);
});
test('invite bind is idempotent for the same key and rejects a different key or token', async () => {
  const s = await setup();
  assert.equal((await s.bind(randomBytes(32).toString('base64url'))).statusCode, 404);
  assert.equal((await s.bind()).statusCode, 204);
  assert.equal((await s.bind()).statusCode, 204);
  const other = keys();
  const conflict = await s.app.inject({ method: 'POST', url: `/queues/${s.q.senderId}/key`, payload: { senderKey: other.pub, bindToken: s.bindToken } });
  assert.equal(conflict.statusCode, 404);
});
test('rejects replayed, tampered, stale and wrong-key requests', async () => {
  const s = await setup(); await s.bind();
  const req = signed('POST', s.outbox, s.sender.priv, Buffer.from('abc'));
  assert.equal((await s.app.inject(req)).statusCode, 202);
  assert.equal((await s.app.inject(req)).statusCode, 401);
  const altered = { ...signed('POST', s.outbox, s.sender.priv, Buffer.from('abc')), payload: Buffer.from('abd') };
  assert.equal((await s.app.inject(altered)).statusCode, 401);
  assert.equal((await s.app.inject(signed('GET', s.inbox, s.recipient.priv, Buffer.alloc(0), Date.now() - 600_000))).statusCode, 401);
  assert.equal((await s.app.inject(signed('GET', s.inbox, s.sender.priv))).statusCode, 401);
});
test('deduplicates, caps the queue and limits size', async () => {
  const s = await setup({ queueCap: 2 }); await s.bind();
  await s.send('same'); await s.send('same');
  assert.equal((await s.read()).length, 1);
  await s.send('second');
  assert.equal((await s.send('third')).statusCode, 429);
  // Retry of an already accepted packet must succeed despite the full queue.
  assert.equal((await s.send('same')).statusCode, 202);
  assert.equal((await s.read()).length, 2);
  assert.equal((await s.send('x'.repeat(400_000))).statusCode, 413);
});
test('expired messages are hidden and purged; queue deletion cascades', async () => {
  let clock = Date.now();
  const s = await setup({ now: () => clock }); await s.bind(); await s.send('old');
  clock += 8 * 86_400_000;
  const res = await s.app.inject(signed('GET', s.inbox, s.recipient.priv, Buffer.alloc(0), clock));
  assert.deepEqual(res.json().messages, []);
  await purge(db, clock);
  assert.equal((await db.query('SELECT count(*)::int AS n FROM messages')).rows[0].n, 0);
  assert.equal((await s.app.inject(signed('DELETE', `/queues/${s.q.recipientId}`, s.recipient.priv, Buffer.alloc(0), clock))).statusCode, 204);
  assert.equal((await db.query('SELECT 1 FROM queues WHERE recipient_id=$1', [s.q.recipientId])).rows.length, 0);
  // A client may be killed after the relay deletes its queue but before it clears
  // local state. A retained signed tombstone makes that retry safe and idempotent.
  assert.equal((await s.app.inject(signed('DELETE', `/queues/${s.q.recipientId}`, s.recipient.priv, Buffer.alloc(0), clock))).statusCode, 204);
  assert.equal((await s.app.inject(signed('DELETE', `/queues/${s.q.recipientId}`, s.sender.priv, Buffer.alloc(0), clock))).statusCode, 401);
});
test('purged invitation queues retain an authenticated deletion tombstone', async () => {
  let clock = Date.now();
  const s = await setup({ now: () => clock });
  clock += 11 * 60_000;
  await purge(db, clock);
  assert.equal((await db.query('SELECT 1 FROM queues WHERE recipient_id=$1', [s.q.recipientId])).rows.length, 0);
  const retryDelete = await s.app.inject(
    signed('DELETE', `/queues/${s.q.recipientId}`, s.recipient.priv, Buffer.alloc(0), clock),
  );
  assert.equal(retryDelete.statusCode, 204);
});

test('push token is signed, saved and used for new messages only', async () => {
  const pushes: string[] = [];
  const s = await setup({
    pushSender: async (token) => {
      pushes.push(token);
      return token === 'bad-token-0000000000' ? 'invalid' : 'sent';
    },
  });
  await s.bind();
  const pushUrl = `/queues/${s.q.recipientId}/push`;
  const token = 'fcm-token:abcDEF1234567890-xyz';
  assert.equal((await s.app.inject(signed('POST', pushUrl, s.recipient.priv, Buffer.from('short')))).statusCode, 400);
  assert.equal((await s.app.inject(signed('POST', pushUrl, s.sender.priv, Buffer.from(token)))).statusCode, 401);
  assert.equal((await s.app.inject(signed('POST', pushUrl, s.recipient.priv, Buffer.from(token)))).statusCode, 204);
  await s.send('ciphertext-1');
  await new Promise((resolve) => setTimeout(resolve, 20));
  assert.deepEqual(pushes, [token]);
  // An exact retry must not notify again.
  await s.send('ciphertext-1');
  await new Promise((resolve) => setTimeout(resolve, 20));
  assert.deepEqual(pushes, [token]);
  // Remove the token with a signed request; later messages do not notify.
  assert.equal((await s.app.inject(signed('DELETE', pushUrl, s.recipient.priv))).statusCode, 204);
  await s.send('ciphertext-2');
  await new Promise((resolve) => setTimeout(resolve, 20));
  assert.deepEqual(pushes, [token]);
  // A token FCM rejects is cleared from the queue.
  const bad = 'bad-token-0000000000';
  assert.equal((await s.app.inject(signed('POST', pushUrl, s.recipient.priv, Buffer.from(bad)))).statusCode, 204);
  await s.send('ciphertext-3');
  await new Promise((resolve) => setTimeout(resolve, 20));
  assert.deepEqual(pushes, [token, bad]);
  const row = (await db.query('SELECT push_token FROM queues WHERE recipient_id=$1', [s.q.recipientId])).rows[0];
  assert.equal(row.push_token, null);
});

test('FCM sender signs the token request and sends only generic notification data', async () => {
  const rsa = generateKeyPairSync('rsa', { modulusLength: 2048 });
  const privateKey = rsa.privateKey.export({ type: 'pkcs8', format: 'pem' }).toString();
  const calls: { url: string; headers: Record<string, string>; body: string }[] = [];
  const fakeFetch = (async (url: string | URL | Request, init?: RequestInit) => {
    const call = {
      url: String(url),
      headers: (init?.headers ?? {}) as Record<string, string>,
      body: String(init?.body ?? ''),
    };
    calls.push(call);
    if (call.url === 'https://oauth2.googleapis.com/token') {
      return new Response(JSON.stringify({ access_token: 'access-123', expires_in: 3600 }), { status: 200 });
    }
    if (call.body.includes('"token":"dead-token"')) return new Response('NOT_FOUND', { status: 404 });
    return new Response(JSON.stringify({ name: 'projects/privora-test/messages/1' }), { status: 200 });
  }) as typeof fetch;
  const send = createFcmSender({
    client_email: 'svc@example.iam.gserviceaccount.com',
    private_key: privateKey,
    project_id: 'privora-test',
  }, fakeFetch);
  assert.equal(await send('device-token-1'), 'sent');
  assert.equal(await send('device-token-2'), 'sent');
  assert.equal(calls.filter((call) => call.url.includes('oauth2')).length, 1);
  const fcm = calls[1];
  assert.match(fcm.url, /projects\/privora-test\/messages:send$/);
  assert.equal(fcm.headers.authorization, 'Bearer access-123');
  const payload = JSON.parse(fcm.body);
  assert.equal(payload.message.token, 'device-token-1');
  assert.equal(payload.message.notification.title, 'PRIVORA');
  assert.equal(payload.message.notification.body, 'You have a new encrypted message.');
  assert.equal(payload.message.android.notification.channel_id, 'privora_messages');
  assert.deepEqual(Object.keys(payload.message).sort(), ['android', 'notification', 'token']);
  const assertion = new URLSearchParams(calls[0].body).get('assertion')!;
  const [header, claims, signature] = assertion.split('.');
  const verifier = createVerify('RSA-SHA256');
  verifier.update(`${header}.${claims}`);
  assert.equal(verifier.verify(rsa.publicKey, Buffer.from(signature, 'base64url')), true);
  assert.equal(await send('dead-token'), 'invalid');
});

test('rate limit applies', async () => {
  const app = await buildApp(db, { rateMax: 2 });
  const codes: number[] = [];
  for (let i = 0; i < 3; i++) codes.push((await app.inject({ url: '/queues/none/bundle' })).statusCode);
  assert.deepEqual(codes, [404, 404, 429]);
});
