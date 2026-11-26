// Распознавание речи на лету. Два движка на выбор (Настройки → Распознавание речи → Движок):
//  • Vosk — те же малые модели, что в Android-версии, работает прямо в браузере (WebAssembly),
//    без интернета; модель скачивается один раз (40–60 МБ).
//  • Браузер — встроенное распознавание (Web Speech API): Chrome отправляет звук в Google,
//    Safari — в Apple. Нужен интернет, казахский может работать хуже.
//
// Оба движка отдают одно и то же: окончательный текст, текущую фразу и слова с временем.

import { LANGS } from './prefs.js';
import { phraseText } from './words.js';

// ====================================================================
//  Модели Vosk: скачивание, хранение, удаление (аналог ModelManager.java)
// ====================================================================

const MODEL_CACHE = 'vr-models';
const VOSK_IDB = '/vosk';            // база IndexedDB, куда vosk-browser распаковывает модели

export function modelUrl(lang) {
  return new URL('models/' + LANGS[lang].model + '.tar.gz', location.href).href;
}

let voskScript = null;
function loadVoskScript() {
  if (window.Vosk) return Promise.resolve();
  if (!voskScript) {
    voskScript = new Promise((resolve, reject) => {
      const s = document.createElement('script');
      s.src = 'vendor/vosk.js';
      s.onload = () => resolve();
      s.onerror = () => { voskScript = null; reject(new Error('vosk.js не загрузился')); };
      document.head.appendChild(s);
    });
  }
  return voskScript;
}

// Модель большая — держим в памяти только одну (как Transcriber.cachedModel)
let loaded = { lang: -1, promise: null, model: null };

/** Загрузить модель в память. Первый раз vosk-browser скачивает архив и распаковывает его к себе. */
export async function loadModel(lang) {
  if (loaded.lang === lang && loaded.promise) return loaded.promise;
  releaseModel();
  await loadVoskScript();
  const promise = new Promise((resolve, reject) => {
    const model = new window.Vosk.Model(modelUrl(lang), -1);
    loaded.model = model;
    const fail = (msg) => {
      try { model.terminate(); } catch (e) { /* уже закрыта */ }
      if (loaded.model === model) loaded = { lang: -1, promise: null, model: null };
      reject(new Error(msg));
    };
    model.addEventListener('load', (e) => {
      if (e.detail && e.detail.result) resolve(model);
      else fail('модель не загрузилась');
    });
    model.addEventListener('error', (e) => {
      fail((e.detail && e.detail.error) || 'ошибка модели');
    });
  });
  loaded.lang = lang;
  loaded.promise = promise;
  return promise;
}

export function releaseModel(lang) {
  if (lang !== undefined && loaded.lang !== lang) return;
  if (loaded.model) {
    try { loaded.model.terminate(); } catch (e) { /* ничего */ }
  }
  loaded = { lang: -1, promise: null, model: null };
}

function installedInfo(lang) {
  try { return JSON.parse(localStorage.getItem('vr.model.' + LANGS[lang].code) || 'null'); } catch (e) { return null; }
}

