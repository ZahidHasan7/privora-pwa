import * as S from '@signalapp/libsignal-client';
// Device state is only serialized bytes, so every load exercises persistence.
export class Device {
  constructor(name, saved) {
    this.name = name; this.kv = new Map(saved);
    if (!saved) { this.kv.set('identity', S.IdentityKeyPair.generate().serialize()); }
    const d = this, kv = this.kv, load = (k, T) => { if (!kv.has(k)) throw new Error('missing ' + k); return T.deserialize(kv.get(k)); };
    this.address = S.ProtocolAddress.new(name, 1);
    this.identity = new (class extends S.IdentityKeyStore {
      async getIdentityKey() { return load('identity', S.IdentityKeyPair).privateKey; }
      async getLocalRegistrationId() { return 1; }
      async isTrustedIdentity(a, key) { const old = kv.get('id:' + a.name()); return !old || Buffer.from(old).equals(Buffer.from(key.serialize())); }
      async saveIdentity(a, key) { if (!(await this.isTrustedIdentity(a, key))) throw new Error('identity changed'); kv.set('id:' + a.name(), key.serialize()); return S.IdentityChange.NewOrUnchanged; }
      async getIdentity(a) { return kv.has('id:' + a.name()) ? load('id:' + a.name(), S.PublicKey) : null; }
    })();
    this.sessions = new (class extends S.SessionStore {
      async saveSession(a, r) { kv.set('s:' + a.name(), r.serialize()); }
      async getSession(a) { return kv.has('s:' + a.name()) ? load('s:' + a.name(), S.SessionRecord) : null; }
      async getExistingSessions(list) { return list.map((a) => load('s:' + a.name(), S.SessionRecord)); }
    })();
    this.pre = new (class extends S.PreKeyStore { async getPreKey() { return load('pre', S.PreKeyRecord); } async removePreKey() { kv.delete('pre'); } async savePreKey() {} })();
    this.signed = new (class extends S.SignedPreKeyStore { async getSignedPreKey() { return load('signed', S.SignedPreKeyRecord); } async saveSignedPreKey() {} })();
    this.kyber = new (class extends S.KyberPreKeyStore { async getKyberPreKey() { return load('kyber', S.KyberPreKeyRecord); } async saveKyberPreKey() {} async markKyberPreKeyUsed() { kv.delete('kyber'); } })();
  }
  get key() { return S.IdentityKeyPair.deserialize(this.kv.get('identity')); }
  restart() { return new Device(this.name, [...this.kv]); }
  bundle() {
    const id = this.key, spk = S.PrivateKey.generate(), opk = S.PrivateKey.generate(), kem = S.KEMKeyPair.generate();
    const sig = id.privateKey.sign(spk.getPublicKey().serialize()), ksig = id.privateKey.sign(kem.getPublicKey().serialize());
    this.kv.set('signed', S.SignedPreKeyRecord.new(1, Date.now(), spk.getPublicKey(), spk, sig).serialize());
    this.kv.set('pre', S.PreKeyRecord.new(1, opk.getPublicKey(), opk).serialize());
    this.kv.set('kyber', S.KyberPreKeyRecord.new(1, Date.now(), kem, ksig).serialize());
    return [opk.getPublicKey().serialize(), spk.getPublicKey().serialize(), sig, id.publicKey.serialize(), kem.getPublicKey().serialize(), ksig].map((b) => Buffer.from(b).toString('base64'));
  }
  accept(peer, fields) {
    const [o, s, sig, i, k, ksig] = fields.map((f) => new Uint8Array(Buffer.from(f, 'base64')));
    const b = S.PreKeyBundle.new(1, 1, 1, S.PublicKey.deserialize(o), 1, S.PublicKey.deserialize(s), sig, S.PublicKey.deserialize(i), 1, S.KEMPublicKey.deserialize(k), ksig);
    return S.processPreKeyBundle(b, peer.address, this.address, this.sessions, this.identity);
  }
  async encrypt(peer, text) {
    const m = await S.signalEncrypt(new Uint8Array(Buffer.from(text)), peer.address, this.address, this.sessions, this.identity);
    return Buffer.concat([Buffer.from([m.type()]), Buffer.from(m.serialize())]);
  }
  async decrypt(peer, wire) {
    const body = new Uint8Array(wire.subarray(1)), a = [peer.address, this.address, this.sessions, this.identity];
    const out = wire[0] === S.CiphertextMessageType.PreKey
      ? await S.signalDecryptPreKey(S.PreKeySignalMessage.deserialize(body), ...a, this.pre, this.signed, this.kyber)
      : await S.signalDecrypt(S.SignalMessage.deserialize(body), ...a);
    return Buffer.from(out).toString();
  }
}

