// Краткое содержание через DeepSeek (аналог DeepSeekClient.java + SummaryManager.java).
// Очередь — это поле summary у записей в IndexedDB, поэтому она переживает перезагрузку страницы.

import { db } from './db.js';
import { deepSeekKey } from './prefs.js';

const URL_CHAT = 'https://api.deepseek.com/chat/completions';
/** Имя модели — то же, что в Android-версии. */
export const MODEL = 'deepseek-flash';

const MIN_WORDS = 8;        // меньше — пересказывать нечего
const MAX_CHARS = 24000;    // очень длинный текст: начало + конец

export const QUEUED = 'queued';
export const WORKING = 'working';
export const DONE = 'done';
export const ERROR = 'error';
export const SKIPPED = 'skipped';

export class ApiError extends Error {
  constructor(code, message) {
    super(message);
    this.code = code;
  }
  /** 429 и 5xx — временные проблемы сервера, можно повторить позже. */
  get temporary() { return this.code === 429 || this.code >= 500; }
}

/** Системная подсказка для краткого содержания — слово в слово как в Android-версии. */
export function summaryPrompt(truncated) {
  return 'You summarize voice recordings. The user message is raw automatic speech '
    + 'recognition output: it has no punctuation, words may be misrecognized'
    + (truncated ? ', and the middle part was cut out because the recording is long' : '')
    + '. Infer the intended meaning, fix obvious recognition errors in your wording, '
    + 'and never invent facts that are not in the text. '
    + 'Write in the same language as the transcript (Kazakh, Russian or English). '
    + 'Reply with JSON only, in this exact form: '
    + '{"title": "one-line title, at most 60 characters", '
    + '"summary": "a short plain summary of 1-3 sentences"}';
}

// Понятная причина по коду ответа (коды из документации DeepSeek)
function describeError(code) {
  switch (code) {
    case 401: return 'неверный ключ';
    case 402: return 'на счёте DeepSeek нет средств';
    case 429: return 'слишком много запросов';
    case 400:
    case 422: return 'сервер не принял запрос';
    default: return code >= 500 ? 'сервер DeepSeek недоступен' : 'ошибка ' + code;
  }
}

/** Сетевая ошибка (нет интернета или запрос заблокирован) — отличаем от ответа сервера. */
export class NetworkError extends Error {}

// ---------- Ключ на сервере (сайт на Cloudflare) ----------

const PROXY_URL = 'api/deepseek';
let proxyState = null;   // null — ещё не спрашивали

/** Есть ли на сайте серверный прокси с ключом (functions/api/deepseek.js на Cloudflare). */
export async function proxyAvailable() {
  if (proxyState !== null) return proxyState;
  try {
    const r = await fetch(PROXY_URL, { cache: 'no-store' });
    proxyState = r.ok && (await r.json()).configured === true;
  } catch (e) {
    proxyState = false;   // локальный запуск — прокси нет
  }
  return proxyState;
}

