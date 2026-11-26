// Главный файл: три экрана, как в Android-версии — запись (MainActivity),
// список с плеером (RecordingsActivity) и настройки (SettingsActivity).

import {
  Prefs, PRESETS, LANGS, SPEEDS, ASR_OFF, ENGINE_VOSK, ENGINE_WEB,
  THEME_SYSTEM, THEME_LIGHT, THEME_DARK, applyTheme, builtInKey, deepSeekKey,
  describePreset, pickMime, codecName, extFor, clock, tenths, fileSize,
} from './prefs.js';
import { db, requestPersistence } from './db.js';
import { Recorder } from './recorder.js';
import { ModelStore, VoskEngine, WebSpeechEngine, webSpeechSupported } from './asr.js';
import { SummaryQueue, ping, proxyAvailable, NetworkError, DONE, WORKING, ERROR, SKIPPED } from './summary.js';
import { buildText, indexAt } from './words.js';
import {
  DOT, STOP, PAUSE, PLAY, LIST, MARK, setGlyph, Waveform, toast, esc, popupMenu, dialog, copyText,
} from './ui.js';

const $ = (id) => document.getElementById(id);

// =====================================================================
//  Навигация между экранами (#list, #settings)
// =====================================================================

const screens = { '': $('screen-recorder'), list: $('screen-list'), settings: $('screen-settings') };
let current = null;
let pushed = 0;   // сколько раз мы сами перешли вперёд — чтобы «Назад» работал как в приложении

function go(name) {
  pushed++;
  location.hash = name;
}

function goBack() {
  if (pushed > 0) { pushed--; history.back(); } else { location.replace('#'); }
}

function route() {
  let name = location.hash.replace(/^#/, '');
  if (!(name in screens)) name = '';
  if (current === name) return;
  if (current === 'list') stopPlayer();   // при уходе с экрана звук останавливается
  current = name;
  for (const [key, el] of Object.entries(screens)) el.hidden = key !== name;
  if (name === 'list') loadRecordings();
  if (name === 'settings') renderSettings();
  if (name === '') { renderTranscript(); waveform.resize(); }
}

window.addEventListener('hashchange', route);

// =====================================================================
//  Экран записи
// =====================================================================

const recorder = new Recorder();
const waveform = new Waveform($('waveform'));
let tickCount = 0;
let lastFinal = '', lastPartial = '';
let activeLang = ASR_OFF;          // язык, с которым идёт текущая запись
let activeEngine = Prefs.asrEngine;
let asrError = '';
let saving = false;

$('btnSettings').onclick = () => go('settings');
$('btnRecord').onclick = onRecordClick;
$('btnPause').onclick = () => { recorder.togglePause(); render(); };
// Правая кнопка: во время записи — «Метка», в остальное время — список записей
$('btnList').onclick = () => {
  if (recorder.state !== 'idle') {
    if (recorder.addMark()) {
      waveform.addMark();
      toast('Метка ' + clock(recorder.marks[recorder.marks.length - 1]));
    }
    render();
  } else {
    go('list');
  }
};

// Каждые 50 мс: громкость для волны и таймер
setInterval(() => {
  if (recorder.state === 'recording') {
    waveform.addAmplitude(recorder.takeAmplitude());
    $('lamp').style.opacity = '1';
  } else if (recorder.state === 'paused') {
    // На паузе лампочка мигает раз в полсекунды
    $('lamp').style.opacity = Math.floor(tickCount / 10) % 2 === 0 ? '1' : '0.15';
  }
  if (recorder.state !== 'idle') showTime(recorder.elapsed());
  tickCount++;
}, 1000 / Waveform.SAMPLES_PER_SECOND);

function showTime(ms) {
  $('tvTimer').textContent = clock(ms);
  $('tvTenths').textContent = tenths(ms);
}

async function onRecordClick() {
  if (saving) return;
  if (recorder.state !== 'idle') { stopRecording(); return; }
  if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia || !window.MediaRecorder) {
    toast('Этот браузер не умеет записывать звук', true);
    return;
  }
  // Распознавание: выбранный в настройках движок и язык
  const lang = Prefs.asrLang;
  activeEngine = Prefs.asrEngine;
  asrError = '';
  let asr = null;
  if (lang !== ASR_OFF) {
    if (activeEngine === ENGINE_WEB) {
      if (webSpeechSupported()) {
        asr = new WebSpeechEngine(lang, () => recorder.elapsed(), onTranscript, onAsrError);
      }
    } else if (ModelStore.isInstalled(lang)) {
      asr = new VoskEngine(lang, onTranscript, onAsrError);
    }
  }
  activeLang = asr ? lang : ASR_OFF;
  waveform.clear();
  lastFinal = '';
  lastPartial = '';
  try {
    await recorder.start(Prefs.preset, asr);
  } catch (e) {
    console.warn(e);
    activeLang = ASR_OFF;
    const denied = e && (e.name === 'NotAllowedError' || e.name === 'SecurityError');
    toast(denied ? 'Без доступа к микрофону запись невозможна' : 'Не удалось начать запись', true);
    render();
    return;
  }
  $('tvFile').textContent = recorder.id + '.' + extFor(recorder.mime);
  render();
}

