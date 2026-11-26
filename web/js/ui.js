// Рисованные элементы: круглые кнопки со значками (GlyphButton.java) и бегущая волна (WaveformView.java).

export const DOT = 'dot', STOP = 'stop', PAUSE = 'pause', PLAY = 'play', LIST = 'list', MARK = 'mark';

/** Значок круглой кнопки в виде SVG. size — диаметр в px, primary — главная кнопка с двойным кольцом. */
export function glyphSvg(glyph, size, primary) {
  const c = size / 2;
  const r = c - 2;
  const s = r * (primary ? 0.36 : 0.30);
  let ring;
  if (primary) {
    ring = `<circle cx="${c}" cy="${c}" r="${r - 1}" fill="none" stroke="var(--ink)" stroke-width="2"/>`
      + `<circle cx="${c}" cy="${c}" r="${r - 7}" fill="none" stroke="var(--hairline)" stroke-width="1"/>`;
  } else {
    ring = `<circle cx="${c}" cy="${c}" r="${r - 0.5}" fill="none" stroke="var(--hairline)" stroke-width="1"/>`;
  }
  let icon = '';
  switch (glyph) {
    case DOT:
      icon = `<circle cx="${c}" cy="${c}" r="${s}" fill="var(--signal)"/>`;
      break;
    case STOP: {
      const h = s * 0.78;
      icon = `<rect x="${c - h}" y="${c - h}" width="${2 * h}" height="${2 * h}" rx="2" fill="var(${primary ? '--signal' : '--ink'})"/>`;
      break;
    }
    case PAUSE: {
      const bw = s * 0.38, gap = s * 0.30, bh = s * 0.85;
      icon = `<rect x="${c - gap - bw}" y="${c - bh}" width="${bw}" height="${2 * bh}" fill="var(--ink)"/>`
        + `<rect x="${c + gap}" y="${c - bh}" width="${bw}" height="${2 * bh}" fill="var(--ink)"/>`;
      break;
    }
    case PLAY:
      icon = `<path d="M${c - s * 0.6} ${c - s * 0.9} L${c + s * 0.9} ${c} L${c - s * 0.6} ${c + s * 0.9}Z" fill="var(--ink)"/>`;
      break;
    case LIST:
      for (let i = -1; i <= 1; i++) {
        const y = c + i * s * 0.55;
        const right = i === 1 ? c + s * 0.3 : c + s * 0.8;   // строки разной длины, как список дорожек
        icon += `<line x1="${c - s * 0.8}" y1="${y}" x2="${right}" y2="${y}" stroke="var(--ink)" stroke-width="1.5" stroke-linecap="square"/>`;
      }
      break;
    case MARK: {
      const px = c - s * 0.55;   // флажок: древко и красный треугольный флаг
      icon = `<line x1="${px}" y1="${c - s}" x2="${px}" y2="${c + s}" stroke="var(--ink)" stroke-width="1.5"/>`
        + `<path d="M${px} ${c - s} L${px + s * 1.25} ${c - s * 0.55} L${px} ${c - s * 0.1}Z" fill="var(--signal)"/>`;
      break;
    }
  }
  return `<svg viewBox="0 0 ${size} ${size}" aria-hidden="true">${ring}${icon}</svg>`;
}

/** Поставить значок на кнопку (размер берётся из CSS-класса). */
export function setGlyph(button, glyph) {
  if (button.dataset.glyph === glyph) return;
  button.dataset.glyph = glyph;
  const primary = button.classList.contains('size-main');
  const size = primary ? 96 : button.classList.contains('size-player') ? 44 : 60;
  button.innerHTML = glyphSvg(glyph, size, primary);
}

// ---------------------------------------------------------------------

/** Бегущая волна уровня входа: новые столбики появляются справа и уезжают влево. */
export class Waveform {
  static SAMPLES_PER_SECOND = 20;   // экран записи присылает замер каждые 50 мс

  constructor(canvas) {
    this.canvas = canvas;
    this.levels = new Float32Array(600);   // кольцевой буфер уровней 0..1
    this.count = 0;
    this.active = false;
    this.marks = [];
    this.refreshColors();
    new ResizeObserver(() => this.resize()).observe(canvas);
  }

