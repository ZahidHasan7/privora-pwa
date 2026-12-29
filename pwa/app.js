import { ConversationEngine, MAX_MEDIA_BYTES, MAX_MEDIA_ITEMS, REACTION_EMOJIS } from './engine.js';
import { normalizeRelayUrl } from './relay.js';
import { IndexedDbStorage } from './storage.js';

const storage = new IndexedDbStorage();
let engine;
let pollTimer = null;
let pollTick = null;
let pollLoopActive = false;
let pollError = '';
let deferredInstallPrompt = null;
const TAB_ID = Math.random().toString(36).slice(2);
const LOCK_NAME = 'privora-conversation';
const LAST_POLL_KEY = 'privora-last-poll';
let channel = null;
try {
  if (typeof BroadcastChannel === 'function') {
    channel = new BroadcastChannel(LOCK_NAME);
    channel.addEventListener('message', () => {
      syncFromStorage();
    });
  }
} catch {
  channel = null;
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

function announceChange() {
  try {
    channel?.postMessage('changed');
  } catch {
    // ignore
  }
}

async function syncFromStorage() {
  if (!engine) return;
  try {
    await engine.sync();
  } catch {
    // A damaged record is reported by the next action or at boot.
  }
}

// Runs one state change at a time across all open tabs and windows.
async function withLock(fn) {
  if (navigator.locks?.request) return navigator.locks.request(LOCK_NAME, fn);
  const key = 'privora-lock';
  for (let attempt = 0; attempt < 100; attempt += 1) {
    let holder = null;
    try {
      holder = JSON.parse(localStorage.getItem(key) || 'null');
    } catch {
      holder = null;
    }
    if (!holder || holder.id === TAB_ID || (holder.exp || 0) < Date.now()) {
      try {
        localStorage.setItem(key, JSON.stringify({ id: TAB_ID, exp: Date.now() + 15000 }));
        const check = JSON.parse(localStorage.getItem(key) || 'null');
        if (check?.id === TAB_ID) {
          try {
            return await fn();
          } finally {
            try {
              const current = JSON.parse(localStorage.getItem(key) || 'null');
              if (current?.id === TAB_ID) localStorage.removeItem(key);
            } catch {
              // ignore
            }
          }
        }
      } catch {
        return fn();
      }
    }
    await sleep(100);
  }
  return fn();
}

// Runs a user action on the newest saved state and tells other tabs to refresh.
async function mutate(fn) {
  let before = 0;
  await withLock(async () => {
    await engine.sync();
    before = engine.state?.rev ?? 0;
    await fn();
  });
  if ((engine.state?.rev ?? 0) !== before) announceChange();
}

function sharedLastPoll() {
  try {
    return Number(localStorage.getItem(LAST_POLL_KEY) || 0);
  } catch {
    return 0;
  }
}

function markPolled() {
  try {
    localStorage.setItem(LAST_POLL_KEY, String(Date.now()));
  } catch {
    // ignore
  }
}

const ui = {
  screen: 'home',
  relayUrl: '',
  relayValid: false,
  inviteCodeDraft: '',
  draft: '',
  loading: false,
  sending: false,
  recording: false,
  recordStart: 0,
  playingId: null,
  reactPickerFor: null,
  replyTo: null,
  viewOncePhoto: false,
  openedViewOnce: null,
  pictureMenuOpen: false,
  gifOpen: false,
  gifQuery: '',
  gifResults: [],
  gifLoading: false,
  gifError: '',
  error: '',
  notice: '',
  safetyNumber: '',
};

const MAX_VOICE_SECONDS = 30;
const MAX_VOICE_BYTES = 64 * 1024;
const MAX_IMAGE_BYTES = 128 * 1024;
const MAX_IMAGE_DIMENSION = 1280;
const IMAGE_MIMES = ['image/jpeg', 'image/png', 'image/webp', 'image/gif'];
let recorder = null;
let recordStream = null;
let recordChunks = [];
let recordTimer = null;
let recordCancelled = false;
let audioPlayer = null;
let audioUrl = null;
let audioProgressTimer = null;

function formatDuration(seconds) {
  const total = Math.max(0, Math.round(Number(seconds) || 0));
  const minutes = Math.floor(total / 60);
  return `${minutes}:${String(total % 60).padStart(2, '0')}`;
}

function formatMessageTime(ms) {
  const date = new Date(Number(ms));
  if (Number.isNaN(date.getTime())) return '';
  const time = date.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
  const sameDay = date.toDateString() === new Date().toDateString();
  return sameDay ? time : `${date.toLocaleDateString()} ${time}`;
}

function replyPreviewText(id) {
  const target = (engine.state?.messages || []).find((item) => item.id === id);
  if (!target) return 'Original message not available';
  if (target.kind === 'image') return 'Picture';
  if (target.kind === 'voice') return 'Voice message';
  const text = String(target.text || '').trim();
  return text ? (text.length > 60 ? text.slice(0, 60) + '…' : text) : 'Message';
}

function bytesToBase64(bytes) {
  let binary = '';
  const chunkSize = 0x8000;
  for (let index = 0; index < bytes.length; index += chunkSize) {
    binary += String.fromCharCode(...bytes.subarray(index, index + chunkSize));
  }
  return btoa(binary);
}

function base64ToBlob(data, mime) {
  const binary = atob(data);
  const bytes = new Uint8Array(binary.length);
  for (let index = 0; index < binary.length; index += 1) bytes[index] = binary.charCodeAt(index);
  return new Blob([bytes], { type: mime || 'audio/webm' });
}

async function decodeImage(file) {
  if (typeof createImageBitmap === 'function') {
    try {
      // Apply the camera angle now, because JPEG re-encoding drops the metadata.
      return await createImageBitmap(file, { imageOrientation: 'from-image' });
    } catch {
      try {
        return await createImageBitmap(file);
      } catch {
        // Fall back to an image element.
      }
    }
  }
  const url = URL.createObjectURL(file);
  try {
    const image = new Image();
    image.src = url;
    await image.decode();
    return image;
  } finally {
    URL.revokeObjectURL(url);
  }
}

// Keeps small supported images as they are. Other pictures are resized and
// re-encoded as JPEG until they fit the message limit.
async function prepareImage(file) {
  if (!file || !String(file.type).startsWith('image/')) throw new Error('Choose a picture file.');
  const original = new Uint8Array(await file.arrayBuffer());
  if (!original.length) throw new Error('The picture is empty.');
  if (IMAGE_MIMES.includes(file.type) && original.length <= MAX_IMAGE_BYTES) {
    return { data: bytesToBase64(original), mime: file.type };
  }
  let source;
  try {
    source = await decodeImage(file);
  } catch {
    throw new Error('This picture format is not supported.');
  }
  const sourceWidth = source.width || source.naturalWidth;
  const sourceHeight = source.height || source.naturalHeight;
  if (!sourceWidth || !sourceHeight) throw new Error('This picture format is not supported.');
  const scale = Math.min(1, MAX_IMAGE_DIMENSION / Math.max(sourceWidth, sourceHeight));
  let width = Math.max(1, Math.round(sourceWidth * scale));
  let height = Math.max(1, Math.round(sourceHeight * scale));
  const canvas = document.createElement('canvas');
  const qualities = [0.82, 0.7, 0.58, 0.46, 0.34];
  try {
    for (let attempt = 0; attempt < 3; attempt += 1) {
      canvas.width = width;
      canvas.height = height;
      const context = canvas.getContext('2d');
      context.fillStyle = '#ffffff';
      context.fillRect(0, 0, width, height);
      context.drawImage(source, 0, 0, width, height);
      for (const quality of qualities) {
        const blob = await new Promise((resolve) => canvas.toBlob(resolve, 'image/jpeg', quality));
        if (blob && blob.size <= MAX_IMAGE_BYTES) {
          return { data: bytesToBase64(new Uint8Array(await blob.arrayBuffer())), mime: 'image/jpeg' };
        }
      }
      width = Math.max(1, Math.round(width * 0.75));
      height = Math.max(1, Math.round(height * 0.75));
    }
  } finally {
    source.close?.();
  }
  throw new Error('This picture is too large. Choose a smaller one.');
}

async function gifRequest(path) {
  const relayUrl = engine.state?.relayUrl;
  if (!relayUrl) throw new Error('The relay address is not available yet.');
  const response = await fetch(`${relayUrl}${path}`);
  if (response.status === 503) throw new Error('GIF search is not set up on the relay yet.');
  if (response.status === 504) throw new Error('GIPHY timed out. Try again.');
  if (response.status === 413) throw new Error('This GIF is too large to send.');
  if (!response.ok) throw new Error('GIPHY is not available right now.');
  return response;
}

async function handleGifSearch() {
  const query = ui.gifQuery.trim();
  if (!query || ui.gifLoading) return;
  ui.gifLoading = true;
  ui.gifError = '';
  render();
  try {
    const response = await gifRequest(`/gifs/search?q=${encodeURIComponent(query)}`);
    const data = await response.json();
    ui.gifResults = Array.isArray(data.gifs) ? data.gifs : [];
    if (!ui.gifResults.length) ui.gifError = 'No GIFs found.';
  } catch (error) {
    ui.gifResults = [];
    ui.gifError = error?.message || 'Could not load GIFs.';
  } finally {
    ui.gifLoading = false;
    render();
  }
}

async function handleGifSelected(gif) {
  if (ui.sending || ui.gifLoading) return;
  ui.gifError = '';
  ui.notice = 'Sending GIF…';
  ui.sending = true;
  render();
  try {
    const response = await gifRequest(gif.gif);
    const bytes = new Uint8Array(await response.arrayBuffer());
    if (!bytes.length || bytes.length > MAX_IMAGE_BYTES) throw new Error('This GIF is too large to send.');
    await mutate(() => engine.sendImage({ data: bytesToBase64(bytes), mime: 'image/gif', viewOnce: false }));
    ui.gifOpen = false;
    ui.gifResults = [];
    ui.gifQuery = '';
  } catch (error) {
    ui.gifError = error?.message || 'The GIF was not sent.';
  } finally {
    ui.sending = false;
    ui.notice = '';
    render();
  }
}

function gifPanel() {
  return h(
    'div',
    { class: 'gif-overlay', role: 'dialog', 'aria-label': 'GIF search' },
    h(
      'div',
      { class: 'gif-sheet' },
      h(
        'div',
        { class: 'gif-head' },
        h('div', { class: 'card-heading', text: 'GIFs from GIPHY' }),
        secondaryButton('Close', () => {
          ui.gifOpen = false;
          ui.gifError = '';
          render();
        }, { className: 'view-once-button' }),
      ),
      h(
        'div',
        { class: 'gif-search-row' },
        h('input', {
          id: 'gif-search-input',
          class: 'text-field',
          type: 'search',
          placeholder: 'Search GIFs',
          value: ui.gifQuery,
          oninput: (event) => {
            ui.gifQuery = event.target.value;
            const button = document.getElementById('gif-search-button');
            if (button) button.disabled = ui.gifLoading || !ui.gifQuery.trim();
          },
          onkeydown: (event) => {
            if (event.key === 'Enter') {
              event.preventDefault();
              handleGifSearch();
            }
          },
        }),
        primaryButton(ui.gifLoading ? '…' : 'Search', handleGifSearch, {
          id: 'gif-search-button',
          disabled: ui.gifLoading || !ui.gifQuery.trim(),
        }),
      ),
      ui.gifError ? h('p', { class: 'body-text', text: ui.gifError }) : null,
      h(
        'div',
        { class: 'gif-grid' },
        ui.gifResults.map((gif) =>
          h(
            'button',
            {
              class: 'gif-item',
              type: 'button',
              'aria-label': `Send GIF ${gif.title || ''}`.trim(),
              onclick: () => handleGifSelected(gif),
            },
            h('img', {
              src: `${engine.state.relayUrl}${gif.preview}`,
              alt: gif.title || 'GIF',
              loading: 'lazy',
            }),
          ),
        ),
      ),
    ),
  );
}

function handlePictureChoice(viewOnce) {
  ui.pictureMenuOpen = false;
  ui.viewOncePhoto = viewOnce === true;
  render();
  setTimeout(() => document.getElementById('image-input')?.click(), 0);
}

function pictureMenu() {
  const connected = Boolean(engine.state?.isConnected);
  return h(
    'div',
    { class: 'gif-overlay', role: 'dialog', 'aria-label': 'Picture options' },
    h(
      'div',
      { class: 'gif-sheet' },
      h(
        'div',
        { class: 'gif-head' },
        h('div', { class: 'card-heading', text: 'Send a picture' }),
        secondaryButton('Close', () => {
          ui.pictureMenuOpen = false;
          render();
        }, { className: 'view-once-button' }),
      ),
      h(
        'div',
        { class: 'button-row' },
        primaryButton('Picture', () => handlePictureChoice(false), {
          disabled: !connected || ui.sending || ui.loading || ui.recording,
        }),
        secondaryButton('View once', () => handlePictureChoice(true), {
          disabled: !connected || ui.sending || ui.loading || ui.recording,
        }),
      ),
    ),
  );
}

async function handleImageSelected(event) {
  const file = event.target.files?.[0];
  event.target.value = '';
  if (!file || ui.sending || ui.recording) {
    if (!file && ui.viewOncePhoto) {
      ui.viewOncePhoto = false;
      render();
    }
    return;
  }
  const viewOnce = ui.viewOncePhoto === true;
  ui.viewOncePhoto = false;
  ui.error = '';
  ui.notice = 'Preparing picture…';
  ui.sending = true;
  render();
  try {
    const prepared = await prepareImage(file);
    ui.notice = '';
    await mutate(() => engine.sendImage({ ...prepared, viewOnce }));
  } catch (error) {
    ui.error = error?.message || 'The picture was not sent.';
    ui.notice = '';
  } finally {
    ui.sending = false;
    render();
  }
}

function pickRecorderMime() {
  if (typeof MediaRecorder === 'undefined') return '';
  const options = ['audio/webm;codecs=opus', 'audio/webm', 'audio/mp4', 'audio/ogg;codecs=opus'];
  for (const option of options) {
    if (MediaRecorder.isTypeSupported?.(option)) return option;
  }
  return '';
}

async function startRecording() {
  if (ui.recording || ui.sending) return;
  ui.error = '';
  if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') {
    ui.error = 'Voice messages are not supported in this browser.';
    render();
    return;
  }
  try {
    recordStream = await navigator.mediaDevices.getUserMedia({ audio: true });
  } catch {
    ui.error = 'Microphone access was blocked. Allow microphone access and try again.';
    render();
    return;
  }
  const mime = pickRecorderMime();
  try {
    recorder = mime
      ? new MediaRecorder(recordStream, { mimeType: mime, audioBitsPerSecond: 16000 })
      : new MediaRecorder(recordStream);
  } catch {
    recordStream.getTracks().forEach((track) => track.stop());
    recordStream = null;
    ui.error = 'Voice recording could not start on this device.';
    render();
    return;
  }
  recordChunks = [];
  recordCancelled = false;
  ui.recording = true;
  ui.recordStart = Date.now();
  recorder.addEventListener('dataavailable', (event) => {
    if (event.data?.size) recordChunks.push(event.data);
  });
  recorder.addEventListener('stop', () => {
    finalizeRecording();
  });
  recorder.start(250);
  recordTimer = setInterval(() => {
    const elapsed = (Date.now() - ui.recordStart) / 1000;
    const label = document.getElementById('record-timer');
    if (label) {
      label.textContent = `Recording… ${formatDuration(Math.floor(elapsed))} / ${formatDuration(MAX_VOICE_SECONDS)}`;
    }
    if (elapsed >= MAX_VOICE_SECONDS) stopRecording(false);
  }, 250);
  render();
}