async function stopRecording() {
  if (recorder.state === 'idle' || saving) return;
  saving = true;
  const data = await recorder.stop(() => render());
  try {
    if (!data) {
      $('tvFile').textContent = 'Запись слишком короткая, файл не сохранён';
    } else {
      await db.put(data);
      $('tvFile').textContent = 'Сохранено · ' + data.name + '.' + extFor(data.mime);
      if (Prefs.autoSummary && data.transcript) SummaryQueue.enqueue(data.id);
    }
  } catch (e) {
    console.warn(e);
    toast('Не удалось сохранить запись: нет места в браузере?', true);
  }
  saving = false;
  render();
}

// Микрофон отключился сам (например, iPhone ушёл в фон) — сохраняем то, что успели
recorder.onInterrupted = () => {
  stopRecording().then(() => toast('Браузер остановил микрофон — запись сохранена', true));
};

window.addEventListener('beforeunload', (e) => {
  if (recorder.state !== 'idle') { e.preventDefault(); e.returnValue = ''; }
});

function onTranscript(finalText, partial) {
  lastFinal = finalText;
  lastPartial = partial;
  renderTranscript();
}

function onAsrError(message) {
  asrError = message;
  renderTranscript();
}

function render() {
  const state = recorder.state;
  const idle = state === 'idle';
  const recording = state === 'recording';
  const paused = state === 'paused';

  // Главная кнопка: точка «запись» или квадрат «стоп»
  setGlyph($('btnRecord'), idle ? DOT : STOP);
  $('tvRecordLabel').textContent = idle ? 'Запись' : 'Стоп';

  // Пауза доступна только во время записи; на паузе значок — точка «продолжить»
  $('btnPause').disabled = idle;
  setGlyph($('btnPause'), paused ? DOT : PAUSE);
  $('tvPauseLabel').textContent = paused ? 'Дальше' : 'Пауза';
  $('tvPauseLabel').style.opacity = idle ? '0.4' : '1';

  // Правая кнопка: флажок «Метка» с количеством или список записей
  setGlyph($('btnList'), idle ? LIST : MARK);
  const marks = recorder.marks.length;
  $('tvListLabel').textContent = idle ? 'Записи' : 'Метка' + (marks > 0 ? ' · ' + marks : '');

  waveform.setActive(recording);

  const st = $('tvState');
  st.classList.toggle('signal', !idle);
  if (idle) {
    st.textContent = saving ? 'Сохранение…' : 'Готов';
    $('lamp').style.opacity = '0.25';
  } else {
    st.textContent = recording ? 'Запись' : 'Пауза';
  }
  showTime(recorder.elapsed());
  renderTranscript();
}

function renderTranscript() {
  const active = recorder.state !== 'idle' || saving;
  const engine = active ? activeEngine : Prefs.asrEngine;
  const mime = active && recorder.mime ? recorder.mime : pickMime();

  $('tvFormat').textContent = active && activeLang !== ASR_OFF
    ? `${codecName(mime)} · моно · распознавание`
    : describePreset(Prefs.preset, mime);

  // Язык: во время записи — тот, с которым она идёт; иначе — из настроек
  const lang = active && activeLang !== ASR_OFF ? activeLang : Prefs.asrLang;
  const usable = lang !== ASR_OFF
    && (engine === ENGINE_WEB ? webSpeechSupported() : ModelStore.isInstalled(lang));

  const tag = $('tvLang');
  tag.hidden = lang === ASR_OFF;
  if (lang !== ASR_OFF) tag.textContent = LANGS[lang].code;

  const box = $('tvTranscript');
  const toSettings = (text) => {
    box.innerHTML = `<span class="hint link">${esc(text)}</span>`;
    box.querySelector('.link').onclick = () => go('settings');
  };

  // Нет модели или распознавание выключено — тихая подсказка со ссылкой в настройки
  if (!usable || (active && activeLang === ASR_OFF && lastFinal === '')) {
    if (lang === ASR_OFF) toSettings('Распознавание речи выключено. Включить в настройках →');
    else if (engine === ENGINE_WEB) toSettings('Этот браузер не умеет распознавать речь. Выбрать Vosk в настройках →');
    else toSettings(`Модель «${LANGS[lang].title}» не скачана. Скачать в настройках →`);
    return;
  }

  if (!lastFinal && !lastPartial) {
    let text = active ? 'Говорите — текст появится здесь…' : 'Текст появится здесь во время записи';
    if (active && asrError) text = asrError;
    box.innerHTML = `<span class="hint">${esc(text)}</span>`;
    return;
  }
  // Окончательный текст — обычным цветом, текущая фраза — бледнее
  let html = esc(lastFinal);
  if (lastPartial) html += (html ? ' ' : '') + `<span class="partial">${esc(lastPartial)}</span>`;
  if (active && asrError) html += ` <span class="hint">· ${esc(asrError)}</span>`;
  box.innerHTML = html;
  const scroller = $('transcriptBox');
  scroller.scrollTop = scroller.scrollHeight;   // прокручиваем вниз, к последним словам
}

