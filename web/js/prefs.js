// Настройки приложения (аналог Prefs.java). Хранятся в localStorage браузера.

const PREFIX = 'vr.';

function read(key, def) {
  try {
    const v = localStorage.getItem(PREFIX + key);
    return v === null ? def : JSON.parse(v);
  } catch (e) {
    return def;
  }
}

function write(key, value) {
  try {
    localStorage.setItem(PREFIX + key, JSON.stringify(value));
  } catch (e) {
    // приватный режим Safari и т.п. — настройка просто не сохранится
  }
}

// Пресеты качества: 0 — речь, 1 — стандарт, 2 — высокое
export const PRESETS = [
  { title: 'Речь', bitrate: 64000, channels: 1 },
  { title: 'Стандарт', bitrate: 128000, channels: 1 },
  { title: 'Высокое', bitrate: 192000, channels: 2 },
];

// Языки распознавания: те же малые модели Vosk, что и в Android-версии
export const LANGS = [
  { code: 'KZ', title: 'Қазақша', bcp: 'kk-KZ', model: 'vosk-model-small-kz-0.42', mb: 60 },
  { code: 'RU', title: 'Русский', bcp: 'ru-RU', model: 'vosk-model-small-ru-0.22', mb: 46 },
  { code: 'EN', title: 'English', bcp: 'en-US', model: 'vosk-model-small-en-us-0.15', mb: 41 },
];

export const ASR_OFF = -1;
export const ENGINE_VOSK = 'vosk';
export const ENGINE_WEB = 'web';

export const SPEEDS = [0.5, 0.75, 1, 1.25, 1.5, 2];

export const THEME_SYSTEM = 0;
export const THEME_LIGHT = 1;
export const THEME_DARK = 2;

export const Prefs = {
  get preset() { return read('preset', 1); },
  set preset(v) { write('preset', v); },

  get asrLang() { return read('asrLang', ASR_OFF); },
  set asrLang(v) { write('asrLang', v); },

  // Движок распознавания: Vosk (офлайн, как в Android) или встроенный в браузер (онлайн)
  get asrEngine() { return read('asrEngine', ENGINE_VOSK); },
  set asrEngine(v) { write('asrEngine', v); },

  get speedIndex() { return read('speed', 2); },
  set speedIndex(v) { write('speed', v); },

  get theme() { return read('theme', THEME_SYSTEM); },
  set theme(v) { write('theme', v); applyTheme(v); },

  get autoSummary() { return read('autoSummary', true); },
  set autoSummary(v) { write('autoSummary', v); },

  // Ключ, введённый пользователем (встроенный в поле не показываем)
  get ownKey() { return read('deepseekKey', ''); },
  set ownKey(v) { write('deepseekKey', String(v || '').trim()); },
};

/** Встроенный ключ из необязательного файла config.local.js (только для локального запуска). */
export function builtInKey() {
  const c = window.VR_CONFIG;
  return (c && typeof c.DEEPSEEK_API_KEY === 'string') ? c.DEEPSEEK_API_KEY.trim() : '';
}

/** Ключ для запросов: свой из настроек, а если поле пустое — встроенный. */
export function deepSeekKey() {
  return Prefs.ownKey || builtInKey();
}

export function applyTheme(theme) {
  const root = document.documentElement;
  if (theme === THEME_LIGHT) root.setAttribute('data-theme', 'light');
  else if (theme === THEME_DARK) root.setAttribute('data-theme', 'dark');
  else root.removeAttribute('data-theme');
  // Цвет строки состояния на телефоне — как фон
  const meta = document.querySelector('meta[name="theme-color"]');
  if (meta) meta.setAttribute('content', getComputedStyle(root).getPropertyValue('--paper').trim() || '#EEEAE1');
}

// ---------- Формат записи ----------

/** Лучший формат, который умеет этот браузер: AAC (.m4a), как в Android, иначе Opus. */
export function pickMime() {
  if (!window.MediaRecorder) return '';
  const list = [
    'audio/mp4;codecs=mp4a.40.2',
    'audio/mp4',
    'audio/webm;codecs=opus',
    'audio/webm',
    'audio/ogg;codecs=opus',
  ];
  for (const m of list) {
    try {
      if (MediaRecorder.isTypeSupported(m)) return m;
    } catch (e) { /* старый Safari */ }
  }
  return '';
}

export function codecName(mime) {
  if (/mp4|aac/i.test(mime)) return 'AAC';
  if (/opus|webm|ogg/i.test(mime)) return 'Opus';
  return 'Аудио';
}

export function extFor(mime) {
  if (/mp4|aac/i.test(mime)) return 'm4a';
  if (/webm/i.test(mime)) return 'webm';
  if (/ogg/i.test(mime)) return 'ogg';
  return 'm4a';
}

/** Короткое описание пресета: «AAC · 128 кбит/с · моно». */
export function describePreset(i, mime = pickMime()) {
  const p = PRESETS[i];
  return `${codecName(mime)} · ${p.bitrate / 1000} кбит/с · ${p.channels === 2 ? 'стерео' : 'моно'}`;
}

// ---------- Время ----------

/** 75000 мс -> "01:15", больше часа -> "1:01:15". */
export function clock(ms) {
  const sec = Math.max(0, Math.floor(ms / 1000));
  const h = Math.floor(sec / 3600);
  const m = Math.floor(sec / 60) % 60;
  const s = sec % 60;
  const two = (n) => String(n).padStart(2, '0');
  return h > 0 ? `${h}:${two(m)}:${two(s)}` : `${two(m)}:${two(s)}`;
}

/** Десятые доли секунды: ".4" */
export function tenths(ms) {
  return '.' + (Math.floor(Math.max(0, ms) / 100) % 10);
}

/** Размер файла: «401 kB», «4.3 kB», «1.2 MB» — как Formatter.formatShortFileSize. */
export function fileSize(bytes) {
  if (bytes < 1000) return bytes + ' B';
  const units = ['kB', 'MB', 'GB'];
  let v = bytes / 1000;
  let u = 0;
  while (v >= 1000 && u < units.length - 1) { v /= 1000; u++; }
  return (v < 10 ? v.toFixed(1) : Math.round(v)) + ' ' + units[u];
}