function stopRecording(cancel = false) {
  if (!recorder) {
    ui.recording = false;
    return;
  }
  if (recorder.state === 'inactive') return;
  recordCancelled = cancel;
  try {
    recorder.stop();
  } catch {
    finalizeRecording();
  }
}

async function finalizeRecording() {
  if (recordTimer) clearInterval(recordTimer);
  recordTimer = null;
  const chunks = recordChunks;
  recordChunks = [];
  const mime = recorder?.mimeType || chunks[0]?.type || 'audio/webm';
  recorder = null;
  if (recordStream) {
    recordStream.getTracks().forEach((track) => track.stop());
    recordStream = null;
  }
  const seconds = Math.min(MAX_VOICE_SECONDS, Math.max(0.1, (Date.now() - ui.recordStart) / 1000));
  ui.recording = false;
  if (recordCancelled) {
    ui.notice = 'Recording cancelled.';
    render();
    return;
  }
  const blob = new Blob(chunks, { type: mime });
  if (!blob.size) {
    ui.error = 'The recording was empty.';
    render();
    return;
  }
  if (blob.size > MAX_VOICE_BYTES) {
    ui.error = 'Voice message is too long. Keep it under 30 seconds.';
    render();
    return;
  }
  ui.sending = true;
  ui.error = '';
  render();
  try {
    const data = bytesToBase64(new Uint8Array(await blob.arrayBuffer()));
    await mutate(() =>
      engine.sendVoice({ data, mime: blob.type || mime, duration: Math.round(seconds * 10) / 10 }),
    );
  } catch (error) {
    ui.error = error?.message || 'The voice message was not sent.';
  } finally {
    ui.sending = false;
    render();
  }
}