// =====================================================================
//  Список записей и плеер
// =====================================================================

let all = [];
let query = '';
let playing = null;
let words = [];
let karaokeState = null;
let spokenUpTo = -1;
let currentWord = -1;
let textExpanded = false;
const audio = new Audio();
audio.preload = 'auto';
let audioUrl = null;
let progressTimer = 0;

$('btnListBack').onclick = goBack;
$('btnSettingsBack').onclick = goBack;

const etSearch = $('etSearch');
etSearch.addEventListener('input', () => {
  query = etSearch.value.trim().toLowerCase();
  $('btnClearSearch').hidden = query === '';
  applyFilter();
});
// «Найти» на клавиатуре прячет клавиатуру, чтобы были видны результаты
etSearch.addEventListener('keydown', (e) => { if (e.key === 'Enter') etSearch.blur(); });
$('btnClearSearch').onclick = () => {
  etSearch.value = '';
  etSearch.dispatchEvent(new Event('input'));
};

async function loadRecordings() {
  const list = await db.all();
  // Новые записи — сверху; номер «дорожки» — по порядку записи
  list.sort((a, b) => b.created - a.created);
  list.forEach((r, i) => { r.number = list.length - i; });
  all = list;
  if (playing) {
    const fresh = all.find((r) => r.id === playing.id);
    if (fresh) { playing = fresh; showSummary(fresh); }
  }
  applyFilter();
}

// Оставляем записи, у которых строка поиска есть в названии или в тексте
function applyFilter() {
  const shown = all.filter((r) => !query
    || r.name.toLowerCase().includes(query)
    || (r.transcript || '').toLowerCase().includes(query));
  renderList(shown);
  const empty = $('tvEmpty');
  empty.textContent = all.length === 0 ? 'Пока пусто.\nЗаписи появятся здесь.' : 'Ничего не найдено';
  empty.hidden = shown.length > 0;
  $('tvCount').textContent = String(shown.length).padStart(2, '0');
}

// Подсветка всех вхождений строки поиска
function highlight(text) {
  if (!query) return esc(text);
  const lower = text.toLowerCase();
  let out = '', pos = 0, at = lower.indexOf(query);
  while (at >= 0) {
    out += esc(text.slice(pos, at)) + '<mark>' + esc(text.slice(at, at + query.length)) + '</mark>';
    pos = at + query.length;
    at = lower.indexOf(query, pos);
  }
  return out + esc(text.slice(pos));
}

function formatDate(ms) {
  const d = new Date(ms);
  const two = (n) => String(n).padStart(2, '0');
  return `${two(d.getDate())}.${two(d.getMonth() + 1)}.${d.getFullYear()}  ${two(d.getHours())}:${two(d.getMinutes())}`;
}

function headline(s) {
  if (s.title) return s.title;
  const dot = s.summary.indexOf('. ');
  return dot > 0 ? s.summary.slice(0, dot + 1) : s.summary;
}

function statusText(s) {
  let text;
  if (s.status === WORKING) text = 'ИИ · обрабатывается…';
  else if (s.status === ERROR) text = 'ИИ · ошибка — повторить';
  else if (s.status === SKIPPED) text = 'ИИ · пропущено';
  else text = 'ИИ · в очереди';
  if (s.reason && s.status !== WORKING) text += ' · ' + s.reason;
  return text;
}