export const ModelStore = {
  progress: [-1, -1, -1],      // -1 — не качается, иначе 0..100
  unpacking: [false, false, false],
  failed: [false, false, false],
  aborts: [null, null, null],
  listener: null,

  isInstalled(lang) { return !!installedInfo(lang); },
  installedBytes(lang) { const i = installedInfo(lang); return i ? i.bytes : 0; },
  isDownloading(lang) { return this.progress[lang] >= 0; },

  changed() { if (this.listener) this.listener(); },

  setProgress(lang, v) {
    if (this.progress[lang] !== v) { this.progress[lang] = v; this.changed(); }
  },

  /**
   * 1) Скачиваем архив с прогрессом (0–85%) и кладём в кэш — дальше он доступен без сети.
   * 2) Отдаём модель vosk-browser: он распаковывает её в IndexedDB (85–100%).
   */
  async download(lang) {
    if (this.isDownloading(lang)) return;
    const url = modelUrl(lang);
    const ctl = new AbortController();
    this.aborts[lang] = ctl;
    this.failed[lang] = false;
    this.unpacking[lang] = false;
    this.setProgress(lang, 0);
    let bytes = 0;
    try {
      const resp = await fetch(url, { signal: ctl.signal, cache: 'no-store' });
      if (!resp.ok) throw new Error('HTTP ' + resp.status);
      const total = Number(resp.headers.get('Content-Length')) || LANGS[lang].mb * 1e6;
      const reader = resp.body.getReader();
      const parts = [];
      for (;;) {
        const { done, value } = await reader.read();
        if (done) break;
        parts.push(value);
        bytes += value.length;
        this.setProgress(lang, Math.min(85, Math.floor(bytes * 85 / total)));
      }
      const blob = new Blob(parts, { type: 'application/gzip' });
      if ('caches' in window) {
        const cache = await caches.open(MODEL_CACHE);
        await cache.put(url, new Response(blob, {
          headers: { 'Content-Type': 'application/gzip', 'Content-Length': String(blob.size) },
        }));
      }
      if (ctl.signal.aborted) throw new Error('cancelled');

      this.unpacking[lang] = true;
      this.setProgress(lang, 90);
      await loadModel(lang);
      if (ctl.signal.aborted) throw new Error('cancelled');
      localStorage.setItem('vr.model.' + LANGS[lang].code, JSON.stringify({ bytes, at: Date.now() }));
    } catch (e) {
      this.failed[lang] = !ctl.signal.aborted;   // отмена — не ошибка
      if (ctl.signal.aborted) await this.delete(lang, true);
      console.warn('Модель', LANGS[lang].code, e);
    } finally {
      this.aborts[lang] = null;
      this.unpacking[lang] = false;
      this.progress[lang] = -1;
      this.changed();
    }
  },

  cancel(lang) {
    if (this.aborts[lang]) this.aborts[lang].abort();
    releaseModel(lang);
  },

  /** Удалить модель: из памяти, из кэша архива и из распакованных файлов vosk-browser. */
  async delete(lang, silent) {
    releaseModel(lang);
    localStorage.removeItem('vr.model.' + LANGS[lang].code);
    const url = modelUrl(lang);
    try {
      if ('caches' in window) {
        const cache = await caches.open(MODEL_CACHE);
        await cache.delete(url);
      }
    } catch (e) { /* ничего */ }
    await deleteVoskFiles(url);
    if (!silent) this.changed();
  },
};

// vosk-browser хранит распакованную модель в IndexedDB «/vosk», ключи — пути файлов
function deleteVoskFiles(url) {
  const prefix = VOSK_IDB + '/' + url.replace(/[\W]/g, '_');
  return new Promise((resolve) => {
    let req;
    try { req = indexedDB.open(VOSK_IDB); } catch (e) { resolve(); return; }
    req.onupgradeneeded = () => {
      // базы ещё не было — создаём пустое хранилище, как это делает vosk-browser
      if (!req.result.objectStoreNames.contains('FILE_DATA')) {
        req.result.createObjectStore('FILE_DATA').createIndex('timestamp', 'timestamp', { unique: false });
      }
    };
    req.onerror = () => resolve();
    req.onsuccess = () => {
      const idb = req.result;
      if (!idb.objectStoreNames.contains('FILE_DATA')) { idb.close(); resolve(); return; }
      const tx = idb.transaction('FILE_DATA', 'readwrite');
      tx.objectStore('FILE_DATA').delete(IDBKeyRange.bound(prefix, prefix + '￿'));
      tx.oncomplete = () => { idb.close(); resolve(); };
      tx.onerror = () => { idb.close(); resolve(); };
    };
  });
}

// ====================================================================
//  Общая часть движков: окончательный текст + слова с временем
// ====================================================================

class Transcript {
  constructor(callback) {
    this.callback = callback;   // (finalText, partial) => void
    this.text = '';
    this.words = [];
    this.partial = '';
  }

  /** Добавить фразу. list — [{w, s, e}] в мс от начала записи. */
  addPhrase(text, list) {
    const t = phraseText(text);
    if (!t) return;
    if (list.length) {
      list[list.length - 1].end = true;
      for (const w of list) this.words.push(w);
    }
    this.text = this.text ? this.text + ' ' + t : t;
  }

