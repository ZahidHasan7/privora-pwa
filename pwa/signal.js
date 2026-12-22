// LibSignal protocol engine backed by a browser WebAssembly build of libsignal.
// Wire format matches chat/device.mjs: six-field pre-key bundle and [type byte | serialized message].

import initSignalWasm, * as wasm from './vendor/signal_wasm.js';
import { fromBase64, toBase64 } from './crypto.js';

const DEVICE_ID = 1;
const REGISTRATION_ID = 1;
const ONE_TIME_PREKEY_ID = 1;
const SIGNED_PREKEY_ID = 1;
const KYBER_PREKEY_ID = 1;

let wasmReady = null;

/** Loads the WASM module. A path/bytes argument is used by Node tests; browsers use the default URL. */
export function initSignal(moduleOrPath) {
  if (!wasmReady) {
    wasmReady = initSignalWasm(moduleOrPath ? { module_or_path: moduleOrPath } : undefined);
  }
  return wasmReady;
}

function optionalExport(value) {
  return value ? toBase64(value) : undefined;
}

export class SignalDevice {
  constructor(localName) {
    this.localName = localName;
    this.peerName = localName === 'inviter' ? 'joiner' : 'inviter';
    this.localAddress = new wasm.WasmProtocolAddress(localName, DEVICE_ID);
    this.peerAddress = new wasm.WasmProtocolAddress(this.peerName, DEVICE_ID);
    this.identity = null;
    this.identityStore = null;
    this.sessionStore = null;
    this.prekeyStore = null;
    this.signedPrekeyStore = null;
    this.kyberPrekeyStore = null;
  }

  static async create(localName) {
    await initSignal();
    const device = new SignalDevice(localName);
    const privateKey = wasm.WasmPrivateKey.generate();
    device.identity = new wasm.WasmIdentityKeyPair(privateKey.getPublicKey(), privateKey);
    device.identityStore = new wasm.WasmInMemIdentityKeyStore(device.identity, REGISTRATION_ID);
    device.sessionStore = new wasm.WasmInMemSessionStore();
    device.prekeyStore = new wasm.WasmInMemPreKeyStore();
    device.signedPrekeyStore = new wasm.WasmInMemSignedPreKeyStore();
    device.kyberPrekeyStore = new wasm.WasmInMemKyberPreKeyStore();
    return device;
  }

  static async load(localName, snapshot) {
    await initSignal();
    const device = new SignalDevice(localName);
    device.identity = wasm.WasmIdentityKeyPair.deserialize(fromBase64(snapshot.identity));
    device.identityStore = new wasm.WasmInMemIdentityKeyStore(device.identity, REGISTRATION_ID);
    device.sessionStore = new wasm.WasmInMemSessionStore();
    device.prekeyStore = new wasm.WasmInMemPreKeyStore();
    device.signedPrekeyStore = new wasm.WasmInMemSignedPreKeyStore();
    device.kyberPrekeyStore = new wasm.WasmInMemKyberPreKeyStore();
    if (snapshot.session) await device.sessionStore.import_session(device.peerAddress, fromBase64(snapshot.session));
    if (snapshot.prekey) await device.prekeyStore.import_pre_key(ONE_TIME_PREKEY_ID, fromBase64(snapshot.prekey));
    if (snapshot.signedPrekey) {
      await device.signedPrekeyStore.import_signed_pre_key(SIGNED_PREKEY_ID, fromBase64(snapshot.signedPrekey));
    }
    if (snapshot.kyberPrekey) {
      await device.kyberPrekeyStore.import_kyber_pre_key(KYBER_PREKEY_ID, fromBase64(snapshot.kyberPrekey));
    }
    if (snapshot.kyberUsage) {
      device.kyberPrekeyStore.import_kyber_usage(fromBase64(snapshot.kyberUsage));
    }
    return device;
  }