function renderList(items) {
  const ul = $('list');
  ul.innerHTML = '';
  for (const r of items) {
    const li = document.createElement('li');
    li.className = 'item' + (playing && playing.id === r.id ? ' playing' : '');
    li.dataset.id = r.id;
    const transcript = r.transcript || '';
    const s = r.summary;
    const hasTitle = !query && s && s.status === DONE && headline(s) !== '';

    // Заголовок от ИИ, начало текста или, при поиске, кусочек вокруг найденного слова
    let preview = '';
    if (hasTitle) {
      preview = `<div class="preview title">${esc(headline(s))}</div>`;
    } else if (transcript) {
      const at = query ? transcript.toLowerCase().indexOf(query) : -1;
      let text = transcript;
      if (at > 40) {
        let from = transcript.lastIndexOf(' ', at - 30);
        from = from < 0 ? at - 30 : from + 1;
        text = '…' + transcript.slice(from);
      }
      preview = `<div class="preview">${highlight(text)}</div>`;
    }
    let ai = '';
    if (s && s.status !== DONE) {
      ai = `<div class="label ai-status${s.status === ERROR ? ' error' : ''}">${esc(statusText(s))}</div>`;
    }
    const marks = (r.marks || []).length;
    li.innerHTML = `
      <div class="marker"></div>
      <div class="num">${String(r.number).padStart(2, '0')}</div>
      <div class="main">
        <div class="name">${highlight(r.name)}</div>
        <div class="meta">${formatDate(r.created)}  ·  ${fileSize(r.size)}</div>
        ${preview}${ai}
      </div>
      <div class="right">
        <div class="duration">${clock(r.durationMs)}</div>
        ${marks ? `<div class="label marks">Метки ${marks}</div>` : ''}
      </div>
      <button class="more" aria-label="Действия">
        <svg width="20" height="20" viewBox="0 0 20 20" fill="currentColor"><circle cx="4" cy="10" r="1.6"/><circle cx="10" cy="10" r="1.6"/><circle cx="16" cy="10" r="1.6"/></svg>
      </button>`;
    li.onclick = () => onItemClick(r);
    li.querySelector('.more').onclick = (e) => { e.stopPropagation(); onMoreClick(r, e.currentTarget); };
    const err = li.querySelector('.ai-status.error');
    if (err) err.onclick = (e) => { e.stopPropagation(); SummaryQueue.enqueue(r.id); };   // ошибку можно повторить
    ul.appendChild(li);
  }
}

function markPlayingRow() {
  for (const li of $('list').children) {
    li.classList.toggle('playing', !!playing && li.dataset.id === playing.id);
  }
}

function onItemClick(r) {
  if (playing && playing.id === r.id) { togglePlay(); return; }
  startPlayer(r);
  // Открыли из поиска — переходим к первому слову, где встречается запрос
  if (query && words.length) {
    const first = query.split(/\s+/)[0];
    const w = words.find((x) => x.w.toLowerCase().includes(first));
    if (w) seekTo(w.s);
  }
}

function onMoreClick(r, anchor) {
  const items = [
    { label: 'Переименовать', action: () => askRename(r) },
    { label: 'Поделиться', action: () => shareRecording(r) },
    { label: 'Удалить', action: () => askDelete(r) },
  ];
  // Для записей с текстом — краткое содержание по запросу
  if (r.transcript) items.push({ label: 'Сделать краткое содержание', action: () => SummaryQueue.enqueue(r.id) });
  popupMenu(anchor, items);
}

// ---------- Плеер ----------

function durationOf() {
  if (Number.isFinite(audio.duration) && audio.duration > 0) return audio.duration * 1000;
  return playing ? playing.durationMs : 0;
}

function startPlayer(r) {
  stopPlayer();
  playing = r;
  audioUrl = URL.createObjectURL(r.blob);
  audio.src = audioUrl;
  audio.playbackRate = SPEEDS[Prefs.speedIndex];
  audio.play().then(() => setGlyph($('btnPlay'), PAUSE)).catch(() => {
    setGlyph($('btnPlay'), PLAY);
  });
  setGlyph($('btnPlay'), PAUSE);
  $('player').hidden = false;
  $('tvPlayerName').textContent = r.name;
  words = (r.words || []).map((w) => ({ ...w }));
  textExpanded = false;
  $('tvSummary').classList.remove('expanded');
  showSummary(r);
  showText(r);
  showMarks(r);
  showProgress(0);
  markPlayingRow();
  clearInterval(progressTimer);
  // Обновляем ползунок, время и караоке 20 раз в секунду
  progressTimer = setInterval(() => { if (!audio.paused) showProgress(audio.currentTime * 1000); }, 50);
}

