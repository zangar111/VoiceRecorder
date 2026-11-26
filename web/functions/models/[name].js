// Модели Vosk на Cloudflare Pages.
// Pages принимает файлы не больше 25 МБ, а модели весят 40–60 МБ. Поэтому deploy-скрипт режет
// каждую модель на куски по 20 МБ (models/parts/…), а эта функция склеивает их обратно на лету —
// браузер получает один обычный файл models/<имя>.tar.gz, как при запуске на своём компьютере.

export async function onRequestGet({ params, env, request, waitUntil }) {
  const name = String(params.name || '');
  if (!/^vosk-model-[\w.-]+\.tar\.gz$/.test(name)) return new Response('Not found', { status: 404 });

  const base = new URL(request.url);
  const asset = (path) => env.ASSETS.fetch(new Request(new URL(path, base)));
  const list = await asset('/models/parts/' + name + '.json');
  if (!list.ok) return new Response('Not found', { status: 404 });
  const { parts, size } = await list.json();

  const { readable, writable } = new FixedLengthStream(size);
  const pump = (async () => {
    for (const p of parts) {
      const r = await asset('/models/parts/' + p);
      if (!r.ok || !r.body) throw new Error('part ' + p);
      await r.body.pipeTo(writable, { preventClose: true });
    }
    await writable.close();
  })().catch((e) => writable.abort(e));
  waitUntil(pump);

  return new Response(readable, {
    headers: {
      'Content-Type': 'application/gzip',
      'Content-Length': String(size),
      'Cache-Control': 'public, max-age=604800',
    },
  });
}