/** Ключ пустой — запрос идёт через сервер сайта, где ключ хранится в секрете. */
async function post(key, body) {
  const ctl = new AbortController();
  const timer = setTimeout(() => ctl.abort(), 90000);   // ответ модели может идти десятки секунд
  let resp;
  try {
    resp = await fetch(key ? URL_CHAT : PROXY_URL, {
      method: 'POST',
      headers: key
        ? { 'Content-Type': 'application/json', Authorization: 'Bearer ' + key }
        : { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
      signal: ctl.signal,
    });
  } catch (e) {
    throw new NetworkError(navigator.onLine === false ? 'нет сети' : 'нет связи с DeepSeek');
  } finally {
    clearTimeout(timer);
  }
  const text = await resp.text().catch(() => '');
  if (resp.status !== 200) throw new ApiError(resp.status, describeError(resp.status));
  try {
    return JSON.parse(text);
  } catch (e) {
    throw new ApiError(0, 'неожиданный ответ сервера');
  }
}

/** Крошечный запрос, чтобы проверить ключ. */
export async function ping(key) {
  await post(key, { model: MODEL, max_tokens: 1, messages: [{ role: 'user', content: 'ping' }] });
}

/** Краткое содержание расшифровки: {title, summary}. */
export async function summarize(key, transcript, truncated) {
  const r = await post(key, {
    model: MODEL,
    temperature: 0.3,
    max_tokens: 800,
    response_format: { type: 'json_object' },
    messages: [
      { role: 'system', content: summaryPrompt(truncated) },
      { role: 'user', content: transcript },
    ],
  });
  try {
    return JSON.parse(r.choices[0].message.content);
  } catch (e) {
    throw new ApiError(0, 'неожиданный ответ сервера');
  }
}

// ---------- Очередь ----------

export const SummaryQueue = {
  listener: null,
  running: false,
  again: false,

  init() {
    window.addEventListener('online', () => this.process());   // сеть появилась — пробуем снова
  },

  changed() { if (this.listener) this.listener(); },

  /** Поставить запись в очередь (после записи, из меню или «Пересоздать»). */
  async enqueue(id) {
    await db.update(id, (r) => {
      r.summary = { status: QUEUED, reason: '', title: '', summary: '' };
    });
    this.changed();
    this.process();
  },

  /** Пройтись по всем записям и обработать те, что ждут в очереди. */
  async process() {
    if (this.running) { this.again = true; return; }
    this.running = true;
    try {
      do {
        this.again = false;
        const all = await db.all();
        for (const r of all) {
          const s = r.summary;
          // «Обрабатывается» после перезагрузки страницы тоже возвращаем в работу
          if (s && (s.status === QUEUED || s.status === WORKING)) await this.processOne(r);
        }
      } while (this.again);
    } finally {
      this.running = false;
    }
  },

  async save(id, s) {
    await db.update(id, (r) => { r.summary = s; });
    this.changed();
  },

  async processOne(r) {
    let transcript = (r.transcript || '').trim();
    const s = { status: QUEUED, reason: '', title: '', summary: '' };
    if (transcript.split(/\s+/).filter(Boolean).length < MIN_WORDS) {
      s.status = SKIPPED;
      s.reason = 'текст слишком короткий';
      return this.save(r.id, s);
    }
    const key = deepSeekKey();
    if (!key && !(await proxyAvailable())) {
      s.reason = 'нет ключа';   // остаёмся в очереди до ввода ключа
      return this.save(r.id, s);
    }
    if (navigator.onLine === false) {
      s.reason = 'нет сети';    // ждём сеть
      return this.save(r.id, s);
    }

    await this.save(r.id, { status: WORKING, reason: '', title: '', summary: '' });

    // Длинный текст: начало и конец, середину выбрасываем
    const truncated = transcript.length > MAX_CHARS;
    if (truncated) {
      transcript = transcript.slice(0, Math.floor(MAX_CHARS * 2 / 3)) + ' […] '
        + transcript.slice(transcript.length - Math.floor(MAX_CHARS / 3));
    }

    const result = { status: DONE, reason: '', title: '', summary: '' };
    try {
      const o = await summarize(key, transcript, truncated);
      result.title = String((o && o.title) || '').trim();
      result.summary = String((o && o.summary) || '').trim();
      if (!result.summary) {
        result.status = ERROR;
        result.reason = 'пустой ответ';
      }
    } catch (e) {
      if (e instanceof ApiError) {
        // Временные ошибки (429, 5xx) оставляем в очереди, остальные ждут ручного «Повторить»
        result.status = e.temporary ? QUEUED : ERROR;
        result.reason = e.message;
      } else {
        // Сеть пропала посреди запроса — вернёмся, когда появится
        result.status = navigator.onLine === false ? QUEUED : ERROR;
        result.reason = e.message || 'нет связи с DeepSeek';
      }
    }
    return this.save(r.id, result);
  },
};