audio.addEventListener('ended', () => {
  // Дослушали — возвращаемся в начало и ставим значок «play»
  audio.currentTime = 0;
  showProgress(0);
  setGlyph($('btnPlay'), PLAY);
});
audio.addEventListener('error', () => {
  if (playing) toast('Не удалось воспроизвести файл');
});

function togglePlay() {
  if (!playing) return;
  if (audio.paused) {
    audio.playbackRate = SPEEDS[Prefs.speedIndex];
    audio.play().catch(() => toast('Не удалось воспроизвести файл'));
    setGlyph($('btnPlay'), PAUSE);
  } else {
    audio.pause();
    setGlyph($('btnPlay'), PLAY);
  }
}

function seekTo(ms) {
  if (!playing) return;
  try { audio.currentTime = ms / 1000; } catch (e) { /* ещё не загрузилось */ }
  showProgress(ms);
}

function stopPlayer() {
  clearInterval(progressTimer);
  audio.pause();
  audio.removeAttribute('src');
  audio.load();
  if (audioUrl) { URL.revokeObjectURL(audioUrl); audioUrl = null; }
  playing = null;
  words = [];
  $('player').hidden = true;
  markPlayingRow();
}

function showProgress(ms) {
  const total = durationOf();
  const ratio = total > 0 ? Math.min(1, ms / total) : 0;
  $('seekFill').style.width = (ratio * 100) + '%';
  $('seekThumb').style.left = (ratio * 100) + '%';
  $('tvPlayerTime').textContent = clock(ms) + ' / ' + clock(total);
  updateKaraoke(ms);
}

$('btnPlay').onclick = togglePlay;
setGlyph($('btnPlay'), PLAY);

// Ползунок: нажатие и перетаскивание
(function initSeek() {
  const seek = $('seek');
  let dragging = false;
  const at = (e) => {
    const rect = seek.getBoundingClientRect();
    const ratio = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width));
    seekTo(ratio * durationOf());
  };
  seek.addEventListener('pointerdown', (e) => { dragging = true; seek.setPointerCapture(e.pointerId); at(e); });
  seek.addEventListener('pointermove', (e) => { if (dragging) at(e); });
  seek.addEventListener('pointerup', () => { dragging = false; });
  seek.addEventListener('pointercancel', () => { dragging = false; });
})();

// Скорость: каждое нажатие — следующее значение по кругу
function showSpeed() {
  const s = SPEEDS[Prefs.speedIndex];
  $('btnSpeed').textContent = s + '×';
}
$('btnSpeed').onclick = () => {
  Prefs.speedIndex = (Prefs.speedIndex + 1) % SPEEDS.length;
  showSpeed();
  audio.playbackRate = SPEEDS[Prefs.speedIndex];
};
showSpeed();

// ---------- Метки ----------

function showMarks(r) {
  const box = $('marksList');
  const marks = r.marks || [];
  box.hidden = marks.length === 0;
  box.innerHTML = '';
  const total = r.durationMs || 1;
  $('seekTicks').innerHTML = marks.map((m) =>
    `<div class="tick" style="left:${Math.min(100, m * 100 / total)}%"></div>`).join('');
  for (const m of marks) {
    // Время — красным, рядом слова, которые звучат в этот момент
    const chip = document.createElement('button');
    chip.className = 'chip';
    chip.innerHTML = `<span class="t">${clock(m)}</span>${esc(wordsNear(m))}`;
    chip.onclick = () => seekTo(Math.max(0, m - 1000));   // на секунду раньше
    box.appendChild(chip);
  }
}

// Три слова, звучащие около момента ms
function wordsNear(ms) {
  if (!words.length) return '';
  const i = Math.max(0, indexAt(words, ms));
  return words.slice(i, i + 3).map((w) => w.w).join(' ') + '…';
}

// ---------- Краткое содержание ----------

function showSummary(r) {
  const panel = $('summaryPanel');
  // Блок показываем, только если есть что пересказывать
  panel.hidden = !r.transcript;
  const s = r.summary;
  const el = $('tvSummary');
  if (s && s.status === DONE) {
    // Заголовок жирным, под ним короткий пересказ
    el.innerHTML = (s.title ? `<b>${esc(s.title)}</b>\n` : '') + esc(s.summary);
    el.classList.remove('muted');
    $('btnSummaryRegen').textContent = 'Пересоздать';
    $('btnSummaryCopy').hidden = false;
    return;
  }
  el.textContent = s ? statusText(s) : 'Краткого содержания пока нет';
  el.classList.add('muted');
  el.classList.remove('expanded');
  $('btnSummaryRegen').textContent = s ? 'Пересоздать' : 'Сделать';
  $('btnSummaryCopy').hidden = true;
}