  publish() {
    if (this.callback) this.callback(this.text, this.partial);
  }

  result() {
    return { text: this.text, words: this.words };
  }
}

// ====================================================================
//  Vosk (офлайн)
// ====================================================================

export class VoskEngine {
  constructor(lang, callback, onError) {
    this.lang = lang;
    this.t = new Transcript(callback);
    this.onError = onError;
    this.rec = null;
    this.queue = [];        // звук, пришедший до загрузки модели
    this.queuedSamples = 0;
    this.sent = 0;          // сколько сообщений отправили распознавателю
    this.replies = 0;       // сколько ответов получили
    this.finishing = null;
  }

  start(sampleRate) {
    this.sampleRate = sampleRate;
    loadModel(this.lang).then((model) => {
      if (this.closed) return;
      const rec = new model.KaldiRecognizer(sampleRate);
      rec.setWords(true);   // просим время начала и конца каждого слова
      rec.on('result', (m) => this.onResult(m.result));
      rec.on('partialresult', (m) => {
        this.replies++;
        this.t.partial = (m.result && m.result.partial) || '';
        this.t.publish();
      });
      rec.on('error', () => { this.replies++; this.checkFinish(); });
      this.rec = rec;
      for (const chunk of this.queue) this.send(chunk);
      this.queue = null;
    }).catch(() => {
      this.queue = null;
      if (this.onError) this.onError('Модель не загрузилась — запись идёт без текста');
      this.checkFinish(true);
    });
  }

  /** Кусочек звука (Float32Array, моно) — только пока идёт запись, на паузе не отдаём. */
  feed(samples) {
    if (this.rec) {
      this.send(samples);
    } else if (this.queue) {
      // ждём модель не больше ~2 минут звука, чтобы не съесть всю память
      if (this.queuedSamples < this.sampleRate * 120) {
        this.queue.push(samples);
        this.queuedSamples += samples.length;
      }
    }
  }

  send(samples) {
    this.sent++;
    this.rec.acceptWaveformFloat(samples, this.sampleRate);
  }

  // Результат Vosk: {"text": "...", "result": [{"word": "...", "start": 1.2, "end": 1.5}, ...]}
  onResult(r) {
    this.replies++;
    if (r) {
      const list = (r.result || []).map((w) => ({
        w: w.word, s: Math.round(w.start * 1000), e: Math.round(w.end * 1000),
      }));
      this.t.addPhrase(r.text || '', list);
    }
    this.t.partial = '';
    this.t.publish();
    this.checkFinish();
  }

  checkFinish(force) {
    if (this.finishing && (force || this.replies >= this.finishing.target)) {
      const done = this.finishing.resolve;
      this.finishing = null;
      done();
    }
  }

  pause() { /* звук на паузе просто не приходит */ }
  resume() { }

  /** Дораспознать хвост и вернуть {text, words}. */
  async finish() {
    if (this.rec) {
      await new Promise((resolve) => {
        this.finishing = { target: this.sent + 1, resolve };
        this.rec.retrieveFinalResult();
        setTimeout(() => this.checkFinish(true), 8000);   // страховка
      });
      try { this.rec.remove(); } catch (e) { /* ничего */ }
      this.rec = null;
    }
    this.closed = true;
    this.queue = null;
    if (this.t.partial) { this.t.addPhrase(this.t.partial, []); this.t.partial = ''; }
    return this.t.result();
  }
}

// ====================================================================
//  Встроенное распознавание браузера (онлайн)
// ====================================================================

export function webSpeechSupported() {
  return !!(window.SpeechRecognition || window.webkitSpeechRecognition);
}

export class WebSpeechEngine {
  /** clock() — сколько мс уже записано (без пауз): по нему ставим время слов. */
  constructor(lang, clock, callback, onError) {
    this.bcp = LANGS[lang].bcp;
    this.clock = clock;
    this.t = new Transcript(callback);
    this.onError = onError;
    this.active = false;
    this.paused = false;
    this.r = null;
    this.phraseStart = null;
    this.endWaiter = null;
    this.restarts = 0;
  }