function stopPlayback() {
  if (audioProgressTimer) clearInterval(audioProgressTimer);
  audioProgressTimer = null;
  if (audioPlayer) {
    audioPlayer.pause();
    audioPlayer.src = '';
  }
  audioPlayer = null;
  if (audioUrl) {
    URL.revokeObjectURL(audioUrl);
    audioUrl = null;
  }
  ui.playingId = null;
}

function togglePlayback(message) {
  if (ui.playingId === message.id) {
    stopPlayback();
    syncVoiceUI();
    return;
  }
  stopPlayback();
  ui.error = '';
  try {
    const blob = base64ToBlob(message.audio, message.mime);
    audioUrl = URL.createObjectURL(blob);
    audioPlayer = new Audio(audioUrl);
    ui.playingId = message.id;
    audioPlayer.addEventListener('ended', () => {
      stopPlayback();
      syncVoiceUI();
    });
    audioPlayer.addEventListener('error', () => {
      stopPlayback();
      ui.error = 'This voice message cannot be played.';
      render();
    });
    audioProgressTimer = setInterval(updateVoiceTimes, 250);
    audioPlayer.play().catch(() => {
      stopPlayback();
      ui.error = 'Tap play again to hear the voice message.';
      render();
    });
  } catch {
    stopPlayback();
    ui.error = 'This voice message cannot be played.';
    render();
    return;
  }
  syncVoiceUI();
}

function updateVoiceTimes() {
  document.querySelectorAll('.voice-time[data-voice-id]').forEach((element) => {
    const total = Number(element.dataset.duration || 0);
    if (ui.playingId === element.dataset.voiceId && audioPlayer) {
      element.textContent = `${formatDuration(audioPlayer.currentTime)} / ${formatDuration(total)}`;
    } else {
      element.textContent = formatDuration(total);
    }
  });
}

function syncVoiceUI() {
  document.querySelectorAll('.voice-button[data-voice-id]').forEach((button) => {
    button.textContent = ui.playingId === button.dataset.voiceId ? 'Stop' : 'Play';
  });
  updateVoiceTimes();
}

function h(tag, props = {}, ...children) {
  const el = document.createElement(tag);
  for (const [key, value] of Object.entries(props)) {
    if (value === undefined || value === null || value === false) continue;
    if (key === 'class') el.className = value;
    else if (key === 'text') el.textContent = value;
    else if (key === 'value') el.value = value;
    else if (key === 'disabled') el.disabled = Boolean(value);
    else if (key === 'readOnly') el.readOnly = Boolean(value);
    else if (key.startsWith('on') && typeof value === 'function') el.addEventListener(key.slice(2), value);
    else el.setAttribute(key, value === true ? '' : String(value));
  }
  for (const child of children.flat(Infinity)) {
    if (child === undefined || child === null || child === false) continue;
    el.append(child instanceof Node ? child : document.createTextNode(String(child)));
  }
  return el;
}