$('btnSummaryRegen').onclick = () => { if (playing) SummaryQueue.enqueue(playing.id); };
$('btnSummaryCopy').onclick = async () => {
  const s = playing && playing.summary;
  if (!s || s.status !== DONE) return;
  if (await copyText(s.title ? s.title + '\n\n' + s.summary : s.summary)) toast('Краткое содержание скопировано');
};
$('tvSummary').onclick = () => {
  const el = $('tvSummary');
  if (!el.classList.contains('muted')) el.classList.toggle('expanded');
};

// ---------- Текст записи и караоке ----------

function showText(r) {
  const panel = $('textPanel');
  const el = $('tvPlayerText');
  panel.hidden = !r.transcript;
  karaokeState = null;
  spokenUpTo = -1;
  currentWord = -1;
  if (!words.length) {
    // Нет времени слов — обычный текст
    el.className = 'player-text plain';
    el.textContent = r.transcript || '';
  } else {
    // Каждое слово — нажимаемая ссылка на свой момент записи
    const text = buildText(words);
    let html = '', pos = 0;
    words.forEach((w, i) => {
      html += esc(text.slice(pos, w.from)) + `<span class="w" data-i="${i}">${esc(text.slice(w.from, w.to))}</span>`;
      pos = w.to;
    });
    html += esc(text.slice(pos));
    el.className = 'player-text';
    el.innerHTML = html;
  }
  setTextExpanded(false);
}

$('tvPlayerText').addEventListener('click', (e) => {
  const span = e.target.closest('.w');
  if (span) seekTo(words[Number(span.dataset.i)].s);
});

/** Выделить слово, которое звучит в момент pos, и прокрутить к нему. */
function updateKaraoke(pos) {
  if (!words.length) return;
  const i = indexAt(words, pos);
  const speaking = i >= 0 && pos <= words[i].e + 150;
  const state = i * 2 + (speaking ? 1 : 0);
  if (state === karaokeState) return;
  karaokeState = state;
  const el = $('tvPlayerText');
  const spans = el.querySelectorAll('.w');
  // уже прозвучавший текст — тёмный
  if (i > spokenUpTo) for (let k = spokenUpTo + 1; k <= i; k++) spans[k].classList.add('spoken');
  else for (let k = i + 1; k <= spokenUpTo; k++) spans[k].classList.remove('spoken');
  spokenUpTo = i;
  if (currentWord >= 0 && spans[currentWord]) spans[currentWord].classList.remove('current');
  currentWord = speaking ? i : -1;
  if (currentWord >= 0) spans[currentWord].classList.add('current');
  // Держим строку с текущим словом в видимой части текста
  if (i < 0) { el.scrollTop = 0; return; }
  const lineHeight = parseFloat(getComputedStyle(el).lineHeight) || 24;
  const y = spans[i].offsetTop - (textExpanded ? lineHeight : 0);
  el.scrollTop = Math.max(0, y);
}

function setTextExpanded(expanded) {
  textExpanded = expanded;
  $('tvPlayerText').classList.toggle('expanded', expanded);
  $('btnTextExpand').textContent = expanded ? 'Свернуть' : 'Развернуть';
  karaokeState = null;   // после смены высоты прокрутим заново
  if (playing) updateKaraoke(audio.currentTime * 1000);
}

$('btnTextExpand').onclick = () => setTextExpanded(!textExpanded);
$('btnTextCopy').onclick = async () => {
  if (playing && await copyText(playing.transcript)) toast('Текст скопирован');
};
$('btnTextShare').onclick = async () => {
  if (!playing) return;
  if (navigator.share) {
    try { await navigator.share({ title: playing.name, text: playing.transcript }); } catch (e) { /* отменили */ }
  } else if (await copyText(playing.transcript)) {
    toast('Текст скопирован');
  }
};

// ---------- Действия ----------

async function askRename(r) {
  const name = await dialog({
    title: 'Новое имя',
    input: r.name,
    validate: (v) => (!v || /[\\/]/.test(v) || all.some((x) => x.id !== r.id && x.name === v))
      ? 'Такое имя не подходит или уже занято' : '',
  });
  if (!name || name === r.name) return;
  if (playing && playing.id === r.id) stopPlayer();
  await db.update(r.id, (x) => { x.name = name; });
  loadRecordings();
}

