import { createInterface } from 'node:readline';
import { Writable } from 'node:stream';
import { createCipheriv, createDecipheriv, createPrivateKey, generateKeyPairSync, hkdfSync, randomBytes, scryptSync, sign } from 'node:crypto';
import { existsSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import * as S from '@signalapp/libsignal-client';
import { sha256, signingInput } from '../relay/dist/src/app.js';
import { Device } from './device.mjs';

const die = (m) => { console.log(m); process.exit(1); };
const [profile, cmd, code] = process.argv.slice(2);
if (!/^[\w-]+$/.test(profile ?? '') || !['invite', 'join', 'open'].includes(cmd) || (cmd === 'join' && !code)) die('usage: node chat.mjs <name> invite | join <code> | open');
const file = `${profile}.privora`, exists = existsSync(file);
if (cmd === 'open' && !exists) die('No saved chat with that name.');
if (cmd !== 'open' && exists) die(`${file} already exists. Use "open", or delete it to start over.`);

async function askPass() {
  if (process.env.PRIVORA_PASS) return process.env.PRIVORA_PASS;
  process.stdout.write('Passphrase (8+ characters): ');
  const rl = createInterface({ input: process.stdin, output: new Writable({ write: (c, e, cb) => cb() }), terminal: true });
  const answer = await new Promise((r) => rl.question('', r));
  rl.close(); process.stdout.write('\n'); return answer;
}
const pass = await askPass();
if (pass.length < 8) die('Passphrase too short.');
const raw = exists ? readFileSync(file) : null;
const salt = raw ? raw.subarray(0, 16) : randomBytes(16);
const key = scryptSync(pass, salt, 32, { N: 32768, maxmem: 64 * 1024 * 1024 });
let st, dev, peer;

function save() {
  st.kv = [...dev.kv].map(([k, v]) => [k, Buffer.from(v).toString('base64')]);
  const iv = randomBytes(12), c = createCipheriv('aes-256-gcm', key, iv);
  const data = Buffer.concat([c.update(JSON.stringify(st)), c.final()]);
  writeFileSync(`${file}.tmp`, Buffer.concat([salt, iv, data, c.getAuthTag()]), { mode: 0o600 });
  renameSync(`${file}.tmp`, file);
}
function open(box, k) {
  const d = createDecipheriv('aes-256-gcm', k, box.subarray(0, 12));
  d.setAuthTag(box.subarray(-16));
  return Buffer.concat([d.update(box.subarray(12, -16)), d.final()]);
}
const derive = (secret, label) => Buffer.from(hkdfSync('sha256', Buffer.from(secret, 'base64url'), '', label, 32));
const bindToken = (secret) => derive(secret, 'privora-invite-bind').toString('base64url');
function keys() {
  const k = generateKeyPairSync('ed25519');
  return { priv: k.privateKey.export({ type: 'pkcs8', format: 'der' }).toString('base64'), pub: k.publicKey.export({ format: 'jwk' }).x };
}
async function call(method, path, { signer, body, json, token } = {}) {
  const headers = token ? { 'x-bind-token': token } : {};
  if (json) headers['content-type'] = 'application/json';
  if (body) headers['content-type'] = 'application/octet-stream';
  if (signer) {
    const ts = String(Date.now()), nonce = randomBytes(16).toString('hex');
    const priv = createPrivateKey({ key: Buffer.from(signer, 'base64'), format: 'der', type: 'pkcs8' });
    Object.assign(headers, { 'x-ts': ts, 'x-nonce': nonce, 'x-sig': sign(null, signingInput(method, path, ts, nonce, body ?? Buffer.alloc(0)), priv).toString('base64url') });
  }
  const res = await fetch(st.relay + path, { method, headers, body: json ? JSON.stringify(json) : body });
  if (!res.ok) throw new Error(`relay returned ${res.status}`);
  return res.headers.get('content-type')?.includes('json') ? res.json() : null;
}
async function newInbox(bundle) {
  const secret = randomBytes(32).toString('base64url'), me = keys(), iv = randomBytes(12);
  const c = createCipheriv('aes-256-gcm', derive(secret, 'privora-invite-enc'), iv);
  const sealed = Buffer.concat([iv, c.update(JSON.stringify(bundle)), c.final(), c.getAuthTag()]);
  const q = await call('POST', '/queues', { json: { recipientKey: me.pub, bindHash: sha256(bindToken(secret)), bundle: sealed.toString('base64'), ttlSeconds: 86400 } });
  return { ...q, secret, priv: me.priv };
}
async function bind(senderId, secret) {
  const me = keys();
  await call('POST', `/queues/${senderId}/key`, { json: { senderKey: me.pub, bindToken: bindToken(secret) } });
  return { senderId, priv: me.priv };
}
async function flush() {
  while (st.out && st.outbox.length) {
    await call('POST', `/queues/${st.out.senderId}/messages`, { signer: st.out.priv, body: Buffer.from(st.outbox[0], 'base64') });
    st.outbox.shift(); save();
  }
}
async function send(payload) {
  const json = JSON.stringify(payload);
  const wire = await dev.encrypt(peer, json + ' '.repeat(256 - (Buffer.byteLength(json) % 256))); // hide exact length
  st.outbox.push(wire.toString('base64')); save(); // ratchet state is stored before anything leaves
  await flush();
}
const clean = (s) => String(s).replace(/[\x00-\x1f\x7f-\x9f]/g, ''); // no terminal escape codes
async function poll() {
  await flush();
  const { messages } = await call('GET', `/queues/${st.in.recipientId}/messages`, { signer: st.in.priv });
  for (const m of messages) {
    try {
      const msg = JSON.parse(await dev.decrypt(peer, Buffer.from(m.body, 'base64')));
      if (msg.reply && !st.out) st.pending = msg.reply;
      if (msg.hello) console.log('* contact connected');
      if (msg.text !== undefined) console.log('> ' + clean(msg.text));
    } catch (e) { console.log('! rejected a message: ' + e.message); }
    save();
    await call('DELETE', `/queues/${st.in.recipientId}/messages/${m.id}`, { signer: st.in.priv });
  }
  if (st.pending && !st.out) {
    st.out = await bind(st.pending.s, st.pending.k); st.pending = null; save();
    console.log('* contact connected');
    await send({ hello: 1 });
  }
}

if (raw) {
  try { st = JSON.parse(open(raw.subarray(16), key)); } catch { die('Wrong passphrase or damaged file.'); }
  dev = new Device(st.me, st.kv.map(([k, v]) => [k, new Uint8Array(Buffer.from(v, 'base64'))]));
} else {
  const me = cmd === 'invite' ? 'inviter' : 'joiner';
  dev = new Device(me);
  st = { me, peer: me === 'inviter' ? 'joiner' : 'inviter', outbox: [] };
}
peer = { address: S.ProtocolAddress.new(st.peer, 1) };

if (cmd === 'invite') {
  st.relay = new URL(process.env.RELAY ?? 'http://127.0.0.1:8080').origin;
  const bundle = dev.bundle();
  st.in = await newInbox(bundle);
  save();
  const invite = { r: st.relay, s: st.in.senderId, k: st.in.secret, h: sha256(Buffer.from(bundle[3], 'base64')) };
  console.log('Send this one-time code privately (valid 24 h):\nINVITE ' + Buffer.from(JSON.stringify(invite)).toString('base64url'));
}
if (cmd === 'join') {
  const inv = JSON.parse(Buffer.from(code, 'base64url'));
  st.relay = new URL(inv.r).origin;
  const { bundle } = await call('GET', `/queues/${inv.s}/bundle`, { token: bindToken(inv.k) });
  const fields = JSON.parse(open(Buffer.from(bundle, 'base64'), derive(inv.k, 'privora-invite-enc')));
  if (sha256(Buffer.from(fields[3], 'base64')) !== inv.h) die('Identity key does not match the invite. Stop.');
  await dev.accept(peer, fields);
  st.in = await newInbox([]);
  st.out = await bind(inv.s, inv.k);
  await send({ reply: { s: st.in.senderId, k: st.in.secret } });
}
if (!/^http:\/\/(127\.0\.0\.1|localhost)|^https:/.test(st.relay)) console.log('! Relay is not using HTTPS.');
console.log('Type to send. /verify shows the safety number, /quit exits.');

let chain = Promise.resolve(), lastError = '';
const run = (fn) => (chain = chain.then(fn).then(() => { lastError = ''; }, (e) => { if (e.message !== lastError) console.log('! ' + (lastError = e.message)); }));
createInterface({ input: process.stdin }).on('line', (line) => run(async () => {
  if (line === '/quit') process.exit(0);
  if (line === '/verify') {
    const theirs = dev.kv.get('id:' + st.peer);
    if (!theirs) return console.log('* not connected yet');
    return console.log('SAFETY ' + S.Fingerprint.new(5200, 2, Buffer.from(st.me), dev.key.publicKey, Buffer.from(st.peer), S.PublicKey.deserialize(theirs)).displayableFingerprint().toString());
  }
  if (!st.out) return console.log('* not connected yet, message not sent');
  if (line) await send({ text: line });
}));
const tick = () => run(poll).then(() => setTimeout(tick, Number(process.env.POLL_MS ?? 2000)));
tick();
