// Запись звука (аналог RecorderService.java).
// Звук пишет MediaRecorder (AAC .m4a там, где браузер умеет, иначе Opus .webm),
// а параллельно Web Audio отдаёт кусочки звука для волны и для распознавания.

import { PRESETS, pickMime } from './prefs.js';

const MIN_DURATION_MS = 700;   // короче — считаем случайным нажатием и не сохраняем

function stamp(d = new Date()) {
  const two = (n) => String(n).padStart(2, '0');
  return `${d.getFullYear()}${two(d.getMonth() + 1)}${two(d.getDate())}_${two(d.getHours())}${two(d.getMinutes())}${two(d.getSeconds())}`;
}

export class Recorder {
  constructor() {
    this.state = 'idle';          // idle | recording | paused
    this.marks = [];
    this.peak = 0;
    this.lastPeak = 0;
    this.onInterrupted = null;    // браузер сам остановил микрофон (например, iPhone ушёл в фон)
  }

  /**
   * Начать запись. asr — движок распознавания или null.
   * Бросает исключение, если нет доступа к микрофону.
   */
  async start(presetIndex, asr) {
    const preset = PRESETS[presetIndex];
    const channels = asr ? 1 : preset.channels;
    this.stream = await navigator.mediaDevices.getUserMedia({
      audio: {
        channelCount: { ideal: channels },
        echoCancellation: false,
        noiseSuppression: !!asr,
        autoGainControl: true,
      },
      video: false,
    });

    this.mime = pickMime();
    const options = { audioBitsPerSecond: preset.bitrate };
    if (this.mime) options.mimeType = this.mime;
    try {
      this.mr = new MediaRecorder(this.stream, options);
    } catch (e) {
      this.mr = new MediaRecorder(this.stream);
    }
    this.chunks = [];
    this.mr.ondataavailable = (e) => { if (e.data && e.data.size) this.chunks.push(e.data); };

    // Web Audio: громкость для волны и звук для распознавателя
    const AC = window.AudioContext || window.webkitAudioContext;
    this.ctx = new AC();
    if (this.ctx.state === 'suspended') await this.ctx.resume();
    this.source = this.ctx.createMediaStreamSource(this.stream);
    this.proc = this.ctx.createScriptProcessor(2048, 1, 1);
    this.silent = this.ctx.createGain();
    this.silent.gain.value = 0;
    this.source.connect(this.proc);
    this.proc.connect(this.silent);
    this.silent.connect(this.ctx.destination);
    this.proc.onaudioprocess = (e) => {
      if (this.state !== 'recording') return;   // на паузе звук никуда не отдаём
      const data = e.inputBuffer.getChannelData(0);
      let max = 0;
      for (let i = 0; i < data.length; i++) {
        const v = data[i] < 0 ? -data[i] : data[i];
        if (v > max) max = v;
      }
      if (max > this.peak) this.peak = max;
      if (this.asr) this.asr.feed(new Float32Array(data));
    };

    // Микрофон отключился сам (звонок, уход в фон на iPhone и т.п.)
    for (const track of this.stream.getAudioTracks()) {
      track.onended = () => { if (this.state !== 'idle' && this.onInterrupted) this.onInterrupted(); };
    }

    this.id = 'rec_' + stamp();
    this.marks = [];
    this.accum = 0;
    this.segStart = performance.now();
    this.asr = asr;
    this.state = 'recording';
    this.mr.start(1000);
    if (asr) asr.start(this.ctx.sampleRate);
    this.requestWakeLock();
  }

  /** Сколько записано, мс (паузы не считаются). */
  elapsed() {
    if (this.state === 'idle') return this.finalMs || 0;
    return this.accum + (this.state === 'recording' ? performance.now() - this.segStart : 0);
  }

  /** Самый громкий сэмпл с прошлого вызова, 0..32767 — как MediaRecorder.getMaxAmplitude(). */
  takeAmplitude() {
    const p = this.peak > 0 ? this.peak : this.lastPeak * 0.6;
    this.lastPeak = p;
    this.peak = 0;
    return Math.round(Math.min(1, p) * 32767);
  }

  togglePause() {
    if (this.state === 'recording') {
      this.accum += performance.now() - this.segStart;
      this.state = 'paused';
      try { this.mr.pause(); } catch (e) { /* старые браузеры */ }
      if (this.asr) this.asr.pause();
    } else if (this.state === 'paused') {
      this.segStart = performance.now();
      this.state = 'recording';
      try { this.mr.resume(); } catch (e) { /* старые браузеры */ }
      if (this.asr) this.asr.resume();
    }
  }

  /** Поставить метку в текущем месте. false — слишком близко к прошлой (двойное нажатие). */
  addMark() {
    if (this.state === 'idle') return false;
    const ms = Math.round(this.elapsed());
    if (this.marks.length && ms - this.marks[this.marks.length - 1] < 500) return false;
    this.marks.push(ms);
    return true;
  }

  /**
   * Остановить и вернуть данные для сохранения или null, если запись слишком короткая.
   * onStopped вызывается сразу после остановки звука (ещё до конца распознавания).
   */
  async stop(onStopped) {
    if (this.state === 'idle') return null;
    const durationMs = Math.round(this.elapsed());
    this.finalMs = durationMs;
    const asr = this.asr;
    this.asr = null;
    this.state = 'idle';

    const stopped = new Promise((resolve) => {
      this.mr.onstop = () => resolve();
      setTimeout(resolve, 3000);
    });
    try { this.mr.stop(); } catch (e) { /* уже остановлен */ }
    await stopped;
    this.releaseAudio();
    if (onStopped) onStopped();

    // Распознавание дорабатываем после остановки — хвост фразы тоже попадёт в текст
    let text = '', words = [];
    if (asr) {
      try {
        const r = await asr.finish();
        text = r.text;
        words = r.words;
      } catch (e) { /* без текста */ }
    }

    if (durationMs < MIN_DURATION_MS || !this.chunks.length) return null;
    const type = (this.mr.mimeType || this.mime || 'audio/webm').split(';')[0];
    const blob = new Blob(this.chunks, { type });
    this.chunks = [];
    return {
      id: this.id,
      name: this.id,
      created: Date.now(),
      durationMs,
      size: blob.size,
      mime: type,
      blob,
      transcript: text,
      words,
      marks: this.marks.slice(),
      summary: null,
    };
  }

  releaseAudio() {
    try { this.proc.onaudioprocess = null; this.proc.disconnect(); } catch (e) { /* ничего */ }
    try { this.source.disconnect(); this.silent.disconnect(); } catch (e) { /* ничего */ }
    try { this.ctx.close(); } catch (e) { /* ничего */ }
    if (this.stream) this.stream.getTracks().forEach((t) => t.stop());
    this.releaseWakeLock();
  }

  // Экран не гаснет во время записи — на iPhone запись в фоне останавливается
  async requestWakeLock() {
    try {
      if ('wakeLock' in navigator) this.wakeLock = await navigator.wakeLock.request('screen');
    } catch (e) { /* не поддерживается или отказано */ }
  }

  releaseWakeLock() {
    if (this.wakeLock) { this.wakeLock.release().catch(() => {}); this.wakeLock = null; }
  }
}