async function askDelete(r) {
  const ok = await dialog({
    title: 'Удалить запись?',
    message: r.name + '\n\nФайл будет удалён без возможности восстановления.',
    ok: 'Удалить',
  });
  if (!ok) return;
  if (playing && playing.id === r.id) stopPlayer();
  await db.delete(r.id);   // и текст, и слова, и метки — всё в одной записи
  loadRecordings();
}

async function shareRecording(r) {
  const file = new File([r.blob], r.name + '.' + extFor(r.mime), { type: r.mime });
  if (navigator.canShare && navigator.canShare({ files: [file] })) {
    try { await navigator.share({ files: [file], title: r.name }); } catch (e) { /* отменили */ }
    return;
  }
  // На компьютере «поделиться» файлом обычно нельзя — просто скачиваем
  const url = URL.createObjectURL(file);
  const a = document.createElement('a');
  a.href = url;
  a.download = file.name;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 10000);
}

// Очередь ИИ что-то обработала — обновляем список и блок «Кратко»
SummaryQueue.listener = () => { if (current === 'list') loadRecordings(); };

// =====================================================================
//  Настройки
// =====================================================================

/** Строка выбора с квадратным индикатором. */
function optionRow({ selected, t1, t2, t2error, disabled, onClick, action }) {
  const row = document.createElement('div');
  row.className = 'option' + (selected ? ' selected' : '');
  row.setAttribute('role', 'button');
  row.tabIndex = disabled ? -1 : 0;
  if (disabled) { row.style.opacity = '0.45'; row.style.cursor = 'default'; }
  row.innerHTML = `<span class="indicator"></span>
    <span class="texts"><div class="t1">${esc(t1)}</div>${t2 ? `<div class="meta t2${t2error ? ' error' : ''}">${esc(t2)}</div>` : ''}</span>`;
  if (action) {
    const b = document.createElement('button');
    b.className = 'text-btn action';
    b.textContent = action.label;
    b.onclick = (e) => { e.stopPropagation(); action.onClick(); };
    row.appendChild(b);
  }
  if (!disabled && onClick) {
    row.onclick = onClick;
    row.onkeydown = (e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); onClick(); } };
  }
  return row;
}

function fill(container, rows) {
  container.innerHTML = '';
  rows.forEach((r) => container.appendChild(r));
}

function renderSettings() {
  renderPresets();
  renderEngines();
  renderAsrRows();
  renderAi();
  renderThemes();
}

function renderPresets() {
  fill($('presetRows'), PRESETS.map((p, i) => optionRow({
    selected: Prefs.preset === i,
    t1: p.title,
    t2: describePreset(i),
    onClick: () => { Prefs.preset = i; renderPresets(); },
  })));
}

function renderEngines() {
  const web = webSpeechSupported();
  fill($('engineRows'), [
    optionRow({
      selected: Prefs.asrEngine === ENGINE_VOSK,
      t1: 'Vosk · без интернета',
      t2: 'как в Android-версии · модель скачивается один раз',
      onClick: () => { Prefs.asrEngine = ENGINE_VOSK; renderEngines(); renderAsrRows(); },
    }),
    optionRow({
      selected: Prefs.asrEngine === ENGINE_WEB,
      t1: 'Браузер · через интернет',
      t2: web ? 'встроенное распознавание Chrome / Safari / Edge' : 'этот браузер не поддерживает',
      disabled: !web,
      onClick: () => { Prefs.asrEngine = ENGINE_WEB; renderEngines(); renderAsrRows(); },
    }),
  ]);
}

function modelStatus(lang) {
  if (ModelStore.isDownloading(lang)) {
    return ModelStore.unpacking[lang] ? 'Распаковка…' : `Загрузка · ${ModelStore.progress[lang]}%`;
  }
  if (ModelStore.isInstalled(lang)) return 'Скачана · ' + fileSize(ModelStore.installedBytes(lang)).replace('kB', 'KB');
  if (ModelStore.failed[lang]) return 'Ошибка загрузки · повторите';
  return `Не скачана · ~${LANGS[lang].mb} МБ`;
}