  refreshColors() {
    const css = getComputedStyle(document.documentElement);
    this.colors = {
      signal: css.getPropertyValue('--signal').trim(),
      idle: css.getPropertyValue('--wave-idle').trim(),
      line: css.getPropertyValue('--hairline').trim(),
    };
    this.draw();
  }

  resize() {
    const rect = this.canvas.getBoundingClientRect();
    const dpr = window.devicePixelRatio || 1;
    this.dp = dpr;
    this.canvas.width = Math.max(1, Math.round(rect.width * dpr));
    this.canvas.height = Math.max(1, Math.round(rect.height * dpr));
    this.draw();
  }

  /** amp — громкость 0..32767. Переводим в децибелы, чтобы тихий голос тоже был заметен. */
  addAmplitude(amp) {
    let level = 0;
    if (amp > 0) {
      const db = 20 * Math.log10(amp / 32767);
      level = Math.max(0, Math.min(1, (db + 50) / 50));   // -50 дБ и тише = 0, 0 дБ = 1
    }
    this.levels[this.count % this.levels.length] = level;
    this.count++;
    this.draw();
  }

  clear() {
    this.levels.fill(0);
    this.count = 0;
    this.marks = [];
    this.draw();
  }

  addMark() {
    this.marks.push(this.count);
    this.draw();
  }

  setActive(active) {
    this.active = active;
    this.draw();
  }

  draw() {
    const g = this.canvas.getContext('2d');
    const dp = this.dp || 1;
    const w = this.canvas.width, h = this.canvas.height;
    if (!g || w < 2) return;
    g.clearRect(0, 0, w, h);

    const rulerHeight = 14 * dp;
    const barWidth = 2 * dp, barGap = 2 * dp;
    const waveBottom = h - rulerHeight;
    const mid = waveBottom / 2;
    const maxHalf = mid - 6 * dp;
    const headX = w - 10 * dp;   // «головка» — откуда появляется волна
    const step = barWidth + barGap;
    const SPS = Waveform.SAMPLES_PER_SECOND;

    // Средняя линия и линия шкалы
    g.lineWidth = dp;
    g.strokeStyle = this.colors.line;
    g.beginPath();
    g.moveTo(0, mid); g.lineTo(w, mid);
    g.moveTo(0, waveBottom); g.lineTo(w, waveBottom);
    g.stroke();

    const visible = Math.min(Math.floor(headX / step), this.levels.length);
    g.lineCap = 'round';
    for (let i = 0; i < visible; i++) {
      const index = this.count - 1 - i;
      if (index < 0) break;
      const x = headX - i * step - barWidth / 2;
      // Левый край плавно растворяется
      g.globalAlpha = Math.min(1, (visible - i) / (visible * 0.2));
      const half = Math.max(dp, this.levels[index % this.levels.length] * maxHalf);
      g.strokeStyle = this.active ? this.colors.signal : this.colors.idle;
      g.lineWidth = barWidth;
      g.beginPath();
      g.moveTo(x, mid - half); g.lineTo(x, mid + half);
      g.stroke();

      // Деления шкалы: короткое каждую секунду, длинное каждые 5 секунд
      if (index % SPS === 0) {
        g.globalAlpha = 1;
        g.strokeStyle = this.colors.line;
        g.lineWidth = dp;
        const tick = index % (SPS * 5) === 0 ? 8 * dp : 4 * dp;
        g.beginPath();
        g.moveTo(x, waveBottom); g.lineTo(x, waveBottom + tick);
        g.stroke();
      }
    }
    g.globalAlpha = 1;
    g.lineCap = 'butt';

    // Метки: тонкая линия и маленький флажок сверху
    g.strokeStyle = this.colors.signal;
    g.fillStyle = this.colors.signal;
    g.lineWidth = dp;
    for (const m of this.marks) {
      const i = this.count - 1 - m;
      if (i < 0 || i >= visible) continue;
      const x = headX - i * step - barWidth / 2;
      g.beginPath(); g.moveTo(x, 0); g.lineTo(x, waveBottom); g.stroke();
      g.fillRect(x, 0, 6 * dp, 4 * dp);
    }

    // Тонкая красная линия «головки записи»
    if (this.active) {
      g.beginPath(); g.moveTo(headX, 0); g.lineTo(headX, waveBottom); g.stroke();
    }
  }
}

