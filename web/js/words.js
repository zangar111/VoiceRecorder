// Слова с временем для «караоке» (аналог Word.java).
// Слово: { w: текст, s: начало мс, e: конец мс, end: true у последнего слова фразы }

/** Собрать текст из слов: заглавная буква и точка у каждой фразы. Заполняет from/to у слов. */
export function buildText(words) {
  let out = '';
  let phraseStart = true;
  for (const w of words) {
    if (out.length > 0) out += ' ';
    let t = w.w;
    if (phraseStart && t) t = t.charAt(0).toLocaleUpperCase() + t.slice(1);
    w.from = out.length;
    out += t;
    w.to = out.length;
    if (w.end) out += '.';
    phraseStart = !!w.end;
  }
  return out;
}

/** Индекс слова, которое звучит в момент ms (или последнего перед ним), -1 если ещё ни одного. */
export function indexAt(words, ms) {
  let lo = 0, hi = words.length - 1, found = -1;
  while (lo <= hi) {
    const mid = (lo + hi) >> 1;
    if (words[mid].s <= ms) { found = mid; lo = mid + 1; } else { hi = mid - 1; }
  }
  return found;
}

/** Фраза для общего текста: заглавная буква и точка в конце (Vosk отдаёт текст без них). */
export function phraseText(text) {
  text = text.trim().replace(/[.!?…]+$/u, '');
  if (!text) return '';
  return text.charAt(0).toLocaleUpperCase() + text.slice(1) + '.';
}
