# Публикация веб-версии на Cloudflare Pages одной командой.
# Что делает:
#  1) собирает сайт во временной папке (без config.local.js и без инструментов);
#  2) режет модели Vosk на куски по 20 МБ — Cloudflare не принимает файлы больше 25 МБ;
#  3) входит в Cloudflare (первый раз откроется браузер — нажмите «Allow»);
#  4) кладёт ключ DeepSeek из local.properties в секрет на Cloudflare (в файлы сайта он не попадает);
#  5) выкладывает сайт. Адрес: https://<имя проекта>.pages.dev
$ErrorActionPreference = 'Stop'

$project = 'vr1-dictophone'   # можно поменять: станет адресом https://vr1-dictophone.pages.dev

$web = Split-Path -Parent $PSScriptRoot
if (-not (Get-Command npx -ErrorAction SilentlyContinue)) {
    Write-Host 'Нужен Node.js. Скачайте LTS-версию с https://nodejs.org, установите и запустите этот файл снова.'
    exit 1
}

# 1. Сборка
$out = Join-Path $env:TEMP 'vr1-deploy'
if (Test-Path $out) { Remove-Item -Recurse -Force $out }
$pub = Join-Path $out 'public'
New-Item -ItemType Directory -Force -Path $pub | Out-Null
foreach ($item in 'index.html', 'manifest.webmanifest', 'sw.js', 'css', 'js', 'icons', 'vendor') {
    Copy-Item -Recurse (Join-Path $web $item) $pub
}
Copy-Item -Recurse (Join-Path $web 'functions') $out

# 2. Модели кусками
$parts = Join-Path $pub 'models\parts'
New-Item -ItemType Directory -Force -Path $parts | Out-Null
$chunk = 20MB
$models = Get-ChildItem (Join-Path $web 'models') -Filter '*.tar.gz'
foreach ($m in $models) {
    $in = [System.IO.File]::OpenRead($m.FullName)
    $buf = New-Object byte[] $chunk
    $names = @()
    $i = 0
    while ($true) {
        $n = 0
        while ($n -lt $chunk) {
            $r = $in.Read($buf, $n, $chunk - $n)
            if ($r -le 0) { break }
            $n += $r
        }
        if ($n -le 0) { break }
        $pn = '{0}.{1:D3}' -f $m.Name, $i
        $fs = [System.IO.File]::Create((Join-Path $parts $pn))
        $fs.Write($buf, 0, $n)
        $fs.Close()
        $names += $pn
        $i++
        if ($n -lt $chunk) { break }
    }
    $in.Close()
    $json = '{"size":' + $m.Length + ',"parts":["' + ($names -join '","') + '"]}'
    [System.IO.File]::WriteAllText((Join-Path $parts ($m.Name + '.json')), $json)
    Write-Host ("Модель {0}: {1} кусков" -f $m.Name, $names.Count)
}
if (-not $models) { Write-Host 'Внимание: в web\models нет моделей — Vosk на сайте работать не будет. Запустите get-models.bat.' }

Push-Location $out
try {
    # 3. Вход в Cloudflare
    $who = (& npx --yes wrangler whoami | Out-String)
    if ($who -match 'not authenticated') {
        & npx --yes wrangler login
        if ($LASTEXITCODE -ne 0) { throw 'Не удалось войти в Cloudflare' }
    }

    # Проект создаём один раз (если уже есть — wrangler просто скажет об этом)
    $list = (& npx --yes wrangler pages project list | Out-String)
    if ($list -notmatch [regex]::Escape($project)) {
        & npx --yes wrangler pages project create $project --production-branch main
    }
    $global:LASTEXITCODE = 0

    # 4. Ключ DeepSeek — в секрет Cloudflare
    $props = Join-Path (Split-Path -Parent $web) 'local.properties'
    $line = $null
    if (Test-Path $props) {
        $line = Get-Content $props -Encoding UTF8 | Where-Object { $_ -match '^\s*DEEPSEEK_API_KEY\s*=' } | Select-Object -First 1
    }
    if ($line) {
        $key = ($line -replace '^\s*DEEPSEEK_API_KEY\s*=\s*', '').Trim()
        # Через JSON-файл, а не через «|»: PowerShell 5 при передаче по конвейеру портит значение,
        # и DeepSeek отвечает 401. Файл сразу удаляем.
        $tmpJson = Join-Path $env:TEMP ('vr1-secret-' + [guid]::NewGuid() + '.json')
        try {
            $secretJson = '{"DEEPSEEK_API_KEY":' + ($key | ConvertTo-Json) + '}'
            [System.IO.File]::WriteAllText($tmpJson, $secretJson, (New-Object System.Text.UTF8Encoding $false))
            & npx --yes wrangler pages secret bulk $tmpJson --project-name $project
            if ($LASTEXITCODE -ne 0) { throw 'Не удалось сохранить ключ DeepSeek на Cloudflare' }
        } finally {
            Remove-Item -Force $tmpJson -ErrorAction SilentlyContinue
        }
    } else {
        Write-Host 'В local.properties нет DEEPSEEK_API_KEY — краткое содержание на сайте работать не будет.'
    }

    # 5. Публикация
    & npx --yes wrangler pages deploy public --project-name $project --branch main --commit-dirty=true
    if ($LASTEXITCODE -ne 0) { throw 'Публикация не удалась' }
    Write-Host ''
    Write-Host "Готово! Сайт: https://$project.pages.dev"
} finally {
    Pop-Location
}
