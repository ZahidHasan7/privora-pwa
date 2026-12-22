import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { generateKeyPairSync, randomBytes, sign, hkdfSync, createCipheriv, createDecipheriv } from 'node:crypto';
import pg from 'pg';
import * as S from '@signalapp/libsignal-client';
import { Device } from './device.mjs';
import { sha256, signingInput } from '../relay/dist/src/app.js';

const BASE = 'http://127.0.0.1:8098', db = new pg.Pool({ connectionString: process.env.DATABASE_URL });
let relay;
before(async () => {
  await db.query('DROP TABLE IF EXISTS messages, queues, nonces');
  relay = spawn('node', ['../relay/dist/src/main.js'], { env: { ...process.env, PORT: '8098' }, stdio: 'inherit' });
  for (let i = 0; i < 50; i++) { try { await fetch(BASE); return; } catch { await new Promise((r) => setTimeout(r, 100)); } }
  throw new Error('relay did not start');
});
after(async () => { relay.kill(); await db.end(); });

const keys = () => { const k = generateKeyPairSync('ed25519'); return { priv: k.privateKey, pub: k.publicKey.export({ format: 'jwk' }).x }; };
const derive = (secret, label) => Buffer.from(hkdfSync('sha256', secret, '', label, 32));
async function call(method, url, { signer, body, json, token, expect = 200 } = {}) {
  const headers = token ? { 'x-bind-token': token } : {};
  if (json) headers['content-type'] = 'application/json';
  if (signer) {
    const ts = String(Date.now()), nonce = randomBytes(16).toString('hex');
    Object.assign(headers, { 'x-ts': ts, 'x-nonce': nonce, 'x-sig': sign(null, signingInput(method, url, ts, nonce, body ?? Buffer.alloc(0)), signer.priv).toString('base64url') });
    if (body) headers['content-type'] = 'application/octet-stream';
  }
  const res = await fetch(BASE + url, { method, headers, body: json ? JSON.stringify(json) : body });
  assert.equal(res.status, expect, `${method} ${url}`);
  return res.headers.get('content-type')?.includes('json') ? res.json() : null;
}
async function invite(owner, bundle) {
  const secret = randomBytes(32), iv = randomBytes(12), owns = keys();
  const c = createCipheriv('aes-256-gcm', derive(secret, 'privora-invite-enc'), iv);
  const sealed = Buffer.concat([iv, c.update(JSON.stringify(bundle)), c.final(), c.getAuthTag()]);
  const q = await call('POST', '/queues', { expect: 201, json: { recipientKey: owns.pub, bindHash: sha256(derive(secret, 'privora-invite-bind').toString('base64url')), bundle: sealed.toString('base64'), ttlSeconds: 600 } });
  return { ...q, secret, owns };
}
async function join(inv) {
  const token = derive(inv.secret, 'privora-invite-bind').toString('base64url'), me = keys();
  const sealed = Buffer.from((await call('GET', `/queues/${inv.senderId}/bundle`, { token })).bundle, 'base64');
  const d = createDecipheriv('aes-256-gcm', derive(inv.secret, 'privora-invite-enc'), sealed.subarray(0, 12));
  d.setAuthTag(sealed.subarray(-16));
  const bundle = JSON.parse(Buffer.concat([d.update(sealed.subarray(12, -16)), d.final()]));
  await call('POST', `/queues/${inv.senderId}/key`, { expect: 204, json: { senderKey: me.pub, bindToken: token } });
  return { bundle, me };
}
async function deliver(queue, sender, wire) {
  await call('POST', `/queues/${queue.senderId}/messages`, { signer: sender, body: wire, expect: 202 });
  const { rows } = await db.query('SELECT body FROM messages');
  const { messages: [m] } = await call('GET', `/queues/${queue.recipientId}/messages`, { signer: queue.owns });
  await call('DELETE', `/queues/${queue.recipientId}/messages/${m.id}`, { signer: queue.owns, expect: 204 });
  return { got: Buffer.from(m.body, 'base64'), stored: Buffer.concat(rows.map((r) => r.body)) };
}

test('two devices talk through the relay; database never holds the plaintext', async () => {
  let alice = new Device('alice'), bob = new Device('bob');
  const toBob = await invite(bob, bob.bundle());
  const a = await join(toBob);
  await alice.accept(bob, a.bundle);

  const toAlice = await invite(alice, []);
  const first = await deliver(toBob, a.me, await alice.encrypt(bob, JSON.stringify({ text: 'CANARY-hello', reply: [toAlice.senderId, toAlice.secret.toString('base64')] })));
  assert.equal(first.got[0], S.CiphertextMessageType.PreKey);
  assert.ok(!first.stored.includes('CANARY'));
  const opened = JSON.parse(await bob.decrypt(alice, first.got));
  assert.equal(opened.text, 'CANARY-hello');
  const b = await join({ senderId: opened.reply[0], secret: Buffer.from(opened.reply[1], 'base64') });

  bob = bob.restart();
  const back = await deliver(toAlice, b.me, await bob.encrypt(alice, 'CANARY-reply'));
  assert.ok(!back.stored.includes('CANARY'));
  alice = alice.restart();
  assert.equal(await alice.decrypt(bob, back.got), 'CANARY-reply');
  const next = await alice.encrypt(bob, 'after restart');
  assert.equal(next[0], S.CiphertextMessageType.Whisper);
  assert.equal(await bob.decrypt(alice, next), 'after restart');

  const safety = (x, y) => S.Fingerprint.new(5200, 2, Buffer.from(x.name), x.key.publicKey, Buffer.from(y.name), y.key.publicKey).displayableFingerprint().toString();
  assert.equal(safety(alice, bob), safety(bob, alice));
});

test('rejects tampering, replay and a changed identity key', async () => {
  const alice = new Device('alice'), bob = new Device('bob');
  await alice.accept(bob, bob.bundle());
  const wire = await alice.encrypt(bob, 'one');
  const bad = Buffer.from(wire); bad[bad.length - 1] ^= 1;
  await assert.rejects(bob.decrypt(alice, bad));
  assert.equal(await bob.decrypt(alice, wire), 'one');
  await assert.rejects(bob.decrypt(alice, wire));
  const impostor = new Device('alice');
  await impostor.accept(bob, bob.bundle());
  await assert.rejects(impostor.encrypt(bob, 'it is me').then((w) => bob.decrypt(impostor, w)), (e) => e.code === S.ErrorCode.UntrustedIdentity || /identity changed|untrusted/i.test(e.message));
});
