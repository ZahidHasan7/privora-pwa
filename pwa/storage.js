// IndexedDB storage for one saved conversation. One record keeps app state and
// the LibSignal store snapshot together, so each put is a single atomic commit.

const DB_NAME = 'privora-pwa';
const DB_VERSION = 1;
const STORE = 'kv';
const CONVERSATION_KEY = 'conversation';

let dbPromise = null;

function openDb() {
  if (!dbPromise) {
    dbPromise = new Promise((resolve, reject) => {
      const request = indexedDB.open(DB_NAME, DB_VERSION);
      request.onupgradeneeded = () => {
        if (!request.result.objectStoreNames.contains(STORE)) request.result.createObjectStore(STORE);
      };
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(request.error ?? new Error('Could not open local storage.'));
    });
  }
  return dbPromise;
}

export class IndexedDbStorage {
  async get() {
    const db = await openDb();
    return new Promise((resolve, reject) => {
      const request = db.transaction(STORE, 'readonly').objectStore(STORE).get(CONVERSATION_KEY);
      request.onsuccess = () => resolve(request.result ?? null);
      request.onerror = () => reject(request.error ?? new Error('Could not read local storage.'));
    });
  }

  async set(value) {
    const db = await openDb();
    return new Promise((resolve, reject) => {
      const tx = db.transaction(STORE, 'readwrite');
      tx.objectStore(STORE).put(value, CONVERSATION_KEY);
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error ?? new Error('Could not save local state.'));
      tx.onabort = () => reject(tx.error ?? new Error('Could not save local state.'));
    });
  }

  async clear() {
    const db = await openDb();
    return new Promise((resolve, reject) => {
      const tx = db.transaction(STORE, 'readwrite');
      tx.objectStore(STORE).delete(CONVERSATION_KEY);
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error ?? new Error('Could not clear local state.'));
      tx.onabort = () => reject(tx.error ?? new Error('Could not clear local state.'));
    });
  }
}
