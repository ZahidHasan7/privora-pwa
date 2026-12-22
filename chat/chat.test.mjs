import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
test('chat clients connect, verify, deliver offline and survive restart', { timeout: 90000 }, async (t) => {
  const cwd = mkdtempSync(join(tmpdir(), 'pv-')), kids = [];
  t.after(() => kids.forEach((k) => k.kill()));
  const env = { ...process.env, DATABASE_URL: '', PORT: '8097', RELAY: 'http://127.0.0.1:8097', PRIVORA_PASS: 'test-passphrase', POLL_MS: '700' };
  const start = (script, ...args) => { const p = spawn('node', [resolve(script), ...args], { cwd, env }); p.out = ''; p.stdout.on('data', (d) => (p.out += d)); p.stderr.on('data', (d) => (p.out += d)); kids.push(p); return p; };
  const see = async (p, re) => { for (let i = 0; i < 200; i++) { const m = p.out.match(re); if (m) return m; await sleep(100); } assert.fail(`missing ${re} in:\n${p.out}`); };
  const say = (p, line) => p.stdin.write(line + '\n');
  start('../relay/dist/src/main.js');
  for (let i = 0; i < 300; i++) { try { await fetch(env.RELAY); break; } catch { await sleep(100); } }

  const alice = start('chat.mjs', 'alice', 'invite');
  let bob = start('chat.mjs', 'bob', 'join', (await see(alice, /INVITE (\S+)/))[1]);
  await see(alice, /contact connected/); await see(bob, /contact connected/);
  say(alice, 'hello bob'); await see(bob, /> hello bob/);
  say(bob, 'hi alice'); await see(alice, /> hi alice/);
  say(alice, '/verify'); say(bob, '/verify');
  assert.equal((await see(alice, /SAFETY (\d+)/))[1], (await see(bob, /SAFETY (\d+)/))[1]);
  say(bob, '/quit'); await sleep(1000);
  say(alice, 'while you were away'); await sleep(1000);
  bob = start('chat.mjs', 'bob', 'open'); await see(bob, /> while you were away/);
  say(bob, 'got it'); await see(alice, /> got it/);
});
