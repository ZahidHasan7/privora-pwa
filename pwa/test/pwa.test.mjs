import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtempSync, readFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import {
  RelaySigner,
  fromBase64Url,
  hkdfSha256,
  toBase64,
  toBase64Url,
  utf8,
} from '../crypto.js';
import {
  bindHash,
  bindToken,
  buildInviteCode,
  decryptBundle,
  encryptBundle,
  parseInvite,
} from '../relay.js';
import { initSignal } from '../signal.js';
import { ConversationEngine } from '../engine.js';

await initSignal(readFileSync(new URL('../vendor/signal_wasm_bg.wasm', import.meta.url)));

class MemoryStorage {
  constructor() {
    this.value = null;
  }
  async get() {
    return this.value ? structuredClone(this.value) : null;
  }
  async set(value) {
    this.value = structuredClone(value);
  }
  async clear() {
    this.value = null;
  }
}

const sleep = (ms) => new Promise((resolveSleep) => setTimeout(resolveSleep, ms));

test('WebCrypto HKDF matches the Node and Android invite key vectors', async () => {
  const ikm = Uint8Array.from({ length: 32 }, (_, index) => index);
  assert.equal(
    toBase64Url(await hkdfSha256(ikm, 'privora-invite-enc')),
    'jRZiys53YECljRS7O0w0maz3UlCp0Tj8zKbYnTbX6-k',
  );
  assert.equal(
    toBase64Url(await hkdfSha256(ikm, 'privora-invite-bind')),
    'pw8WEy6eKTu6SHfHKAtsaw9U9ZVRaz7rM7w-1kxPOQM',
  );
});

test('relay request signatures verify with the exported Ed25519 public key', async () => {
  const signer = await RelaySigner.generate();
  const method = 'POST';
  const path = '/queues/example/messages';
  const timestamp = '1765584000000';
  const nonce = '00112233445566778899aabbccddeeff';
  const body = utf8('ciphertext');
  const signature = await signer.sign(method, path, timestamp, nonce, body);
  const input = utf8([
    'privora-relay-v1',
    method,
    path,
    timestamp,
    nonce,
    toBase64Url(new Uint8Array(await crypto.subtle.digest('SHA-256', body))),
  ].join('\n'));
  const verifier = await crypto.subtle.importKey(
    'raw',
    fromBase64Url(signer.publicKeyBase64Url()),
    { name: 'Ed25519' },
    false,
    ['verify'],
  );
  assert.equal(
    await crypto.subtle.verify('Ed25519', verifier, fromBase64Url(signature), input),
    true,
  );
  const restored = await RelaySigner.restore(signer.exportPrivateKeyPkcs8(), signer.publicKeyBase64Url());
  assert.equal(await restored.sign(method, path, timestamp, nonce, body), signature);
});

test('relay signer works without WebCrypto Ed25519 and restores keys saved by older builds', async () => {
  const legacy = await crypto.subtle.generateKey({ name: 'Ed25519' }, true, ['sign', 'verify']);
  const legacyPkcs8 = toBase64(new Uint8Array(await crypto.subtle.exportKey('pkcs8', legacy.privateKey)));
  const legacyPublic = toBase64Url(new Uint8Array(await crypto.subtle.exportKey('raw', legacy.publicKey)));

  const subtle = crypto.subtle;
  const originalGenerateKey = subtle.generateKey.bind(subtle);
  const originalImportKey = subtle.importKey.bind(subtle);
  const originalSign = subtle.sign.bind(subtle);
  subtle.generateKey = () => {
    throw new Error('Ed25519 is not supported');
  };
  subtle.importKey = (format, keyData, algorithm, ...rest) => {
    if (algorithm === 'Ed25519' || algorithm?.name === 'Ed25519') throw new Error('Ed25519 is not supported');
    return originalImportKey(format, keyData, algorithm, ...rest);
  };
  subtle.sign = (algorithm, ...rest) => {
    if (algorithm === 'Ed25519' || algorithm?.name === 'Ed25519') throw new Error('Ed25519 is not supported');
    return originalSign(algorithm, ...rest);
  };
  try {
    const fresh = await RelaySigner.generate();
    const message = utf8('no webcrypto ed25519');
    const sig = await fresh.sign('POST', '/queues', '1', 'n', message);
    assert.match(sig, /^[A-Za-z0-9_-]{86}$/);

    const restoredLegacy = await RelaySigner.restore(legacyPkcs8, legacyPublic);
    assert.equal(restoredLegacy.publicKeyBase64Url(), legacyPublic);
    assert.equal((await restoredLegacy.sign('POST', '/queues', '1', 'n', message)).length, 86);

    await assert.rejects(RelaySigner.restore(legacyPkcs8, fresh.publicKeyBase64Url()), /does not match/);
  } finally {
    subtle.generateKey = originalGenerateKey;
    subtle.importKey = originalImportKey;
    subtle.sign = originalSign;
  }
});