function defaultRelayUrl() {
  const { protocol, hostname, origin } = window.location;
  if (protocol === 'https:' || hostname === 'localhost' || hostname === '127.0.0.1') return origin;
  return '';
}

function initialScreen(state) {
  if (!state) return 'home';
  if (state.isConnected || state.closeRequested || state.closeReceived) return 'conversation';
  if (state.role === 'inviter' && !state.outgoing) return 'invite';
  return 'conversation';
}

function isStandalone() {
  return window.matchMedia?.('(display-mode: standalone)').matches || window.navigator.standalone === true;
}

function onState(state) {
  if (!state) {
    if (ui.recording) stopRecording(true);
    stopPlayback();
    ui.screen = 'home';
    ui.relayUrl = defaultRelayUrl() || ui.relayUrl;
    ui.safetyNumber = '';
    ui.draft = '';
    ui.inviteCodeDraft = '';
    ui.error = '';
    ui.notice = '';
    pollError = '';
  } else if (state.relayUrl) {
    ui.relayUrl = state.relayUrl;
    if (state.isConnected && ui.screen !== 'verify') ui.screen = 'conversation';
    if (ui.screen === 'join' && state.role === 'joiner') ui.screen = 'conversation';
    if (state.closeRequested || state.closeReceived) ui.screen = 'conversation';
  }
  render();
  if (state) startPolling();
}

function startPolling() {
  if (pollLoopActive) return;
  pollLoopActive = true;
  const tick = async () => {
    pollTimer = null;
    if (!engine?.state) {
      pollLoopActive = false;
      return;
    }
    try {
      let changed = false;
      await withLock(async () => {
        await engine.sync();
        if (!engine?.state) return;
        const beforeRev = engine.state.rev ?? 0;
        // If another tab polled very recently, use the shared saved state only.
        if (Date.now() - sharedLastPoll() > 2500) {
          markPolled();
          await engine.pollOnce();
        }
        changed = (engine.state?.rev ?? 0) !== beforeRev;
      });
      if (changed) announceChange();
      if (pollError) {
        pollError = '';
        render();
      }
    } catch (error) {
      const message = error?.message || 'Relay connection temporarily unavailable.';
      if (message !== pollError) {
        pollError = message;
        render();
      }
    }
    if (engine?.state) pollTimer = setTimeout(tick, 2000);
    else pollLoopActive = false;
  };
  pollTick = tick;
  pollTimer = setTimeout(tick, 0);
}

function wakePoll() {
  if (!pollLoopActive || !pollTimer) return;
  clearTimeout(pollTimer);
  pollTimer = setTimeout(pollTick, 0);
}

async function runAction(fn, loadingMessage = '') {
  ui.error = '';
  ui.notice = loadingMessage;
  ui.loading = true;
  render();
  try {
    await fn();
  } catch (error) {
    ui.error = error?.message || 'The requested action could not be completed.';
    ui.notice = '';
  } finally {
    ui.loading = false;
    render();
  }
}

async function handleCreate() {
  await runAction(async () => {
    ui.screen = 'invite';
    await mutate(() => engine.createInvitation(ui.relayUrl));
    ui.notice = 'Invitation created. Share it privately; it expires after 24 hours.';
  }, 'Creating encrypted invitation…');
}

async function handleJoin() {
  await runAction(async () => {
    await mutate(() => engine.joinInvitation(ui.inviteCodeDraft));
    ui.inviteCodeDraft = '';
  }, 'Verifying invitation and establishing the Signal session…');
}

async function handleSend() {
  if (ui.sending || !ui.draft.trim()) return;
  ui.sending = true;
  ui.error = '';
  render();
  try {
    await mutate(() => engine.sendText(ui.draft, ui.replyTo));
    ui.draft = '';
    ui.replyTo = null;
  } catch (error) {
    ui.error = error?.message || 'The message was not sent.';
  } finally {
    ui.sending = false;
    render();
  }
}

async function handleReaction(messageId, emoji) {
  ui.reactPickerFor = null;
  ui.error = '';
  try {
    await mutate(() => engine.sendReaction(messageId, emoji));
  } catch (error) {
    ui.error = error?.message || 'The reaction was not sent.';
  }
  render();
}

async function handleVerify() {
  ui.screen = 'verify';
  ui.safetyNumber = '';
  ui.error = '';
  ui.notice = '';
  ui.loading = true;
  render();
  try {
    await mutate(async () => {
      ui.safetyNumber = await engine.safetyNumber();
    });
  } catch (error) {
    ui.error = error?.message || 'The safety number is not available.';
  } finally {
    ui.loading = false;
    render();
  }
}

async function handleEnd() {
  if (!window.confirm('End this conversation on both devices?')) return;
  ui.error = '';
  ui.notice = 'Ending conversation…';
  ui.loading = true;
  render();
  try {
    await mutate(() => engine.endConversation());
    ui.notice = '';
  } catch (error) {
    ui.error = error?.message || 'The relay could not be reached. Closing will be retried.';
  } finally {
    ui.loading = false;
    render();
  }
}

async function handleClearMedia() {
  if (!window.confirm('Remove all pictures and voice messages from this device? Text messages stay.')) return;
  ui.error = '';
  ui.notice = 'Removing saved media…';
  render();
  try {
    await mutate(() => engine.clearMedia());
    ui.notice = 'Pictures and voice messages removed from this device.';
  } catch (error) {
    ui.notice = '';
    ui.error = error?.message || 'Could not remove saved media.';
  }
  render();
}

async function handleDiscard() {
  if (!window.confirm('Remove this conversation from this device only? The relay queue is not deleted.')) return;
  try {
    await mutate(() => engine.discardLocally());
  } catch (error) {
    ui.error = error?.message || 'Could not remove local state.';
    render();
  }
}

function validateRelayInput() {
  try {
    normalizeRelayUrl(ui.relayUrl);
    ui.relayValid = true;
    ui.error = '';
    ui.notice = 'Relay address format is valid.';
  } catch (error) {
    ui.relayValid = false;
    ui.error = error.message;
    ui.notice = '';
  }
  render();
}

async function copyInvite() {
  const code = engine.state?.localInviteCode;
  if (!code) return;
  try {
    await navigator.clipboard.writeText(code);
    ui.notice = 'Invitation code copied.';
    ui.error = '';
  } catch {
    ui.error = 'Could not copy. Select the code and copy it manually.';
  }
  render();
}