// ---------------------------------------------------------------------

let toastTimer = 0;
export function toast(text, long) {
  const el = document.getElementById('toast');
  el.textContent = text;
  el.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => el.classList.remove('show'), long ? 3500 : 2000);
}

export function esc(s) {
  return String(s).replace(/[&<>"']/g, (ch) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[ch]));
}

/** Всплывающее меню у кнопки. items: [{label, action}] */
export function popupMenu(anchor, items) {
  const overlay = document.createElement('div');
  overlay.className = 'overlay';
  const menu = document.createElement('div');
  menu.className = 'menu';
  for (const it of items) {
    const b = document.createElement('button');
    b.textContent = it.label;
    b.onclick = (e) => { e.stopPropagation(); close(); it.action(); };
    menu.appendChild(b);
  }
  function close() { overlay.remove(); menu.remove(); }
  overlay.onclick = close;
  document.body.appendChild(overlay);
  document.body.appendChild(menu);
  const a = anchor.getBoundingClientRect();
  const m = menu.getBoundingClientRect();
  let left = Math.min(a.right - m.width, window.innerWidth - m.width - 8);
  let top = a.bottom - 4;
  if (top + m.height > window.innerHeight - 8) top = Math.max(8, a.top - m.height + 4);
  menu.style.left = Math.max(8, left) + 'px';
  menu.style.top = top + 'px';
}

/**
 * Диалог. opts: {title, message, input, ok, cancel, validate(value) -> error|''}.
 * Возвращает Promise: значение поля / true при подтверждении, null при отмене.
 */
export function dialog(opts) {
  return new Promise((resolve) => {
    const overlay = document.createElement('div');
    overlay.className = 'overlay dim';
    const box = document.createElement('div');
    box.className = 'dialog';
    box.setAttribute('role', 'dialog');
    box.innerHTML = `<h2>${esc(opts.title)}</h2>`
      + (opts.message ? `<p>${esc(opts.message)}</p>` : '')
      + (opts.input !== undefined ? `<input type="text" spellcheck="false"><div class="error"></div>` : '')
      + `<div class="buttons"><button class="text-btn" data-a="cancel">${esc(opts.cancel || 'Отмена')}</button>`
      + `<button class="text-btn accent" data-a="ok">${esc(opts.ok || 'Готово')}</button></div>`;
    overlay.appendChild(box);
    document.body.appendChild(overlay);
    const input = box.querySelector('input');
    const error = box.querySelector('.error');
    function close(v) { overlay.remove(); document.removeEventListener('keydown', onKey); resolve(v); }
    function ok() {
      if (input) {
        const v = input.value.trim();
        const err = opts.validate ? opts.validate(v) : '';
        if (err) { error.textContent = err; return; }
        close(v);
      } else {
        close(true);
      }
    }
    function onKey(e) {
      if (e.key === 'Escape') close(null);
      if (e.key === 'Enter') ok();
    }
    document.addEventListener('keydown', onKey);
    box.querySelector('[data-a=cancel]').onclick = () => close(null);
    box.querySelector('[data-a=ok]').onclick = ok;
    overlay.onclick = (e) => { if (e.target === overlay) close(null); };
    if (input) {
      input.value = opts.input;
      setTimeout(() => { input.focus(); input.select(); }, 30);   // старое имя выделено — можно сразу печатать
    }
  });
}

export async function copyText(text) {
  try {
    await navigator.clipboard.writeText(text);
    return true;
  } catch (e) {
    // запасной путь для старых браузеров
    const ta = document.createElement('textarea');
    ta.value = text;
    ta.style.position = 'fixed';
    ta.style.opacity = '0';
    document.body.appendChild(ta);
    ta.select();
    let ok = false;
    try { ok = document.execCommand('copy'); } catch (e2) { ok = false; }
    ta.remove();
    return ok;
  }
}