test('invite envelope round trips and rejects a changed identity hash', async () => {
  const secret = toBase64Url(Uint8Array.from({ length: 32 }, (_, index) => index + 1));
  const fields = ['one', 'two', 'three', 'aW5pdGlhbC1rZXk=', 'five', 'six'];
  const sealed = await encryptBundle(fields, secret);
  const code = await buildInviteCode('https://relay.example.test/', 'A'.repeat(32), secret, fields);
  const invite = parseInvite('INVITE ' + code);
  assert.equal(invite.relayUrl, 'https://relay.example.test');
  assert.equal(invite.senderId, 'A'.repeat(32));
  assert.equal(invite.secret, secret);
  assert.equal(await bindToken(secret), await bindToken(invite.secret));
  assert.equal((await bindHash(secret)).length, 43);
  assert.deepEqual(await decryptBundle(sealed, secret, invite.identityHash), fields);

  const wrongHash = await (async () => {
    const other = await buildInviteCode('https://relay.example.test', 'B'.repeat(32), secret, ['x', 'y', 'z', 'b3RoZXIta2V5', 'k', 's']);
    return parseInvite(other).identityHash;
  })();
  await assert.rejects(decryptBundle(sealed, secret, wrongHash), /Identity key does not match/);
  assert.throws(() => parseInvite('not valid!!'), /unsupported characters/);
});

test('two PWA devices pair, chat, verify, restart and close through the relay', { timeout: 120_000 }, async (t) => {
  const cwd = mkdtempSync(join(tmpdir(), 'privora-pwa-'));
  const port = '8099';
  const relay = spawn('node', [resolve('../relay/dist/src/main.js')], {
    cwd,
    env: { ...process.env, DATABASE_URL: '', PORT: port },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  relay.out = '';
  relay.stdout.on('data', (data) => (relay.out += data));
  relay.stderr.on('data', (data) => (relay.out += data));
  t.after(() => relay.kill());

  const base = `http://127.0.0.1:${port}`;
  let ready = false;
  for (let i = 0; i < 100 && !ready; i += 1) {
    try {
      await fetch(base);
      ready = true;
    } catch {
      await sleep(100);
    }
  }
  assert.ok(ready, `relay did not start:\n${relay.out}`);

  const storageA = new MemoryStorage();
  const storageB = new MemoryStorage();
  let engineA = new ConversationEngine({ storage: storageA });
  let engineB = new ConversationEngine({ storage: storageB });

  const inviteCode = await engineA.createInvitation(base);
  assert.match(inviteCode, /^INVITE [A-Za-z0-9_-]+$/);
  await engineB.joinInvitation(inviteCode);

  const pollUntil = async (engine, predicate, label) => {
    for (let i = 0; i < 40; i += 1) {
      await engine.pollOnce();
      if (predicate(engine.state)) return;
      await sleep(100);
    }
    assert.fail(`timeout waiting for ${label}; state=${JSON.stringify(engine.state?.messages)}`);
  };

  await pollUntil(engineA, (state) => state?.isConnected === true, 'inviter connected');
  await pollUntil(engineB, (state) => state?.isConnected === true, 'joiner connected');

  // Safety numbers agree, and both identity keys were exchanged.
  const safetyA = await engineA.safetyNumber();
  const safetyB = await engineB.safetyNumber();
  assert.match(safetyA, /^\d{60}$/);
  assert.equal(safetyA, safetyB);

  await engineA.sendText('hello from the inviter');
  await pollUntil(engineB, (state) => state?.messages.some((message) => message.text === 'hello from the inviter'), 'first message');
  assert.equal(engineB.state.messages.find((message) => message.text === 'hello from the inviter').outgoing, false);

  // Simulate a phone reload: drop in-memory engines and restore from saved state.
  engineA = new ConversationEngine({ storage: storageA });
  engineB = new ConversationEngine({ storage: storageB });
  await engineA.init();
  await engineB.init();
  await engineB.sendText('reply after reload');
  await pollUntil(engineA, (state) => state?.messages.some((message) => message.text === 'reply after reload'), 'reply after reload');
  assert.equal(await engineA.safetyNumber(), safetyB);

  // Joiner ends the conversation; inviter receives close and clears local state.
  await engineB.endConversation();
  assert.equal(engineB.state, null);
  await pollUntil(engineA, (state) => state === null, 'inviter sees closed conversation');
});