async function shareInvite() {
  const code = engine.state?.localInviteCode;
  if (!code) return;
  try {
    await navigator.share({ title: 'PRIVORA invitation', text: code });
  } catch (error) {
    if (error?.name !== 'AbortError') {
      ui.error = 'Sharing is not available on this device.';
      render();
    }
  }
}

async function promptInstall() {
  if (!deferredInstallPrompt) return;
  deferredInstallPrompt.prompt();
  try {
    await deferredInstallPrompt.userChoice;
  } catch {
    // ignore
  }
  deferredInstallPrompt = null;
  render();
}

const THEME_KEY = 'privora-theme';

function storedTheme() {
  try {
    const value = localStorage.getItem(THEME_KEY);
    return value === 'dark' || value === 'light' ? value : null;
  } catch {
    return null;
  }
}

function systemPrefersDark() {
  return Boolean(window.matchMedia?.('(prefers-color-scheme: dark)').matches);
}

function currentTheme() {
  return storedTheme() || (systemPrefersDark() ? 'dark' : 'light');
}

function applyTheme() {
  const dark = currentTheme() === 'dark';
  document.documentElement.setAttribute('data-theme', dark ? 'dark' : 'light');
  const meta = document.getElementById('theme-color');
  if (meta) meta.setAttribute('content', dark ? '#000000' : '#1F5147');
}

function toggleTheme() {
  const next = currentTheme() === 'dark' ? 'light' : 'dark';
  try {
    localStorage.setItem(THEME_KEY, next);
  } catch {
    // ignore
  }
  applyTheme();
  render();
}

applyTheme();
try {
  window.matchMedia?.('(prefers-color-scheme: dark)').addEventListener('change', () => {
    if (!storedTheme()) {
      applyTheme();
      render();
    }
  });
} catch {
  // Older browsers use the saved theme only.
}

function brandHeader(eyebrow, onBack = null, showInstall = false) {
  const dark = currentTheme() === 'dark';
  return h(
    'header',
    { class: 'brand-header' },
    onBack ? h('button', { class: 'back-button', type: 'button', onclick: onBack, text: '← Back' }) : null,
    h(
      'div',
      { class: 'brand-row' },
      h('div', { class: 'brand-mark', text: 'P' }),
      h(
        'div',
        {},
        h('div', { class: 'brand-name', text: 'PRIVORA' }),
        h('div', { class: 'brand-eyebrow', text: eyebrow }),
      ),
      h(
        'div',
        { class: 'brand-actions' },
        h('button', {
          class: 'theme-button',
          type: 'button',
          onclick: toggleTheme,
          'aria-label': dark ? 'Switch to light theme' : 'Switch to dark theme',
          text: dark ? 'Light' : 'Dark',
        }),
        showInstall && deferredInstallPrompt
          ? h('button', { class: 'install-button', type: 'button', onclick: promptInstall, text: 'Install app' })
          : null,
      ),
    ),
  );
}

function titleBlock(title, subtitle) {
  return h(
    'section',
    { class: 'title-block' },
    h('h1', { text: title }),
    h('p', { text: subtitle }),
  );
}

function statusCard(message, isError = false) {
  return h(
    'div',
    { class: `status-card ${isError ? 'status-error' : 'status-warning'}` },
    h('span', { class: 'status-dot' }),
    h('span', { text: message }),
  );
}

function surfaceCard(...children) {
  return h('section', { class: 'surface-card' }, children.flat(Infinity));
}

function primaryButton(text, onclick, { disabled = false, id = null, type = 'button' } = {}) {
  return h('button', { class: 'primary-button', type, id, onclick, disabled, text });
}

function secondaryButton(text, onclick, { disabled = false, className = '' } = {}) {
  return h('button', {
    class: ['secondary-button', className].filter(Boolean).join(' '),
    type: 'button',
    onclick,
    disabled,
    text,
  });
}

function compactButton(text, onclick, { disabled = false } = {}) {
  return secondaryButton(text, onclick, { disabled, className: 'chat-action' });
}

function statusLine(state) {
  if (ui.error) return statusCard(ui.error, true);
  if (pollError) return statusCard(pollError, true);
  if (ui.notice) return statusCard(ui.notice, false);
  return null;
}

function homeScreen() {
  const state = engine.state;
  const children = [
    brandHeader('END-TO-END ENCRYPTED CHAT', null, true),
    titleBlock(
      'Your conversations stay yours.',
      'Private, account-free messaging with Signal protocol encryption between devices.',
    ),
  ];
  if (state) {
    children.push(
      statusCard(
        state.isConnected
          ? 'Your encrypted conversation is active on this device.'
          : 'A conversation is saved on this device and is still pairing or reconnecting.',
      ),
      primaryButton('Resume conversation', () => {
        ui.error = '';
        ui.notice = '';
        ui.screen = state.isConnected || state.role === 'joiner' ? 'conversation' : 'invite';
        render();
      }),
    );
  } else {
    const builtInRelay = defaultRelayUrl();
    children.push(
      surfaceCard(
        h('div', { class: 'section-label', text: 'RELAY CONNECTION' }),
        builtInRelay
          ? h('p', {
              class: 'body-text',
              text: `This app uses its built-in relay at ${ui.relayUrl || builtInRelay}. You do not need to enter or validate an address.`,
            })
          : [
              h('p', {
                class: 'body-text',
                text: 'The relay delivers encrypted packets. It does not receive message plaintext, but it can observe metadata such as IP address, timing and packet size.',
              }),
              h('label', { class: 'field-label', for: 'relay-url', text: 'HTTPS relay URL' }),
              h('input', {
                id: 'relay-url',
                class: 'text-field',
                type: 'url',
                inputmode: 'url',
                autocomplete: 'off',
                autocapitalize: 'off',
                spellcheck: 'false',
                placeholder: 'https://relay.example.com',
                value: ui.relayUrl,
                oninput: (event) => {
                  ui.relayUrl = event.target.value;
                  ui.relayValid = false;
                },
              }),
              secondaryButton('Validate relay address', validateRelayInput, { disabled: ui.loading }),
              ui.relayValid ? h('p', { class: 'hint-text', text: 'Relay URL format looks valid.' }) : null,
            ],
      ),
      h(
        'div',
        { class: 'action-group' },
        h('div', { class: 'section-label', text: 'START A PRIVATE CONVERSATION' }),
        primaryButton('Create a one-time invitation', () => {
          ui.error = '';
          ui.notice = '';
          ui.screen = 'invite';
          render();
        }),
        secondaryButton('Join with an invitation code', () => {
          ui.error = '';
          ui.notice = '';
          ui.screen = 'join';
          render();
        }),
      ),
    );
  }
  children.push(
    statusLine(),
    surfaceCard(
      h('div', { class: 'section-label', text: 'PRIVACY MODEL' }),
      h('div', { class: 'card-heading', text: 'End-to-end encryption' }),
      h('p', {
        class: 'body-text',
        text: 'Messages are encrypted on this device before they reach the relay. The relay stores ciphertext only.',
      }),
      h('div', { class: 'card-heading', text: 'Local state' }),
      h('p', {
        class: 'body-text',
        text: 'Keys, ratchet state, queued packets and chat history stay in this browser profile. Protect this phone with a screen lock.',
      }),
    ),
    h('p', {
      class: 'fine-print',
      text: isStandalone()
        ? 'PRIVORA • INSTALLED WEB APP • PROTOTYPE'
        : 'PRIVORA • WEB APP PROTOTYPE • NOT SECURITY-REVIEWED',
    }),
  );
  return h('main', { class: 'screen scroll-screen' }, children);
}

