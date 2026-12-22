import { ConversationEngine } from './engine.js';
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
  error: '',
  notice: '',
  safetyNumber: '',
};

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
    ui.screen = 'home';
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
    await mutate(() => engine.sendText(ui.draft));
    ui.draft = '';
  } catch (error) {
    ui.error = error?.message || 'The message was not sent.';
  } finally {
    ui.sending = false;
    render();
  }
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

function brandHeader(eyebrow, onBack = null, showInstall = false) {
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
      showInstall && deferredInstallPrompt
        ? h('button', { class: 'install-button', type: 'button', onclick: promptInstall, text: 'Install app' })
        : null,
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

function secondaryButton(text, onclick, { disabled = false } = {}) {
  return h('button', { class: 'secondary-button', type: 'button', onclick, disabled, text });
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
    children.push(
      surfaceCard(
        h('div', { class: 'section-label', text: 'RELAY CONNECTION' }),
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

function messageBubble(message) {
  if (message.status === 'system') {
    return h('div', { class: 'system-row' }, h('span', { text: message.text }));
  }
  const outgoing = Boolean(message.outgoing);
  return h(
    'div',
    { class: `message-row ${outgoing ? 'message-outgoing' : 'message-incoming'}` },
    h(
      'div',
      { class: `message-bubble ${outgoing ? 'bubble-outgoing' : 'bubble-incoming'}` },
      h('div', { class: 'message-text', text: message.text }),
      h('div', { class: 'message-meta', text: message.status.toUpperCase() }),
    ),
  );
}

function conversationScreen() {
  const state = engine.state;
  if (!state) return homeScreen();
  const connected = Boolean(state.isConnected);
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
    h('textarea', {
      id: 'draft-input',
      class: 'text-field draft-field',
      rows: '2',
      placeholder: connected ? 'Write an encrypted message' : 'Available after secure pairing',
      value: ui.draft,
      disabled: !connected || ui.sending,
      'aria-label': 'Encrypted message',
      oninput: (event) => {
        ui.draft = event.target.value;
        const button = document.getElementById('send-button');
        if (button) button.disabled = !connected || ui.sending || !ui.draft.trim();
      },
    }),
    primaryButton(
      ui.sending ? 'Sending…' : 'Send encrypted message',
      handleSend,
      { id: 'send-button', disabled: !connected || ui.sending || !ui.draft.trim() },
    ),
    secondaryButton('Verify safety number', handleVerify, { disabled: ui.loading }),
    secondaryButton('End conversation', handleEnd, { disabled: ui.loading }),
    h('button', {
      class: 'link-button',
      type: 'button',
      text: 'Discard conversation on this device only',
      onclick: handleDiscard,
    }),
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
  const root = document.getElementById('app');
  root.replaceChildren(buildScreen());
  const messages = document.getElementById('messages');
  if (messages) messages.scrollTop = messages.scrollHeight;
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

async function boot() {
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
