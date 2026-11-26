// Хранилище записей в IndexedDB браузера (аналог папки Music и файлов-спутников в Android).
// Одна запись — один объект:
// { id, name, created, durationMs, size, mime, blob,
//   transcript, words: [{w, s, e, end}], marks: [ms], summary: {status, reason, title, summary} | null }

const DB_NAME = 'voicerecorder';
const STORE = 'recordings';
let dbPromise = null;

function open() {
  if (!dbPromise) {
    dbPromise = new Promise((resolve, reject) => {
      const req = indexedDB.open(DB_NAME, 1);
      req.onupgradeneeded = () => {
        req.result.createObjectStore(STORE, { keyPath: 'id' });
      };
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => { dbPromise = null; reject(req.error); };
    });
  }
  return dbPromise;
}

function run(mode, body) {
  return open().then((db) => new Promise((resolve, reject) => {
    const tx = db.transaction(STORE, mode);
    const store = tx.objectStore(STORE);
    let result;
    body(store, (v) => { result = v; });
    tx.oncomplete = () => resolve(result);
    tx.onerror = () => reject(tx.error);
    tx.onabort = () => reject(tx.error);
  }));
}

export const db = {
  all() {
    return run('readonly', (s, done) => {
      const r = s.getAll();
      r.onsuccess = () => done(r.result || []);
    });
  },

  get(id) {
    return run('readonly', (s, done) => {
      const r = s.get(id);
      r.onsuccess = () => done(r.result || null);
    });
  },

  put(rec) {
    return run('readwrite', (s) => { s.put(rec); });
  },

  delete(id) {
    return run('readwrite', (s) => { s.delete(id); });
  },

  /** Прочитать, изменить и сохранить запись в одной транзакции. fn может вернуть false — тогда не сохраняем. */
  update(id, fn) {
    return run('readwrite', (s, done) => {
      const r = s.get(id);
      r.onsuccess = () => {
        const rec = r.result;
        if (!rec) { done(null); return; }   // запись успели удалить — ничего не пишем
        if (fn(rec) === false) { done(rec); return; }
        s.put(rec);
        done(rec);
      };
    });
  },
};

/** Попросить браузер не удалять данные сайта при нехватке места. */
export function requestPersistence() {
  if (navigator.storage && navigator.storage.persist) {
    navigator.storage.persisted().then((p) => { if (!p) navigator.storage.persist(); }).catch(() => {});
  }
}