function inviteScreen() {
  const state = engine.state;
  const code = state?.localInviteCode || '';
  const children = [
    brandHeader('NEW CONVERSATION', () => {
      ui.error = '';
      ui.notice = '';
      ui.screen = state ? 'home' : 'home';
      render();
    }),
    titleBlock(
      code ? 'Share your invitation.' : 'Create an invitation.',
      'Create a single-use encrypted invitation. The code expires after 24 hours and should be shared privately.',
    ),
  ];
  if (!code) {
    children.push(
      surfaceCard(
        h('div', { class: 'card-heading', text: 'Invitation details' }),
        h('p', {
          class: 'body-text',
          text: 'The Signal pre-key bundle is encrypted before it reaches the relay. The relay can still observe connection metadata, timing and packet sizes. Compare safety numbers after pairing.',
        }),
      ),
    );
  } else {
    children.push(
      surfaceCard(
        h('div', { class: 'card-heading', text: 'One-time invitation code' }),
        h('textarea', {
          class: 'code-field',
          readOnly: true,
          rows: '5',
          value: code,
          'aria-label': 'One-time invitation code',
        }),
        h(
          'div',
          { class: 'button-row' },
          secondaryButton('Copy invitation code', copyInvite),
          typeof navigator.share === 'function' ? secondaryButton('Share', shareInvite) : null,
        ),
        h('p', {
          class: 'hint-text',
          text: 'Send this code to your contact in a private channel. Wait here until the other device joins.',
        }),
      ),
    );
  }
  children.push(
    statusLine(),
    !code
      ? surfaceCard(
          h('div', { class: 'card-heading', text: 'Relay' }),
          h('p', { class: 'body-text', text: ui.relayUrl || 'No relay address set. Go back and enter an HTTPS relay URL.' }),
        )
      : null,
    code
      ? null
      : primaryButton(ui.loading ? 'Creating invitation…' : 'Create secure invitation', handleCreate, {
          disabled: ui.loading,
        }),
  );
  return h('main', { class: 'screen scroll-screen' }, children);
}

function joinScreen() {
  return h(
    'main',
    { class: 'screen scroll-screen' },
    brandHeader('JOIN CONVERSATION', () => {
      ui.error = '';
      ui.notice = '';
      ui.screen = 'home';
      render();
    }),
    titleBlock(
      'Enter an invite code.',
      'Paste the one-time invitation shared by your contact. The app verifies its identity hash before creating a session.',
    ),
    surfaceCard(
      h('div', { class: 'card-heading', text: 'One-time code' }),
      h('textarea', {
        id: 'invite-input',
        class: 'code-field',
        rows: '5',
        placeholder: 'Paste INVITE code here',
        'aria-label': 'Invitation code',
        value: ui.inviteCodeDraft,
        oninput: (event) => {
          ui.inviteCodeDraft = event.target.value;
          const button = document.getElementById('join-button');
          if (button) button.disabled = ui.loading || !ui.inviteCodeDraft.trim();
        },
      }),
      h('p', {
        class: 'hint-text',
        text: 'Only HTTPS relay URLs are accepted. The sealed Signal bundle is checked before the remote identity is trusted.',
      }),
    ),
    statusLine(),
    primaryButton(
      ui.loading ? 'Connecting securely…' : 'Connect securely',
      handleJoin,
      { id: 'join-button', disabled: ui.loading || !ui.inviteCodeDraft.trim() },
    ),
  );
}

function linkifyText(text) {
  const urlPattern = /(https?:\/\/[^\s<]+|www\.[^\s<]+)/gi;
  const nodes = [];
  let last = 0;
  let match;
  while ((match = urlPattern.exec(text)) !== null) {
    if (match.index > last) nodes.push(document.createTextNode(text.slice(last, match.index)));
    let url = match[0];
    let trailing = '';
    while (url.length > 0 && '.,!?;:'.includes(url[url.length - 1])) {
      trailing = url[url.length - 1] + trailing;
      url = url.slice(0, -1);
    }
    if (url) {
      const href = url.toLowerCase().startsWith('www.') ? `https://${url}` : url;
      const link = document.createElement('a');
      link.href = href;
      link.textContent = url;
      link.target = '_blank';
      link.rel = 'noopener noreferrer';
      link.className = 'message-link';
      nodes.push(link);
    } else {
      nodes.push(document.createTextNode(match[0]));
    }
    if (trailing) nodes.push(document.createTextNode(trailing));
    last = match.index + match[0].length;
  }
  if (last < text.length) nodes.push(document.createTextNode(text.slice(last)));
  return nodes;
}

