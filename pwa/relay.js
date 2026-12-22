// Relay client and invitation envelope used by the existing PRIVORA protocol.

import {
  aesGcmDecrypt,
  aesGcmEncrypt,
  concatBytes,
  fromBase64,
  fromBase64Url,
  fromUtf8,
  hkdfSha256,
  randomBytes,
  sha256Base64Url,
  toBase64,
  toBase64Url,
  utf8,
} from './crypto.js';

const RELAY_ID_PATTERN = /^[A-Za-z0-9_-]{32}$/;
const BASE64_URL_32_BYTES_PATTERN = /^[A-Za-z0-9_-]{43}$/;
const INVITE_CODE_PATTERN = /^[A-Za-z0-9_-]+$/;
const MAX_INVITE_CODE_LENGTH = 4096;
const INVITE_ENCRYPTION_LABEL = 'privora-invite-enc';
const INVITE_BIND_LABEL = 'privora-invite-bind';

export class RelayError extends Error {
  constructor(message, status) {
    super(message);
    this.name = 'RelayError';
    this.status = status;
  }
}

export function normalizeRelayUrl(value) {
  let url;
  try {
    url = new URL(String(value).trim());
  } catch {
    throw new Error('Enter a valid relay URL.');
  }
  const local = url.hostname === '127.0.0.1' || url.hostname === 'localhost';
  const secure = url.protocol === 'https:' || (local && url.protocol === 'http:');
  if (!secure) throw new Error('Relay URL must use HTTPS.');
  if (url.username || url.password) throw new Error('Relay URL must not include a username or password.');
  if (url.pathname !== '/' && url.pathname !== '') {
    throw new Error('Relay URL must be the origin only, without a path prefix.');
  }
  if (url.search || url.hash) throw new Error('Relay URL must not include a query or fragment.');
  return url.origin;
}

export async function bindToken(secret) {
  return toBase64Url(await hkdfSha256(fromBase64Url(secret), INVITE_BIND_LABEL));
}

export async function bindHash(secret) {
  return sha256Base64Url(utf8(await bindToken(secret)));
}

async function inviteKey(secret) {
  return hkdfSha256(fromBase64Url(secret), INVITE_ENCRYPTION_LABEL);
}

export async function encryptBundle(fields, secret) {
  if (!(fields.length === 0 || fields.length === 6)) throw new Error('Unexpected Signal pre-key bundle.');
  const iv = randomBytes(12);
  const ciphertext = await aesGcmEncrypt(await inviteKey(secret), iv, utf8(JSON.stringify(fields)));
  return toBase64(concatBytes(iv, ciphertext));
}

export async function decryptBundle(encodedBundle, secret, expectedIdentityHash) {
  const sealed = fromBase64(encodedBundle);
  if (sealed.length <= 28) throw new Error('Invitation bundle is malformed.');
  const iv = sealed.slice(0, 12);
  const ciphertext = sealed.slice(12);
  let fields;
  try {
    const plaintext = await aesGcmDecrypt(await inviteKey(secret), iv, ciphertext);
    fields = JSON.parse(fromUtf8(plaintext));
  } catch {
    throw new Error('Invitation bundle could not be decrypted.');
  }
  if (!Array.isArray(fields) || fields.length !== 6 || !fields.every((field) => typeof field === 'string')) {
    throw new Error('Invitation has an unsupported pre-key bundle.');
  }
  const actualHash = await sha256Base64Url(fromBase64(fields[3]));
  if (actualHash !== expectedIdentityHash) {
    throw new Error('Identity key does not match this invitation. Do not continue.');
  }
  return fields;
}

export async function buildInviteCode(relayUrl, senderId, secret, bundleFields) {
  if (bundleFields.length !== 6) throw new Error('Unexpected Signal pre-key bundle.');
  const normalizedRelayUrl = normalizeRelayUrl(relayUrl);
  if (!RELAY_ID_PATTERN.test(senderId)) throw new Error('Invitation sender ID is invalid.');
  if (!BASE64_URL_32_BYTES_PATTERN.test(secret)) throw new Error('Invitation secret is invalid.');
  const payload = {
    r: normalizedRelayUrl,
    s: senderId,
    k: secret,
    h: await sha256Base64Url(fromBase64(bundleFields[3])),
  };
  return toBase64Url(utf8(JSON.stringify(payload)));
}