  start() {
    if (!webSpeechSupported()) {
      if (this.onError) this.onError('Этот браузер не умеет распознавать речь');
      return;
    }
    this.active = true;
    this.spawn();
  }

  spawn() {
    const SR = window.SpeechRecognition || window.webkitSpeechRecognition;
    const r = new SR();
    r.lang = this.bcp;
    r.continuous = true;
    r.interimResults = true;
    r.maxAlternatives = 1;
    r.onresult = (e) => {
      let interim = '';
      for (let i = e.resultIndex; i < e.results.length; i++) {
        const res = e.results[i];
        const text = res[0] ? res[0].transcript : '';
        if (res.isFinal) this.commit(text);
        else interim += text;
      }
      interim = interim.trim();
      if (interim && this.phraseStart === null) this.phraseStart = Math.max(0, this.clock() - 600);
      this.t.partial = interim;
      this.t.publish();
      this.restarts = 0;
    };
    r.onerror = (e) => {
      const err = e.error;
      if (err === 'not-allowed' || err === 'service-not-allowed') {
        this.active = false;
        if (this.onError) this.onError('Браузер не разрешил распознавание речи');
      } else if (err === 'language-not-supported') {
        this.active = false;
        if (this.onError) this.onError('Браузер не поддерживает этот язык — выберите Vosk в настройках');
      } else if (err === 'network') {
        if (this.onError) this.onError('Нет интернета — браузерное распознавание не работает');
      }
      // 'no-speech' и 'aborted' — обычное дело, просто перезапустимся в onend
    };
    r.onend = () => {
      if (this.r === r) this.r = null;
      if (this.t.partial) {   // фраза оборвалась — сохраняем то, что успели услышать
        this.commit(this.t.partial);
        this.t.partial = '';
        this.t.publish();
      }
      if (this.active && !this.paused) {
        // Chrome сам останавливается после тишины — запускаем заново
        this.restarts++;
        const delay = this.restarts > 5 ? 1500 : 200;
        setTimeout(() => { if (this.active && !this.paused && !this.r) this.spawn(); }, delay);
      } else if (this.endWaiter) {
        const w = this.endWaiter;
        this.endWaiter = null;
        w();
      }
    };
    this.r = r;
    try { r.start(); } catch (e) { /* уже запущено */ }
  }

  // Браузер не сообщает время слов — раскладываем фразу по времени пропорционально длине слов
  commit(text) {
    const clean = text.trim().replace(/[.!?…]+$/u, '');
    if (!clean) { this.phraseStart = null; return; }
    const parts = clean.split(/\s+/);
    const end = this.clock();
    let start = this.phraseStart !== null ? this.phraseStart : end - parts.length * 400;
    start = Math.max(0, Math.min(start, end - 200));
    const total = parts.reduce((n, w) => n + w.length + 1, 0);
    let pos = start;
    const list = parts.map((w) => {
      const len = (end - start) * (w.length + 1) / total;
      const item = { w, s: Math.round(pos), e: Math.round(pos + len) };
      pos += len;
      return item;
    });
    // Первое слово фразы с заглавной — его оформит phraseText/buildText, тут оставляем как есть
    this.t.addPhrase(clean, list);
    this.phraseStart = null;
  }

  /** Браузер сам слушает микрофон — кусочки звука ему не нужны. */
  feed() { }

  pause() {
    this.paused = true;
    if (this.r) { try { this.r.stop(); } catch (e) { /* ничего */ } }
  }

  resume() {
    this.paused = false;
    if (this.active && !this.r) this.spawn();
  }

  async finish() {
    this.active = false;
    if (this.r) {
      await new Promise((resolve) => {
        this.endWaiter = resolve;
        try { this.r.stop(); } catch (e) { resolve(); }
        setTimeout(resolve, 2500);
      });
    }
    if (this.t.partial) { this.commit(this.t.partial); this.t.partial = ''; }
    return this.t.result();
  }
}