function messageBubble(message) {
  if (message.status === 'system') {
    return h('div', { class: 'system-row' }, h('span', { text: message.text }));
  }
  const outgoing = Boolean(message.outgoing);
  const removed = Boolean(message.mediaRemoved);
  const viewOnceOpen = ui.openedViewOnce === message.id;
  const body =
    message.kind === 'image'
      ? message.viewOnce
        ? outgoing
          ? h('div', { class: 'message-text', text: 'View once photo · Sent' })
          : message.image && !message.viewed
          ? viewOnceOpen
            ? h(
                'div',
                { class: 'view-once' },
                h('img', {
                  class: 'message-image',
                  src: `data:${message.mime};base64,${message.image}`,
                  alt: 'View once photo',
                }),
                h('button', {
                  class: 'secondary-button view-once-button',
                  type: 'button',
                  text: 'Close photo',
                  onclick: async () => {
                    ui.openedViewOnce = null;
                    await mutate(() => engine.openViewOnce(message.id));
                    render();
                  },
                }),
              )
            : h('button', {
                class: 'secondary-button view-once-button',
                type: 'button',
                text: 'View once photo · Tap to view',
                onclick: () => {
                  ui.openedViewOnce = message.id;
                  render();
                },
              })
          : h('div', {
              class: 'message-text',
              text: message.viewed ? 'Photo · Opened' : 'View once photo · Not available',
            })
        : removed
        ? h('div', { class: 'message-text', text: 'Picture removed to save space.' })
        : h('img', {
            class: 'message-image',
            src: `data:${message.mime};base64,${message.image}`,
            alt: 'Encrypted picture',
            loading: 'lazy',
          })
      : message.kind === 'voice'
      ? removed
        ? h('div', { class: 'message-text', text: 'Voice message removed to save space.' })
        : h(
            'div',
            { class: 'voice-message' },
            h('button', {
              class: 'voice-button',
              type: 'button',
              'data-voice-id': message.id,
              'aria-label': 'Play voice message',
              onclick: () => togglePlayback(message),
              text: 'Play',
            }),
            h('span', {
              class: 'voice-time',
              'data-voice-id': message.id,
              'data-duration': String(message.duration || 0),
              text: formatDuration(message.duration || 0),
            }),
            h('span', { class: 'voice-label', text: 'Voice' }),
          )
      : h('div', { class: 'message-text' }, ...linkifyText(message.text));
  const replySnippetText = replyPreviewText(message.replyTo);
  const timeLabel = formatMessageTime(message.time);
  const meta = timeLabel ? `${timeLabel} · ${message.status.toUpperCase()}` : message.status.toUpperCase();
  const pickerOpen = ui.reactPickerFor === message.id;
  const reactionRow = h(
    'div',
    { class: 'reaction-row' },
    message.reaction
      ? h('button', {
          class: 'reaction-chip',
          type: 'button',
          title: 'Remove reaction',
          'aria-label': `Remove reaction ${message.reaction}`,
          onclick: () => handleReaction(message.id, ''),
          text: message.reaction,
        })
      : null,
    message.reaction === '❤️' || message.reaction === '😍'
      ? h('span', { class: 'float-heart', text: message.reaction })
      : null,
    pickerOpen
      ? h(
          'div',
          { class: 'reaction-picker' },
          REACTION_EMOJIS.map((emoji) =>
            h('button', {
              class: `reaction-choice ${message.reaction === emoji ? 'selected' : ''}`.trim(),
              type: 'button',
              'aria-label': `React with ${emoji}`,
              onclick: () => handleReaction(message.id, emoji),
              text: emoji,
            }),
          ),
        )
      : h('button', {
          class: 'reaction-add',
          type: 'button',
          'aria-label': 'Add reaction',
          onclick: () => {
            ui.reactPickerFor = ui.reactPickerFor === message.id ? null : message.id;
            render();
          },
          text: '＋ React',
        }),
    h('button', {
      class: 'reaction-add',
      type: 'button',
      'aria-label': 'Reply to message',
      onclick: () => {
        ui.replyTo = message.id;
        render();
      },
      text: '↩ Reply',
    }),
  );
  return h(
    'div',
    { class: `message-row ${outgoing ? 'message-outgoing' : 'message-incoming'}` },
    h(
      'div',
      { class: `message-stack ${outgoing ? 'message-stack-outgoing' : ''}`.trim() },
      h(
        'div',
        { class: `message-bubble ${outgoing ? 'bubble-outgoing' : 'bubble-incoming'}` },
        message.replyTo
          ? h('div', { class: 'reply-quote', text: replySnippetText })
          : null,
        body,
        h('div', { class: 'message-meta', text: meta }),
      ),
      reactionRow,
    ),
  );
}

function conversationScreen() {
  const state = engine.state;
  if (!state) return homeScreen();
  const connected = Boolean(state.isConnected);
  const hasMedia = state.messages.some((message) => message.image || message.audio);
  const statusMessage = state.closeRequested
    ? 'Closing conversation. Waiting for relay cleanup to finish.'
    : state.closeReceived
      ? 'Your contact ended this conversation.'
      : connected
        ? 'End-to-end encrypted session connected.'
        : state.role === 'inviter'
          ? 'Invitation is active. Waiting for the other device to join.'
          : 'Secure pairing started. Waiting for the inviter to confirm the session.';

  const messagesEl = h(
    'div',
    { id: 'messages', class: 'messages' },
    state.messages.length
      ? state.messages.map(messageBubble)
      : null,
  );

  return h(
    'main',
    { class: 'screen chat-screen' },
    brandHeader('PRIVATE CHAT', () => {
      ui.error = '';
      ui.notice = '';
      ui.screen = 'home';
      render();
    }),
    h(
      'div',
      { class: 'chat-heading' },
      h(
        'div',
        {},
        h('div', { class: 'chat-title', text: 'Conversation' }),
        h('div', { class: 'chat-subtitle', text: connected ? 'End-to-end encrypted session' : 'Secure pairing in progress' }),
      ),
      h('div', { class: 'chat-state', text: connected ? 'CONNECTED' : 'CONNECTING' }),
    ),
    statusCard(statusMessage),
    ui.error || pollError ? statusCard(ui.error || pollError, true) : null,
    !connected && state.messages.length === 0
      ? surfaceCard(
          h('div', { class: 'card-heading', text: 'Pairing securely' }),
          h('p', {
            class: 'body-text',
            text: 'PRIVORA is completing the invitation handshake. Messages stay unavailable until both devices confirm the session.',
          }),
        )
      : null,
    messagesEl,
    ui.replyTo
      ? h(
          'div',
          { class: 'reply-preview' },
          h('span', {
            class: 'reply-preview-text',
            text: `Replying to: ${replyPreviewText(ui.replyTo)}`,
          }),
          h('button', {
            class: 'reply-preview-cancel',
            type: 'button',
            'aria-label': 'Cancel reply',
            onclick: () => {
              ui.replyTo = null;
              render();
            },
            text: '×',
          }),
        )
      : null,
    h(
      'div',
      { class: 'composer-row' },
      h('textarea', {
        id: 'draft-input',
        class: 'text-field draft-field',
        rows: '1',
        placeholder: connected ? 'Write an encrypted message' : 'Available after secure pairing',
        value: ui.draft,
        disabled: !connected || ui.sending || ui.recording,
        'aria-label': 'Encrypted message',
        oninput: (event) => {
          const field = event.target;
          ui.draft = field.value;
          field.style.height = 'auto';
          field.style.height = `${Math.min(field.scrollHeight, 110)}px`;
          const button = document.getElementById('send-button');
          if (button) button.disabled = !connected || ui.sending || !ui.draft.trim();
        },
      }),
      primaryButton(ui.sending ? '…' : 'Send', handleSend, {
        id: 'send-button',
        disabled: !connected || ui.sending || ui.recording || !ui.draft.trim(),
      }),
    ),
    h(
      'div',
      { class: 'chat-actions' },
      compactButton('🎤 Voice', startRecording, {
        disabled: !connected || ui.sending || ui.loading || ui.recording,
      }),
      compactButton('📷 Picture', () => {
        ui.pictureMenuOpen = true;
        ui.gifOpen = false;
        render();
      }, {
        disabled: !connected || ui.sending || ui.loading || ui.recording,
      }),
      compactButton('🎞 GIF', () => {
        ui.gifOpen = !ui.gifOpen;
        ui.gifError = '';
        render();
      }, {
        disabled: !connected || ui.sending || ui.loading || ui.recording,
      }),
      compactButton('🔐 Verify', handleVerify, { disabled: ui.loading }),
    ),
    ui.recording
      ? h(
          'div',
          { class: 'recording-row' },
          h('span', {
            id: 'record-timer',
            class: 'recording-timer',
            text: `Recording… 0:00 / ${formatDuration(MAX_VOICE_SECONDS)}`,
          }),
          h('button', {
            class: 'primary-button',
            type: 'button',
            onclick: () => stopRecording(false),
            text: 'Stop and send',
          }),
          h('button', {
            class: 'secondary-button',
            type: 'button',
            onclick: () => stopRecording(true),
            text: 'Cancel recording',
          }),
        )
      : null,
    h(
      'div',
      { class: 'chat-footer' },
      h('button', {
        class: 'link-button',
        type: 'button',
        disabled: ui.loading,
        text: 'End conversation',
        onclick: handleEnd,
      }),
      hasMedia
        ? h('button', {
            class: 'link-button',
            type: 'button',
            disabled: ui.loading,
            text: 'Delete pictures and voice',
            onclick: handleClearMedia,
          })
        : null,
      h('button', {
        class: 'link-button',
        type: 'button',
        text: 'Discard conversation on this device only',
        onclick: handleDiscard,
      }),
    ),
    hasMedia
      ? h('p', {
          class: 'hint-text',
          text: `Pictures and voice are saved on this device up to ${MAX_MEDIA_BYTES / (1024 * 1024)} MB or ${MAX_MEDIA_ITEMS} items. Older ones are removed first.`,
        })
      : null,
    ui.pictureMenuOpen ? pictureMenu() : null,
    ui.gifOpen ? gifPanel() : null,
  );
}

