// Прокси к DeepSeek для опубликованного сайта (Cloudflare Pages Function).
// Ключ лежит в секрете DEEPSEEK_API_KEY на Cloudflare и никогда не попадает в браузер.
// Пропускаем только запросы, которые делает само приложение (краткое содержание и проверка),
// чтобы чужие люди не превратили ключ в бесплатный чат-бот.

const MODEL = 'deepseek-flash';
const PROMPT_START = 'You summarize voice recordings.';
const MAX_TEXT = 30000;   // приложение само обрезает текст до 24 000 символов

function json(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' },
  });
}

/** Приложение спрашивает, настроен ли ключ на сервере. */
export function onRequestGet({ env }) {
  return json({ configured: !!env.DEEPSEEK_API_KEY });
}

export async function onRequestPost({ request, env }) {
  if (!env.DEEPSEEK_API_KEY) return json({ error: 'ключ не настроен' }, 503);
  if (Number(request.headers.get('Content-Length') || 0) > 200000) return json({ error: 'слишком большой запрос' }, 413);

  let body;
  try { body = await request.json(); } catch (e) { return json({ error: 'bad json' }, 400); }
  const msgs = Array.isArray(body.messages) ? body.messages : [];
  const valid = (m) => m && typeof m.content === 'string' && (m.role === 'system' || m.role === 'user');
  let out;

  if (msgs.length === 1 && valid(msgs[0]) && msgs[0].role === 'user' && msgs[0].content === 'ping') {
    // «Проверить ключ»
    out = { model: MODEL, max_tokens: 1, messages: [{ role: 'user', content: 'ping' }] };
  } else if (msgs.length === 2 && msgs.every(valid) && msgs[0].role === 'system'
      && msgs[0].content.startsWith(PROMPT_START) && msgs[1].role === 'user'
      && msgs[0].content.length + msgs[1].content.length <= MAX_TEXT) {
    // Краткое содержание
    out = {
      model: MODEL,
      temperature: 0.3,
      max_tokens: 800,
      response_format: { type: 'json_object' },
      messages: msgs.map((m) => ({ role: m.role, content: m.content })),
    };
  } else {
    return json({ error: 'запрос не разрешён' }, 400);
  }

  let resp;
  try {
    resp = await fetch('https://api.deepseek.com/chat/completions', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + env.DEEPSEEK_API_KEY },
      body: JSON.stringify(out),
    });
  } catch (e) {
    return json({ error: 'DeepSeek недоступен' }, 502);
  }
  return new Response(resp.body, {
    status: resp.status,
    headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' },
  });
}