  get identityPublicKeyBase64() {
    return toBase64(this.identity.public_key.serialize());
  }

  /** Generates local one-time, signed and Kyber pre-keys and returns the six-field bundle. */
  async createBundle() {
    const [oneTime] = await wasm.generatePreKeys(ONE_TIME_PREKEY_ID, 1, this.prekeyStore);
    const signed = await wasm.generateSignedPreKey(SIGNED_PREKEY_ID, this.identity, this.signedPrekeyStore);
    const kyber = await wasm.generateKyberPreKey(KYBER_PREKEY_ID, this.identity, this.kyberPrekeyStore);
    return [
      oneTime.public_key,
      signed.public_key,
      signed.signature,
      this.identity.public_key.serialize(),
      kyber.public_key,
      kyber.signature,
    ].map(toBase64);
  }

  async accept(peerName, fields) {
    if (peerName !== this.peerName) throw new Error('Unexpected peer role.');
    if (!Array.isArray(fields) || fields.length !== 6) throw new Error('Unexpected Signal pre-key bundle.');
    const [oneTime, signed, signedSignature, identity, kyber, kyberSignature] = fields.map(fromBase64);
    await wasm.processPreKeyBundle(
      this.peerAddress,
      this.localAddress,
      REGISTRATION_ID,
      wasm.WasmPublicKey.deserialize(identity),
      SIGNED_PREKEY_ID,
      wasm.WasmPublicKey.deserialize(signed),
      signedSignature,
      ONE_TIME_PREKEY_ID,
      oneTime,
      KYBER_PREKEY_ID,
      kyber,
      kyberSignature,
      this.sessionStore,
      this.identityStore,
    );
  }

  async encrypt(peerName, plaintext) {
    if (peerName !== this.peerName) throw new Error('Unexpected peer role.');
    const ciphertext = await wasm.encryptMessage(
      plaintext,
      this.peerAddress,
      this.localAddress,
      this.sessionStore,
      this.identityStore,
    );
    const wire = new Uint8Array(1 + ciphertext.body.length);
    wire[0] = ciphertext.message_type;
    wire.set(ciphertext.body, 1);
    return wire;
  }

  async decrypt(peerName, wire) {
    if (peerName !== this.peerName) throw new Error('Unexpected peer role.');
    if (wire.length <= 1) throw new Error('Encrypted message is empty or malformed.');
    const type = wire[0];
    const body = wire.slice(1);
    const result = await wasm.decryptMessage(
      body,
      type,
      this.peerAddress,
      this.localAddress,
      this.sessionStore,
      this.identityStore,
      this.prekeyStore,
      this.signedPrekeyStore,
      this.kyberPrekeyStore,
    );
    return result.plaintext;
  }

  safetyNumber(peerName, peerIdentityBase64) {
    if (peerName !== this.peerName) throw new Error('Unexpected peer role.');
    const peerKey = wasm.WasmPublicKey.deserialize(fromBase64(peerIdentityBase64));
    return wasm.generateSafetyNumber(
      this.localName,
      this.identity.public_key,
      this.peerName,
      peerKey,
    ).displayable;
  }

  async exportSnapshot() {
    const session = await this.sessionStore.export_session(this.peerAddress);
    const prekey = await this.prekeyStore.export_pre_key(ONE_TIME_PREKEY_ID);
    const signedPrekey = await this.signedPrekeyStore.export_signed_pre_key(SIGNED_PREKEY_ID);
    const kyberPrekey = await this.kyberPrekeyStore.export_kyber_pre_key(KYBER_PREKEY_ID);
    return {
      identity: toBase64(this.identity.serialize()),
      session: optionalExport(session),
      prekey: optionalExport(prekey),
      signedPrekey: optionalExport(signedPrekey),
      kyberPrekey: optionalExport(kyberPrekey),
      kyberUsage: toBase64(this.kyberPrekeyStore.export_kyber_usage()),
    };
  }
}
