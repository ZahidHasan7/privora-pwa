// WebCrypto helpers. These match the Node and Android clients byte for byte.

import * as ed25519 from './vendor/ed25519.js';

const encoder = new TextEncoder();
const decoder = new TextDecoder();

export const utf8 = (value) => encoder.encode(value);
export const fromUtf8 = (bytes) => decoder.decode(bytes);

export function randomBytes(size) {
  const out = new Uint8Array(size);
  crypto.getRandomValues(out);
  return out;
}

export function concatBytes(...parts) {
  const total = parts.reduce((sum, part) => sum + part.length, 0);
  const out = new Uint8Array(total);
  let offset = 0;
  for (const part of parts) {
    out.set(part, offset);
    offset += part.length;
  }
  return out;
}

export function toBase64(bytes) {
  let binary = '';
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(binary);
}

export function fromBase64(value) {
  const binary = atob(value);
  const out = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) out[i] = binary.charCodeAt(i);
  return out;
}

export function toBase64Url(bytes) {
  return toBase64(bytes).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

export function fromBase64Url(value) {
  const padded = value.replace(/-/g, '+').replace(/_/g, '/');
  return fromBase64(padded + '='.repeat((4 - (padded.length % 4)) % 4));
}

export async function sha256(bytes) {
  return new Uint8Array(await crypto.subtle.digest('SHA-256', bytes));
}

export async function sha256Base64Url(bytes) {
  return toBase64Url(await sha256(bytes));
}

export async function hkdfSha256(inputKeyMaterial, info, outputLength = 32) {
  const key = await crypto.subtle.importKey('raw', inputKeyMaterial, 'HKDF', false, ['deriveBits']);
  const bits = await crypto.subtle.deriveBits(
    {
      name: 'HKDF',
      hash: 'SHA-256',
      // Same as Node hkdfSync with an empty salt and the Android client's 32 zero bytes.
      salt: new Uint8Array(32),
      info: utf8(info),
    },
    key,
    outputLength * 8,
  );
  return new Uint8Array(bits);
}

export async function aesGcmEncrypt(keyBytes, iv, plaintext) {
  const key = await crypto.subtle.importKey('raw', keyBytes, 'AES-GCM', false, ['encrypt']);
  const ciphertext = await crypto.subtle.encrypt({ name: 'AES-GCM', iv, tagLength: 128 }, key, plaintext);
  return new Uint8Array(ciphertext);
}

export async function aesGcmDecrypt(keyBytes, iv, ciphertext) {
  const key = await crypto.subtle.importKey('raw', keyBytes, 'AES-GCM', false, ['decrypt']);
  const plaintext = await crypto.subtle.decrypt({ name: 'AES-GCM', iv, tagLength: 128 }, key, ciphertext);
  return new Uint8Array(plaintext);
}

// PKCS#8 header for a raw Ed25519 seed. The same bytes that WebCrypto used to export.
const ED25519_PKCS8_PREFIX = Uint8Array.from([
  0x30, 0x2e, 0x02, 0x01, 0x00, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x04, 0x22, 0x04, 0x20,
]);

function seedFromPkcs8(bytes) {
  if (bytes.length === 32) return bytes;
  if (bytes.length === 48 && ED25519_PKCS8_PREFIX.every((value, index) => bytes[index] === value)) {
    return bytes.slice(16);
  }
  throw new Error('Invalid Ed25519 private key.');
}

/** Ed25519 key used to sign relay requests. Uses pure JS so it works without WebCrypto Ed25519. */
export class RelaySigner {
  constructor(seed, publicKeyBytes, pkcs8Base64) {
    this.seed = seed;
    this.publicKeyBytes = publicKeyBytes;
    this.pkcs8Base64 = pkcs8Base64;
  }

  static async generate() {
    const seed = randomBytes(32);
    const publicKeyBytes = await ed25519.getPublicKeyAsync(seed);
    return new RelaySigner(seed, publicKeyBytes, toBase64(concatBytes(ED25519_PKCS8_PREFIX, seed)));
  }

  static async restore(pkcs8Base64, publicKeyBase64Url) {
    const seed = seedFromPkcs8(fromBase64(pkcs8Base64));
    const publicKeyBytes = fromBase64Url(publicKeyBase64Url);
    if (publicKeyBytes.length !== 32) throw new Error('Invalid Ed25519 public key.');
    const derived = await ed25519.getPublicKeyAsync(seed);
    if (derived.length !== 32 || derived.some((value, index) => value !== publicKeyBytes[index])) {
      throw new Error('The Ed25519 private key does not match its public key.');
    }
    return new RelaySigner(seed, publicKeyBytes, toBase64(concatBytes(ED25519_PKCS8_PREFIX, seed)));
  }

  publicKeyBase64Url() {
    return toBase64Url(this.publicKeyBytes);
  }

  exportPrivateKeyPkcs8() {
    return this.pkcs8Base64;
  }

  async sign(method, path, timestamp, nonce, body) {
    const bodyHash = await sha256Base64Url(body);
    const input = ['privora-relay-v1', method.toUpperCase(), path, timestamp, nonce, bodyHash].join('\n');
    const signature = await ed25519.signAsync(utf8(input), this.seed);
    return toBase64Url(signature);
  }
}
