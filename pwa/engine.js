// Conversation engine for the PRIVORA PWA. It follows the same invitation, outbox,
// polling and close flow as chat/chat.mjs and the Android client.

import {
  RelaySigner,
  fromBase64,
  fromUtf8,
  randomBytes,
  toBase64,
  toBase64Url,
  utf8,
} from './crypto.js';
import {
  RelayClient,
  bindHash,
  bindToken,
  buildInviteCode,
  decryptBundle,
  encryptBundle,
  normalizeRelayUrl,
  parseInvite,
} from './relay.js';
import { SignalDevice } from './signal.js';

const RELAY_ID_PATTERN = /^[A-Za-z0-9_-]{32}$/;
const SECRET_PATTERN = /^[A-Za-z0-9_-]{43}$/;
const PADDING_BLOCK_BYTES = 256;
const MAX_MESSAGE_BYTES = 256 * 1024;
const MAX_VOICE_BYTES = 64 * 1024;
const MAX_VOICE_SECONDS = 30;
const MAX_IMAGE_BYTES = 128 * 1024;
const VOICE_MIME_PATTERN = /^audio\/[A-Za-z0-9.+-]+(?:;\s*codecs=[A-Za-z0-9.,"_-]+)?$/;
const IMAGE_MIME_PATTERN = /^image\/(jpeg|png|webp|gif)$/;
const MAX_OUTBOX = 500;
const MAX_HANDLED_IDS = 512;
const MAX_MESSAGES = 5_000;
// Saved picture and voice data on this device. Older items are removed first.
export const MAX_MEDIA_BYTES = 8 * 1024 * 1024;
export const MAX_MEDIA_ITEMS = 50;
// The same reaction list is used by the Android client.
export const REACTION_EMOJIS = ['👍', '❤️', '😍', '😮', '😂', '😢', '🙏', '🔥'];
const MAX_REACTION_TARGET_LENGTH = 64;
// A shared message id lets both devices point a reaction at the same message.
const MESSAGE_ID_PATTERN = /^[A-Za-z0-9_-]{8,64}$/;

function incomingMessageId(payload, relayMessageId) {
  return typeof payload.id === 'string' && MESSAGE_ID_PATTERN.test(payload.id) ? payload.id : relayMessageId;
}

const peerOf = (role) => (role === 'inviter' ? 'joiner' : 'inviter');
const newId = () =>
  typeof crypto.randomUUID === 'function' ? crypto.randomUUID() : toBase64Url(randomBytes(16));

function boundedMessages(messages) {
  return messages.length > MAX_MESSAGES ? messages.slice(-MAX_MESSAGES) : messages;
}

function mediaSize(message) {
  if (message?.kind === 'image' && typeof message.image === 'string') return message.image.length;
  if (message?.kind === 'voice' && typeof message.audio === 'string') return message.audio.length;
  return 0;
}

// Keeps the message row and its text, but removes the saved picture or audio data.
function stripMedia(message) {
  if (!mediaSize(message)) return message;
  const { image, audio, mime, duration, ...rest } = message;
  return { ...rest, mediaRemoved: true };
}

// Newest pictures and voice messages stay. Older ones lose their saved media data.
export function pruneMedia(messages) {
  if (!Array.isArray(messages)) return messages;
  let bytes = 0;
  let items = 0;
  let changed = false;
  const kept = new Array(messages.length);
  for (let index = messages.length - 1; index >= 0; index -= 1) {
    const message = messages[index];
    const size = mediaSize(message);
    if (!size) {
      kept[index] = message;
    } else if (items >= MAX_MEDIA_ITEMS || bytes + size > MAX_MEDIA_BYTES) {
      kept[index] = stripMedia(message);
      changed = true;
    } else {
      kept[index] = message;
      bytes += size;
      items += 1;
    }
  }
  return changed ? kept : messages;
}

function pruneState(state) {
  if (!Array.isArray(state.messages)) return state;
  const messages = pruneMedia(state.messages);
  return messages === state.messages ? state : { ...state, messages };
}

// Sets or removes the reaction on one message. An empty emoji removes it.
function applyReaction(messages, targetId, emoji) {
  let changed = false;
  const next = messages.map((message) => {
    if (message.id !== targetId || message.status === 'system') return message;
    changed = true;
    if (emoji) return { ...message, reaction: emoji };
    const { reaction, ...rest } = message;
    return rest;
  });
  return changed ? next : messages;
}

// Marks the sender's messages as seen when the other device reports them.
function applySeen(messages, ids) {
  const seenIds = new Set(ids);
  let changed = false;
  const next = messages.map((message) => {
    if (!message.outgoing || message.status === 'system' || !seenIds.has(message.id)) return message;
    if (message.status === 'seen') return message;
    changed = true;
    return { ...message, status: 'seen' };
  });
  return changed ? next : messages;
}

function parsePayload(plaintext) {
  try {
    const value = JSON.parse(fromUtf8(plaintext).trim());
    return value && typeof value === 'object' && !Array.isArray(value) ? value : null;
  } catch {
    return null;
  }
}

function validIdentityKey(value) {
  if (typeof value !== 'string') return false;
  try {
    return fromBase64(value).length === 33;
  } catch {
    return false;
  }
}

export class ConversationEngine {
  constructor({ storage, onState = () => {} }) {
    this.storage = storage;
    this.onState = onState;
    this.state = null;
    this.device = null;
    this.queue = Promise.resolve();
  }

  _run(fn) {
    const result = this.queue.then(fn);
    this.queue = result.catch(() => {});
    return result;
  }

  _emit() {
    try {
      this.onState(this.state);
    } catch (error) {
      console.error('state listener failed', error);
    }
  }

  async _setState(next) {
    const stamped = {
      ...pruneState(next),
      rev: (this.state?.rev ?? next.rev ?? 0) + 1,
      updatedAt: Date.now(),
    };
    await this.storage.set(stamped);
    this.state = stamped;
    this._emit();
  }

  _require() {
    if (!this.state) throw new Error('No conversation is active.');
    return this.state;
  }

  _withSystem(state, text) {
    return {
      ...state,
      messages: boundedMessages([
        ...state.messages,
        { id: newId(), text, outgoing: false, status: 'system', time: Date.now() },
      ]),
    };
  }

  async _adopt(saved) {
    const withSeen = saved ? { ...saved, seenSentIds: Array.isArray(saved.seenSentIds) ? saved.seenSentIds : [] } : saved;
    const pruned = pruneState(withSeen);
    if (pruned !== saved) await this.storage.set(pruned);
    this.state = pruned;
    this.device = await SignalDevice.load(pruned.role, pruned.signal);
  }

  async init() {
    const saved = await this.storage.get();
    if (!saved) return null;
    if (saved.version !== 1 || (saved.role !== 'inviter' && saved.role !== 'joiner')) {
      throw new Error('Saved conversation data is damaged.');
    }
    await this._adopt(saved);
    return this.state;
  }

  /** Reloads state saved by another tab or window that shares this browser profile. */
  sync() {
    return this._run(async () => {
      const saved = await this.storage.get();
      if (!saved) {
        if (!this.state) return false;
        this.state = null;
        this.device = null;
        this._emit();
        return true;
      }
      if (saved.version !== 1 || (saved.role !== 'inviter' && saved.role !== 'joiner')) {
        throw new Error('Saved conversation data is damaged.');
      }
      if (this.state && saved.rev === this.state.rev && saved.updatedAt === this.state.updatedAt) {
        return false;
      }
      await this._adopt(saved);
      this._emit();
      return true;    });
  }

  createInvitation(relayUrl) {
    return this._run(async () => {
      if (this.state) throw new Error('End the current conversation before creating another one.');
      const normalizedRelayUrl = normalizeRelayUrl(relayUrl);
      const device = await SignalDevice.create('inviter');
      const bundleFields = await device.createBundle();
      const secret = toBase64Url(randomBytes(32));
      const sealedBundle = await encryptBundle(bundleFields, secret);
      const signer = await RelaySigner.generate();
      const relay = new RelayClient(normalizedRelayUrl);
      const queue = await relay.createQueue({
        recipientKey: signer.publicKeyBase64Url(),
        bindHash: await bindHash(secret),
        bundleBase64: sealedBundle,
      });
      const inviteCode = 'INVITE ' + await buildInviteCode(normalizedRelayUrl, queue.senderId, secret, bundleFields);
      const next = {
        version: 1,
        role: 'inviter',
        relayUrl: normalizedRelayUrl,
        inbound: {
          recipientId: queue.recipientId,
          senderId: queue.senderId,
          secret,
          privateKeyPkcs8: signer.exportPrivateKeyPkcs8(),
          publicKeyB64Url: signer.publicKeyBase64Url(),
        },
        outgoing: null,
        pendingBind: null,
        outbox: [],
        localInviteCode: inviteCode,
        peerIdentity: null,
        messages: [],
        handledIds: [],
        seenSentIds: [],
        isConnected: false,
        closeRequested: false,
        closeReceived: false,
        closePacketSent: false,
        signal: await device.exportSnapshot(),
      };
      this.device = device;
      await this._setState(next);
      return inviteCode;
    });
  }

  joinInvitation(inviteCode) {
    return this._run(async () => {
      if (this.state) throw new Error('End the current conversation before joining another one.');
      const invite = parseInvite(inviteCode);
      const relay = new RelayClient(invite.relayUrl);
      const token = await bindToken(invite.secret);
      const sealedBundle = await relay.fetchInviteBundle(invite.senderId, token);
      const remoteBundle = await decryptBundle(sealedBundle, invite.secret, invite.identityHash);

      const device = await SignalDevice.create('joiner');
      await device.accept('inviter', remoteBundle);

      const secret = toBase64Url(randomBytes(32));
      const inboundSigner = await RelaySigner.generate();
      const emptyBundle = await encryptBundle([], secret);
      const queue = await relay.createQueue({
        recipientKey: inboundSigner.publicKeyBase64Url(),
        bindHash: await bindHash(secret),
        bundleBase64: emptyBundle,
      });
      const outgoingSigner = await RelaySigner.generate();
      const next = {
        version: 1,
        role: 'joiner',
        relayUrl: invite.relayUrl,
        inbound: {
          recipientId: queue.recipientId,
          senderId: queue.senderId,
          secret,
          privateKeyPkcs8: inboundSigner.exportPrivateKeyPkcs8(),
          publicKeyB64Url: inboundSigner.publicKeyBase64Url(),
        },
        outgoing: {
          senderId: invite.senderId,
          privateKeyPkcs8: outgoingSigner.exportPrivateKeyPkcs8(),
          publicKeyB64Url: outgoingSigner.publicKeyBase64Url(),
        },
        pendingBind: { senderId: invite.senderId, bindToken: token, action: 'reply' },
        outbox: [],
        localInviteCode: null,
        peerIdentity: remoteBundle[3],
        messages: [],
        handledIds: [],
        seenSentIds: [],
        isConnected: false,
        closeRequested: false,
        closeReceived: false,
        closePacketSent: false,
        signal: await device.exportSnapshot(),
      };
      this.device = device;
      await this._setState(next);
      // The conversation is saved locally. If the relay is down now, polling retries these steps.
      await this._completePendingBind().catch(() => {});
      await this._flushOutbox().catch(() => {});
      return true;
    });
  }

  sendText(text, replyToId = null) {
    return this._run(async () => {
      const current = this._require();
      if (!current.isConnected) throw new Error('The secure conversation is not connected yet.');
      const normalized = String(text).trim();
      if (!normalized) throw new Error('Enter a message first.');
      if (utf8(normalized).length > MAX_MESSAGE_BYTES) throw new Error('Messages must be 256 KB or smaller.');
      const messageId = newId();
      const replyTo = typeof replyToId === 'string' && MESSAGE_ID_PATTERN.test(replyToId) ? replyToId : null;
      await this._enqueuePayload(
        { text: normalized, id: messageId, ...(replyTo ? { replyTo } : {}) },
        {
          kind: 'message',
          message: { id: messageId, text: normalized, outgoing: true, status: 'queued', time: Date.now(), ...(replyTo ? { replyTo } : {}) },
        },
      );
      await this._flushOutbox().catch(() => {});
    });
  }

  sendImage({ data, mime, viewOnce = false }) {
    return this._run(async () => {
      const current = this._require();
      if (!current.isConnected) throw new Error('The secure conversation is not connected yet.');
      const imageMime = String(mime || '').trim().toLowerCase();
      if (!IMAGE_MIME_PATTERN.test(imageMime)) throw new Error('Unsupported picture format.');
      const imageData = String(data || '');
      let bytes;
      try {
        bytes = fromBase64(imageData);
      } catch {
        throw new Error('The picture is damaged.');
      }
      if (!bytes.length) throw new Error('The picture is empty.');
      if (bytes.length > MAX_IMAGE_BYTES) throw new Error('Pictures must be 128 KB or smaller.');
      const isViewOnce = viewOnce === true;
      const messageId = newId();
      await this._enqueuePayload(
        { image: { mime: imageMime, data: imageData, viewOnce: isViewOnce }, id: messageId },
        {
          kind: 'message',
          message: {
            id: messageId,
            kind: 'image',
            mime: imageMime,
            image: imageData,
            outgoing: true,
            status: 'queued',
            time: Date.now(),
            viewOnce: isViewOnce,
          },
        },
      );
      await this._flushOutbox().catch(() => {});
    });
  }

  // Opens a view-once picture on this device and then removes its image data.
  openViewOnce(id) {
    return this._run(async () => {
      const current = this._require();
      let changed = false;
      const messages = current.messages.map((message) => {
        if (message.id !== id || !message.viewOnce || !message.image || message.outgoing) return message;
        changed = true;
        const { image, mime, ...rest } = message;
        return { ...rest, mediaRemoved: true, viewed: true };
      });
      if (!changed) return;
      await this._setState({ ...current, messages });
    });
  }

  sendVoice({ data, mime, duration }) {
    return this._run(async () => {
      const current = this._require();
      if (!current.isConnected) throw new Error('The secure conversation is not connected yet.');
      const audioMime = String(mime || '').trim();
      if (!VOICE_MIME_PATTERN.test(audioMime)) throw new Error('Unsupported voice message format.');
      const audioData = String(data || '');
      let bytes;
      try {
        bytes = fromBase64(audioData);
      } catch {
        throw new Error('The voice message is damaged.');
      }
      if (!bytes.length) throw new Error('The recording was empty.');
      if (bytes.length > MAX_VOICE_BYTES) throw new Error('Voice messages must be 64 KB or smaller.');
      const seconds = Number(duration);
      if (!Number.isFinite(seconds) || seconds <= 0 || seconds > MAX_VOICE_SECONDS + 2) {
        throw new Error('Voice messages must be 30 seconds or shorter.');
      }
      const roundedSeconds = Math.round(seconds * 10) / 10;
      const messageId = newId();
      await this._enqueuePayload(
        { voice: { mime: audioMime, duration: roundedSeconds, data: audioData }, id: messageId },
        {
          kind: 'message',
          message: {
            id: messageId,
            kind: 'voice',
            mime: audioMime,
            duration: roundedSeconds,
            audio: audioData,
            outgoing: true,
            status: 'queued',
            time: Date.now(),
          },
        },
      );
      await this._flushOutbox().catch(() => {});
    });
  }

  /** Sends a reaction to one message. The same emoji again removes it. */
  sendReaction(targetId, emoji) {
    return this._run(async () => {
      const current = this._require();
      if (!current.isConnected) throw new Error('The secure conversation is not connected yet.');
      const target = current.messages.find(
        (message) => message.id === targetId && message.status !== 'system',
      );
      if (!target) throw new Error('That message is no longer available.');
      const requested = String(emoji || '');
      if (requested && !REACTION_EMOJIS.includes(requested)) throw new Error('Unsupported reaction.');
      const nextEmoji = requested && requested === target.reaction ? '' : requested;
      await this._enqueuePayload(
        { reaction: { target: targetId, emoji: nextEmoji } },
        { kind: 'message' },
      );
      const latest = this._require();
      await this._setState({
        ...latest,
        messages: applyReaction(latest.messages, targetId, nextEmoji),
      });
      await this._flushOutbox().catch(() => {});
    });
  }

  pollOnce() {
    return this._run(async () => {
      let current = this.state;
      if (!current) return;
      if (current.closeRequested) {
        await this._completeLocalClose();
        return;
      }
      if (current.closeReceived) {
        await this._closeAfterRemote();
        return;
      }
      if (current.pendingBind) await this._completePendingBind();
      await this._flushOutbox();

      current = this._require();
      const relay = new RelayClient(current.relayUrl);
      const inboundSigner = await RelaySigner.restore(
        current.inbound.privateKeyPkcs8,
        current.inbound.publicKeyB64Url,
      );
      const incoming = await relay.getMessages(current.inbound.recipientId, inboundSigner);

      for (const message of incoming) {
        const latest = this.state;
        if (!latest || !latest.inbound || !latest.relayUrl) return;
        const ackSigner = await RelaySigner.restore(
          latest.inbound.privateKeyPkcs8,
          latest.inbound.publicKeyB64Url,
        );
        if (latest.closeReceived || latest.handledIds.includes(message.id)) {
          await relay.acknowledgeMessage(latest.inbound.recipientId, message.id, ackSigner);
          continue;
        }
        let wire;
        try {
          wire = fromBase64(message.bodyBase64);
        } catch {
          wire = null;
        }
        if (!wire) {
          await this._recordRejected(message.id, 'Rejected a malformed relay packet.');
          await relay.acknowledgeMessage(latest.inbound.recipientId, message.id, ackSigner);
          continue;
        }
        try {
          const plaintext = await this.device.decrypt(peerOf(latest.role), wire);
          const payload = parsePayload(plaintext);
          const snapshot = await this.device.exportSnapshot();
          const next = await this._applyIncoming(latest, message.id, payload, snapshot);
          await this._setState(next);
        } catch {
          // The in-memory ratchet may have partially advanced; restore the last committed state.
          this.device = await SignalDevice.load(latest.role, latest.signal);
          await this._recordRejected(
            message.id,
            'A message could not be authenticated or decrypted. It was discarded.',
          );
        }
        await relay.acknowledgeMessage(latest.inbound.recipientId, message.id, ackSigner);
      }

      if (this.state?.closeReceived) {
        await this._closeAfterRemote();
        return;
      }
      // Tell the other device which of its messages have been seen on this device.
      const afterIncoming = this._require();
      const alreadySent = new Set(afterIncoming.seenSentIds || []);
      const seenIds = afterIncoming.messages
        .filter((message) => !message.outgoing && message.status !== 'system' && !alreadySent.has(message.id))
        .map((message) => message.id);
      if (seenIds.length && afterIncoming.outgoing) {
        try {
          await this._enqueuePayload({ seen: { ids: seenIds } }, { kind: 'seen' });
          const latest = this._require();
          await this._setState({
            ...latest,
            seenSentIds: [...(latest.seenSentIds || []), ...seenIds].slice(-MAX_HANDLED_IDS),
          });
        } catch {
          // A full outbox or missing route keeps the receipt for the next poll.
        }
      }
      if (this.state?.pendingBind) await this._completePendingBind();
      await this._flushOutbox();
    });
  }

  safetyNumber() {
    return this._run(async () => {
      const current = this._require();
      if (!current.peerIdentity) {
        throw new Error(
          'The contact identity key is not known yet. Both people must use the PRIVORA web app for safety numbers.',
        );
      }
      return this.device.safetyNumber(peerOf(current.role), current.peerIdentity);
    });
  }

  endConversation() {
    return this._run(async () => {
      const current = this.state;
      if (!current) return;
      if (!current.closeRequested) {
        await this._setState({ ...current, isConnected: false, closeRequested: true });
      }
      await this._completeLocalClose();
    });
  }

  /** Removes local state without contacting the relay. The remote queue expires or is deleted later. */
  discardLocally() {
    return this._run(async () => {
      await this._clearLocal();
    });
  }

  /** Removes saved picture and voice data from this device. Messages stay. */
  clearMedia() {
    return this._run(async () => {
      const current = this._require();
      const before = current.messages;
      const messages = before.map(stripMedia);
      const removed = messages.filter((message, index) => message !== before[index]).length;
      if (!removed) return 0;
      await this._setState({ ...current, messages });
      return removed;
    });
  }

  async _completePendingBind() {
    const initial = this.state;
    if (!initial?.pendingBind) return;
    const pendingBind = initial.pendingBind;
    let current = initial;
    if (!current.outgoing) {
      const signer = await RelaySigner.generate();
      current = {
        ...current,
        outgoing: {
          senderId: pendingBind.senderId,
          privateKeyPkcs8: signer.exportPrivateKeyPkcs8(),
          publicKeyB64Url: signer.publicKeyBase64Url(),
        },
      };
      await this._setState(current);
    }
    const signer = await RelaySigner.restore(
      current.outgoing.privateKeyPkcs8,
      current.outgoing.publicKeyB64Url,
    );
    await new RelayClient(current.relayUrl).bindSender(
      pendingBind.senderId,
      signer.publicKeyBase64Url(),
      pendingBind.bindToken,
    );
    const latest = this._require();
    if (latest.pendingBind?.action !== pendingBind.action) return;
    if (pendingBind.action === 'reply') {
      await this._enqueuePayload(
        {
          reply: { s: latest.inbound.senderId, k: latest.inbound.secret },
          i: this.device.identityPublicKeyBase64,
        },
        { kind: 'reply', clearPendingBindAction: 'reply' },
      );
    } else {
      await this._enqueuePayload({ hello: 1 }, { kind: 'hello', clearPendingBindAction: 'hello' });
    }
  }

  async _enqueuePayload(
    payload,
    {
      kind,
      message = null,
      clearPendingBindAction = null,
      markCloseRequested = false,
    },
  ) {
    const current = this._require();
    if (!current.outgoing) throw new Error('The outgoing relay queue is not bound.');
    if (current.outbox.length >= MAX_OUTBOX) {
      throw new Error('The encrypted send queue is full. Reconnect to the relay before sending more messages.');
    }
    if (clearPendingBindAction && current.pendingBind?.action !== clearPendingBindAction) {
      throw new Error('The pending pairing step changed before it was committed.');
    }
    const json = JSON.stringify(payload);
    const paddingLength = PADDING_BLOCK_BYTES - (utf8(json).length % PADDING_BLOCK_BYTES);
    const plaintext = utf8(json + ' '.repeat(paddingLength));

    const wire = await this.device.encrypt(peerOf(current.role), plaintext);
    let snapshot;
    try {
      snapshot = await this.device.exportSnapshot();
    } catch (error) {
      this.device = await SignalDevice.load(current.role, current.signal);
      throw error;
    }
    const packet = {
      id: newId(),
      ciphertextBase64: toBase64(wire),
      kind,
      messageId: message?.id ?? null,
    };
    const messages = message === null ? current.messages : boundedMessages([...current.messages, message]);
    const next = {
      ...current,
      outbox: [...current.outbox, packet],
      messages,
      pendingBind: clearPendingBindAction ? null : current.pendingBind,
      signal: snapshot,
      isConnected: markCloseRequested ? false : current.isConnected,
      closeRequested: current.closeRequested || markCloseRequested,
    };
    try {
      await this._setState(next);
    } catch (error) {
      this.device = await SignalDevice.load(current.role, current.signal);
      throw error;
    }
  }

  async _flushOutbox() {
    while (true) {
      const current = this.state;
      if (!current || !current.outbox.length || !current.outgoing) return;
      const packet = current.outbox[0];
      const signer = await RelaySigner.restore(
        current.outgoing.privateKeyPkcs8,
        current.outgoing.publicKeyB64Url,
      );
      await new RelayClient(current.relayUrl).sendMessage(
        current.outgoing.senderId,
        fromBase64(packet.ciphertextBase64),
        signer,
      );
      const latest = this._require();
      const messages = packet.messageId
        ? latest.messages.map((message) =>
            message.id === packet.messageId ? { ...message, status: 'sent' } : message,
          )
        : latest.messages;
      await this._setState({
        ...latest,
        outbox: latest.outbox.filter((entry) => entry.id !== packet.id),
        messages,
        isConnected: latest.closeRequested ? false : latest.isConnected || packet.kind === 'hello',
        closePacketSent: latest.closePacketSent || packet.kind === 'close',
      });
    }
  }

  async _applyIncoming(current, relayMessageId, payload, signalSnapshot) {
    const handledIds = [...current.handledIds, relayMessageId].slice(-MAX_HANDLED_IDS);
    const base = { ...current, handledIds, signal: signalSnapshot };
    if (!payload) return this._withSystem(base, 'Received an unsupported encrypted payload.');

    if (payload.reply && current.role === 'inviter' && !current.outgoing) {
      const reply = payload.reply;
      const senderId = typeof reply?.s === 'string' ? reply.s : '';
      const secret = typeof reply?.k === 'string' ? reply.k : '';
      if (RELAY_ID_PATTERN.test(senderId) && SECRET_PATTERN.test(secret)) {
        let next = base;
        if (validIdentityKey(payload.i)) {
          if (current.peerIdentity && current.peerIdentity !== payload.i) {
            return this._withSystem(base, 'The contact identity changed. The pairing reply was rejected.');
          }
          next = { ...base, peerIdentity: payload.i };
        }
        return {
          ...next,
          pendingBind: { senderId, bindToken: await bindToken(secret), action: 'hello' },
        };
      }
    }

    if (payload.close !== undefined) {
      return {
        ...base,
        isConnected: false,
        closeReceived: true,
        messages: boundedMessages([
          ...base.messages,
          {
            id: newId(),
            text: 'Your contact ended this conversation.',
            outgoing: false,
            status: 'system',
            time: Date.now(),
          },
        ]),
      };
    }

    if (payload.hello) return { ...base, isConnected: true };

    if (payload.image && typeof payload.image === 'object') {
      const image = payload.image;
      const imageMime = typeof image.mime === 'string' ? image.mime.trim().toLowerCase() : '';
      const imageData = typeof image.data === 'string' ? image.data : '';
      let bytes = null;
      try {
        bytes = fromBase64(imageData);
      } catch {
        bytes = null;
      }
      if (IMAGE_MIME_PATTERN.test(imageMime) && bytes && bytes.length > 0 && bytes.length <= MAX_IMAGE_BYTES) {
        return {
          ...base,
          messages: boundedMessages([
            ...base.messages,
            {
              id: incomingMessageId(payload, relayMessageId),
              kind: 'image',
              mime: imageMime,
              image: imageData,
              outgoing: false,
              viewOnce: image.viewOnce === true,
              status: 'received',
              time: Date.now(),
              ...(typeof payload.replyTo === 'string' && MESSAGE_ID_PATTERN.test(payload.replyTo) ? { replyTo: payload.replyTo } : {}),
            },
          ]),
        };
      }
      return this._withSystem(base, 'Rejected an unsupported picture.');
    }

    if (payload.voice && typeof payload.voice === 'object') {
      const voice = payload.voice;
      const audioMime = typeof voice.mime === 'string' ? voice.mime.trim() : '';
      const audioData = typeof voice.data === 'string' ? voice.data : '';
      const seconds = Number(voice.duration);
      let bytes = null;
      try {
        bytes = fromBase64(audioData);
      } catch {
        bytes = null;
      }
      if (
        VOICE_MIME_PATTERN.test(audioMime) &&
        bytes &&
        bytes.length > 0 &&
        bytes.length <= MAX_VOICE_BYTES &&
        Number.isFinite(seconds) &&
        seconds > 0 &&
        seconds <= MAX_VOICE_SECONDS + 2
      ) {
        return {
          ...base,
          messages: boundedMessages([
            ...base.messages,
            {
              id: incomingMessageId(payload, relayMessageId),
              kind: 'voice',
              mime: audioMime,
              duration: Math.round(seconds * 10) / 10,
              audio: audioData,
              outgoing: false,
              status: 'received',
              time: Date.now(),
              ...(typeof payload.replyTo === 'string' && MESSAGE_ID_PATTERN.test(payload.replyTo) ? { replyTo: payload.replyTo } : {}),
            },
          ]),
        };
      }
      return this._withSystem(base, 'Rejected an unsupported voice message.');
    }

    if (payload.reaction && typeof payload.reaction === 'object') {
      const target = typeof payload.reaction.target === 'string' ? payload.reaction.target : '';
      const emoji = typeof payload.reaction.emoji === 'string' ? payload.reaction.emoji : '';
      if (
        !target ||
        target.length > MAX_REACTION_TARGET_LENGTH ||
        (emoji !== '' && !REACTION_EMOJIS.includes(emoji))
      ) {
        return base;
      }
      return { ...base, messages: applyReaction(base.messages, target, emoji) };
    }

    if (payload.seen && typeof payload.seen === 'object') {
      const ids = Array.isArray(payload.seen.ids)
        ? payload.seen.ids.filter((id) => typeof id === 'string' && MESSAGE_ID_PATTERN.test(id))
        : [];
      if (ids.length) {
        return { ...base, messages: applySeen(base.messages, ids) };
      }
      return base;
    }

    if (typeof payload.text === 'string' && payload.text.trim()) {
      return {
        ...base,
                  messages: boundedMessages([
            ...base.messages,
            {
              id: incomingMessageId(payload, relayMessageId),
              text: payload.text,
            outgoing: false,
            status: 'received',
            time: Date.now(),
            ...(typeof payload.replyTo === 'string' && MESSAGE_ID_PATTERN.test(payload.replyTo) ? { replyTo: payload.replyTo } : {}),
          },
        ]),
      };
    }

    return base;
  }

  async _recordRejected(relayMessageId, explanation) {
    const current = this.state;
    if (!current || current.handledIds.includes(relayMessageId)) return;
    await this._setState({
      ...this._withSystem(current, explanation),
      handledIds: [...current.handledIds, relayMessageId].slice(-MAX_HANDLED_IDS),
    });
  }

  async _completeLocalClose() {
    const initial = this._require();
    if (initial.pendingBind) await this._completePendingBind();
    let current = this._require();
    if (current.outgoing && current.outbox.length) await this._flushOutbox();

    current = this._require();
    if (current.outgoing && !current.closePacketSent && !current.outbox.some((p) => p.kind === 'close')) {
      await this._enqueuePayload({ close: 1 }, { kind: 'close', markCloseRequested: true });
      current = this._require();
    }
    if (current.outbox.some((p) => p.kind === 'close')) {
      await this._flushOutbox();
    } else if (!current.outgoing && current.outbox.length) {
      await this._setState({ ...current, outbox: [] });
    }

    current = this._require();
    const signer = await RelaySigner.restore(
      current.inbound.privateKeyPkcs8,
      current.inbound.publicKeyB64Url,
    );
    await new RelayClient(current.relayUrl).deleteQueue(current.inbound.recipientId, signer);
    await this._clearLocal();
  }

  async _closeAfterRemote() {
    const current = this._require();
    const signer = await RelaySigner.restore(
      current.inbound.privateKeyPkcs8,
      current.inbound.publicKeyB64Url,
    );
    await new RelayClient(current.relayUrl).deleteQueue(current.inbound.recipientId, signer);
    await this._clearLocal();
  }

  async _clearLocal() {
    await this.storage.clear();
    this.state = null;
    this.device = null;
    this._emit();
  }
}