function renderAsrRows() {
  const vosk = Prefs.asrEngine === ENGINE_VOSK;
  const rows = [optionRow({
    selected: Prefs.asrLang === ASR_OFF,
    t1: 'Выключено',
    onClick: () => { Prefs.asrLang = ASR_OFF; renderAsrRows(); },
  })];
  LANGS.forEach((l, lang) => {
    let action = null;
    if (vosk) {
      if (ModelStore.isDownloading(lang)) {
        action = { label: 'Отмена', onClick: () => ModelStore.cancel(lang) };
      } else if (ModelStore.isInstalled(lang)) {
        action = { label: 'Удалить', onClick: () => askDeleteModel(lang) };
      } else {
        action = { label: 'Скачать', onClick: () => ModelStore.download(lang) };
      }
    }
    rows.push(optionRow({
      selected: Prefs.asrLang === lang,
      t1: l.title,
      t2: vosk ? modelStatus(lang) : 'через браузер · ' + l.bcp,
      t2error: vosk && ModelStore.failed[lang] && !ModelStore.isDownloading(lang),
      onClick: () => { Prefs.asrLang = lang; renderAsrRows(); },
      action,
    }));
  });
  fill($('asrRows'), rows);
  $('asrNote').textContent = vosk
    ? 'Модели Vosk работают без интернета и хранятся в браузере на этом устройстве. Скачиваются один раз, дальше распознавание идёт офлайн.'
    : 'Звук отправляется на серверы Google (Chrome) или Apple (Safari), поэтому нужен интернет. Казахский поддерживается не везде — если текст не появляется, выберите Vosk.';
}

async function askDeleteModel(lang) {
  if (recorder.state !== 'idle' && activeLang === lang && activeEngine === ENGINE_VOSK) {
    toast('Сейчас идёт запись — удалите модель после остановки', true);
    return;
  }
  const ok = await dialog({
    title: 'Удалить модель?',
    message: 'Распознавание на этом языке перестанет работать, пока модель не будет скачана снова.',
    ok: 'Удалить',
  });
  if (ok) await ModelStore.delete(lang);
}

ModelStore.listener = () => {
  if (current === 'settings') renderAsrRows();
  if (current === '') renderTranscript();
};

// ---------- ИИ ----------

const etKey = $('etKey');
function renderAi() {
  etKey.value = Prefs.ownKey;
  etKey.placeholder = builtInKey() ? 'встроенный ключ' : 'API-ключ DeepSeek (sk-…)';
  proxyAvailable().then((p) => { if (p && !builtInKey()) etKey.placeholder = 'ключ на сервере сайта'; });
  setKeyStatus('', false);
  fill($('autoSummaryRow'), [optionRow({
    selected: Prefs.autoSummary,
    t1: 'Краткое содержание после записи',
    t2: 'Текст записи отправляется в DeepSeek',
    onClick: () => { Prefs.autoSummary = !Prefs.autoSummary; renderAi(); },
  })]);
}

function setKeyStatus(text, error) {
  const el = $('tvKeyStatus');
  el.textContent = text;
  el.classList.toggle('error', !!error);
}

etKey.addEventListener('change', () => {
  Prefs.ownKey = etKey.value;
  if (deepSeekKey()) SummaryQueue.process();   // ключ появился — разбираем очередь
});
$('btnKeyShow').onclick = () => {
  const show = etKey.type === 'password';
  etKey.type = show ? 'text' : 'password';
  $('btnKeyShow').textContent = show ? 'Скрыть' : 'Показать';
};
$('btnKeyCheck').onclick = async () => {
  Prefs.ownKey = etKey.value;
  const key = deepSeekKey();
  if (!key && !(await proxyAvailable())) { setKeyStatus('Введите ключ', true); return; }
  setKeyStatus('Проверяю…', false);
  try {
    await ping(key);
    setKeyStatus('Ключ работает', false);
    SummaryQueue.process();
  } catch (e) {
    if (e instanceof NetworkError) setKeyStatus(e.message === 'нет сети' ? 'Нет сети' : 'Ошибка: ' + e.message, true);
    else setKeyStatus('Ошибка: ' + e.message, true);
  }
};

// ---------- Оформление ----------

function renderThemes() {
  const titles = [[THEME_SYSTEM, 'Как в системе'], [THEME_LIGHT, 'Светлая'], [THEME_DARK, 'Тёмная']];
  fill($('themeRows'), titles.map(([t, title]) => optionRow({
    selected: Prefs.theme === t,
    t1: title,
    onClick: () => { Prefs.theme = t; renderThemes(); waveform.refreshColors(); },
  })));
}

window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', () => {
  applyTheme(Prefs.theme);
  waveform.refreshColors();
});

// =====================================================================
//  Запуск
// =====================================================================

applyTheme(Prefs.theme);
requestPersistence();
SummaryQueue.init();
SummaryQueue.process();
render();
route();

if ('serviceWorker' in navigator && location.protocol !== 'file:') {
  navigator.serviceWorker.register('sw.js').catch((e) => console.warn('SW', e));
}