function verifyScreen() {
  return h(
    'main',
    { class: 'screen scroll-screen' },
    brandHeader('IDENTITY VERIFICATION', () => {
      ui.error = '';
      ui.notice = '';
      ui.screen = 'conversation';
      render();
    }),
    titleBlock(
      'Verify your contact.',
      'Compare the complete safety number with your contact in person or through a separate trusted channel. Never rely on a number sent in this chat.',
    ),
    surfaceCard(
      h('div', { class: 'card-heading', text: 'Signal safety number' }),
      h('div', {
        class: 'safety-number',
        text: ui.safetyNumber || (ui.loading ? 'Generating…' : 'Not available'),
      }),
      h('p', {
        class: 'body-text',
        text: 'A safety number is derived from both identity keys and participant names. Any change should be treated as a security warning until it is re-verified.',
      }),
    ),
    statusLine(),
    primaryButton(ui.loading ? 'Generating…' : 'Refresh safety number', handleVerify, { disabled: ui.loading }),
  );
}

function buildScreen() {
  switch (ui.screen) {
    case 'invite':
      return inviteScreen();
    case 'join':
      return joinScreen();
    case 'conversation':
      return conversationScreen();
    case 'verify':
      return verifyScreen();
    default:
      return homeScreen();
  }
}

function render() {
  const active = document.activeElement;
  const activeId = active && active.id ? active.id : null;
  const selectionStart = active && typeof active.selectionStart === 'number' ? active.selectionStart : null;
  const selectionEnd = active && typeof active.selectionEnd === 'number' ? active.selectionEnd : null;
  const previousMessages = document.getElementById('messages');
  const wasAtBottom = !previousMessages || isNearBottom(previousMessages);
  const root = document.getElementById('app');
  root.replaceChildren(buildScreen());
  syncVoiceUI();
  const messages = document.getElementById('messages');
  if (messages) {
    if (wasAtBottom) messages.scrollTop = messages.scrollHeight;
    watchMessages(messages);
  }
  if (activeId) {
    const element = document.getElementById(activeId);
    if (element) {
      element.focus({ preventScroll: true });
      if (selectionStart !== null && typeof element.setSelectionRange === 'function') {
        try {
          element.setSelectionRange(selectionStart, selectionEnd);
        } catch {
          // ignore
        }
      }
    }
  }
}

let messagesObserver = null;

function isNearBottom(messages) {
  return messages.scrollHeight - messages.scrollTop - messages.clientHeight < 80;
}

function watchMessages(messages) {
  if (messagesObserver) messagesObserver.disconnect();
  if (typeof ResizeObserver !== 'function') return;
  messagesObserver = new ResizeObserver(() => {
    if (isNearBottom(messages)) messages.scrollTop = messages.scrollHeight;
  });
  messagesObserver.observe(messages);
  Array.from(messages.children).forEach((child) => messagesObserver.observe(child));
}

function ensureImageInput() {
  if (document.getElementById('image-input')) return;
  const input = document.createElement('input');
  input.id = 'image-input';
  input.type = 'file';
  input.accept = 'image/*';
  input.className = 'hidden-file-input';
  input.setAttribute('aria-hidden', 'true');
  input.tabIndex = -1;
  input.addEventListener('change', handleImageSelected);
  input.addEventListener('cancel', () => {
    if (ui.viewOncePhoto) {
      ui.viewOncePhoto = false;
      render();
    }
  });
  document.body.append(input);
}

async function boot() {
  ensureImageInput();
  engine = new ConversationEngine({ storage, onState });
  try {
    const saved = await engine.init();
    if (saved) {
      ui.relayUrl = saved.relayUrl;
      ui.screen = initialScreen(saved);
    } else {
      ui.relayUrl = defaultRelayUrl();
    }
  } catch (error) {
    ui.error = error?.message || 'Saved conversation data is damaged.';
  }
  render();
  if (engine.state) startPolling();
}

window.addEventListener('beforeinstallprompt', (event) => {
  event.preventDefault();
  deferredInstallPrompt = event;
  render();
});

window.addEventListener('appinstalled', () => {
  deferredInstallPrompt = null;
  render();
});

if ('serviceWorker' in navigator) {
  window.addEventListener('load', () => {
    navigator.serviceWorker.register('./sw.js').catch(() => {});
  });
}

document.addEventListener('visibilitychange', () => {
  if (!document.hidden) syncFromStorage();
  wakePoll();
});
window.addEventListener('pageshow', () => {
  syncFromStorage();
  wakePoll();
});
window.addEventListener('focus', () => {
  syncFromStorage();
  wakePoll();
});

boot();
