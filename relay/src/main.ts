import pg from 'pg';
import { PGlite } from '@electric-sql/pglite';
import fastifyStatic from '@fastify/static';
import { existsSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { buildApp, Db, purge, SCHEMA } from './app.js';
import { createFcmSenderFromEnv } from './push.js';

// Without DATABASE_URL an embedded PostgreSQL stores data in ./relay-data.
const db: Db = process.env.DATABASE_URL ? new pg.Pool({ connectionString: process.env.DATABASE_URL }) : (new PGlite('./relay-data') as unknown as Db);
for (const sql of SCHEMA) await db.query(sql);
const pushSender = createFcmSenderFromEnv();
if (!pushSender) console.log('FCM push notifications are off: FIREBASE_SERVICE_ACCOUNT is not set');
const app = await buildApp(db, { pushSender: pushSender ?? undefined, giphyKey: process.env.GIPHY_API_KEY });
if (!process.env.GIPHY_API_KEY) console.log('GIF search is off: GIPHY_API_KEY is not set');
setInterval(() => purge(db, Date.now()).catch(() => console.error('purge failed')), 60_000);

// Serve the installable web app from the same origin as the relay API.
const here = path.dirname(fileURLToPath(import.meta.url));
const pwaRoot = path.resolve(here, '../../../pwa');
if (existsSync(path.join(pwaRoot, 'index.html'))) {
  await app.register(fastifyStatic, {
    root: pwaRoot,
    prefix: '/',
    cacheControl: false,
    setHeaders(res, filePath) {
      if (filePath.endsWith('.webmanifest')) res.setHeader('content-type', 'application/manifest+json');
      if (filePath.endsWith('.wasm')) res.setHeader('content-type', 'application/wasm');
      res.setHeader('cache-control', /\/(sw\.js|index\.html|[^/]*\.webmanifest)$/.test(filePath) ? 'no-cache' : 'public, max-age=3600');
    },
  });
} else {
  console.log('PWA folder not found; serving relay API only');
}

// Plain HTTP on loopback: a TLS-terminating proxy or tunnel must sit in front for remote use.
    await app.listen({ host: process.env.HOST ?? '127.0.0.1', port: Number(process.env.PORT ?? 8080) });
console.log('relay ready');