export function parseInvite(code) {
  const normalized = String(code).trim().replace(/^INVITE\s+/, '').trim();
  if (!normalized) throw new Error('Enter an invitation code.');
  if (normalized.length > MAX_INVITE_CODE_LENGTH) throw new Error('Invitation code is too long.');
  if (!INVITE_CODE_PATTERN.test(normalized)) throw new Error('Invitation code contains unsupported characters.');
  let payload;
  try {
    payload = JSON.parse(fromUtf8(fromBase64Url(normalized)));
  } catch {
    throw new Error('Invitation code is not valid.');
  }
  const relayUrl = typeof payload?.r === 'string' ? payload.r : '';
  const senderId = typeof payload?.s === 'string' ? payload.s : '';
  const secret = typeof payload?.k === 'string' ? payload.k : '';
  const identityHash = typeof payload?.h === 'string' ? payload.h : '';
  let normalizedRelayUrl;
  try {
    normalizedRelayUrl = normalizeRelayUrl(relayUrl);
  } catch (error) {
    throw new Error(`Invitation relay URL is invalid: ${error.message}`);
  }
  if (!RELAY_ID_PATTERN.test(senderId)) throw new Error('Invitation sender ID is invalid.');
  if (!BASE64_URL_32_BYTES_PATTERN.test(secret)) throw new Error('Invitation secret is invalid.');
  if (!BASE64_URL_32_BYTES_PATTERN.test(identityHash)) throw new Error('Invitation identity hash is invalid.');
  return { relayUrl: normalizedRelayUrl, senderId, secret, identityHash };
}

export class RelayClient {
  constructor(relayBaseUrl) {
    this.baseUrl = normalizeRelayUrl(relayBaseUrl);
  }

  async request(method, path, { token, signer, body, json } = {}) {
    const headers = {};
    if (token) headers['x-bind-token'] = token;
    let payload;
    if (json !== undefined) {
      headers['content-type'] = 'application/json';
      payload = JSON.stringify(json);
    } else if (body !== undefined) {
      headers['content-type'] = 'application/octet-stream';
      payload = body;
    }
    if (signer) {
      const timestamp = String(Date.now());
      const nonce = toBase64Url(randomBytes(16));
      headers['x-ts'] = timestamp;
      headers['x-nonce'] = nonce;
      headers['x-sig'] = await signer.sign(method, path, timestamp, nonce, body ?? new Uint8Array(0));
    }
    let response;
    try {
      response = await fetch(this.baseUrl + path, {
        method,
        headers,
        body: payload,
        redirect: 'error',
        cache: 'no-store',
      });
    } catch {
      throw new RelayError('Relay is unreachable.', 0);
    }
    if (!response.ok) {
      throw new RelayError(`Relay request failed (${response.status}).`, response.status);
    }
    const contentType = response.headers.get('content-type') ?? '';
    if (contentType.includes('json')) return response.json();
    return null;
  }

  async createQueue({ recipientKey, bindHash: hash, bundleBase64 }) {
    const json = await this.request('POST', '/queues', {
      json: { recipientKey, bindHash: hash, bundle: bundleBase64, ttlSeconds: 86_400 },
    });
    if (typeof json?.recipientId !== 'string' || typeof json?.senderId !== 'string') {
      throw new Error('Relay returned an invalid queue.');
    }
    return json;
  }

  async fetchInviteBundle(senderId, token) {
    const json = await this.request('GET', `/queues/${encodeURIComponent(senderId)}/bundle`, { token });
    if (typeof json?.bundle !== 'string') throw new Error('Relay returned an invalid bundle.');
    return json.bundle;
  }

  async bindSender(senderId, senderKey, token) {
    await this.request('POST', `/queues/${encodeURIComponent(senderId)}/key`, {
      json: { senderKey, bindToken: token },
    });
  }

  async sendMessage(senderId, ciphertext, signer) {
    await this.request('POST', `/queues/${encodeURIComponent(senderId)}/messages`, {
      body: ciphertext,
      signer,
    });
  }

  async getMessages(recipientId, signer) {
    const json = await this.request('GET', `/queues/${encodeURIComponent(recipientId)}/messages`, { signer });
    if (!Array.isArray(json?.messages)) throw new Error('Relay returned an invalid message list.');
    return json.messages.map((message) => ({
      id: String(message.id),
      bodyBase64: String(message.body),
    }));
  }

  async acknowledgeMessage(recipientId, messageId, signer) {
    await this.request(
      'DELETE',
      `/queues/${encodeURIComponent(recipientId)}/messages/${encodeURIComponent(messageId)}`,
      { signer },
    );
  }

  async deleteQueue(recipientId, signer) {
    await this.request('DELETE', `/queues/${encodeURIComponent(recipientId)}`, { signer });
  }
}
