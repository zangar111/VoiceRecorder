# Скачивает модели Vosk (те же, что в Android-версии) и упаковывает их в .tar.gz,
# как их ждёт vosk-browser. Результат — папка web\models. Запускать один раз.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # без полосы прогресса Invoke-WebRequest качает намного быстрее

$models = @('vosk-model-small-kz-0.42', 'vosk-model-small-ru-0.22', 'vosk-model-small-en-us-0.15')
$web = Split-Path -Parent $PSScriptRoot
$out = Join-Path $web 'models'
$tmp = Join-Path $env:TEMP 'vr-models'
New-Item -ItemType Directory -Force -Path $out, $tmp | Out-Null

foreach ($m in $models) {
    $target = Join-Path $out "$m.tar.gz"
    if (Test-Path $target) { Write-Host "$m - уже есть, пропускаю"; continue }
    $zip = Join-Path $tmp "$m.zip"
    $dir = Join-Path $tmp $m
    Write-Host "Скачиваю $m ..."
    Invoke-WebRequest -Uri "https://alphacephei.com/vosk/models/$m.zip" -OutFile $zip
    Write-Host "Распаковываю ..."
    if (Test-Path $dir) { Remove-Item -Recurse -Force $dir }
    Expand-Archive -Path $zip -DestinationPath $tmp -Force
    Write-Host "Упаковываю в $m.tar.gz ..."
    tar -czf $target -C $tmp $m
    if ($LASTEXITCODE -ne 0) { throw "tar завершился с ошибкой" }
    Remove-Item -Recurse -Force $dir, $zip
    Write-Host ("Готово: {0:N0} МБ" -f ((Get-Item $target).Length / 1MB))
}
Write-Host ""
Write-Host "Все модели лежат в $out"
