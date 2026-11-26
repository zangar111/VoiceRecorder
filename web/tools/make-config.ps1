# Создаёт web\config.local.js со «встроенным» ключом DeepSeek из local.properties
# (как BuildConfig.DEEPSEEK_API_KEY в Android-версии).
# ВНИМАНИЕ: этот файл только для запуска на своём компьютере. Не загружайте его в интернет и в git —
# любой, кто откроет сайт, сможет прочитать ключ.
$ErrorActionPreference = 'Stop'
$web = Split-Path -Parent $PSScriptRoot
$props = Join-Path (Split-Path -Parent $web) 'local.properties'
$line = Get-Content $props -Encoding UTF8 | Where-Object { $_ -match '^\s*DEEPSEEK_API_KEY\s*=' } | Select-Object -First 1
if (-not $line) { throw "В local.properties нет строки DEEPSEEK_API_KEY" }
$key = ($line -replace '^\s*DEEPSEEK_API_KEY\s*=\s*', '').Trim()
$json = $key | ConvertTo-Json
$text = "// Создано tools\make-config.ps1. Не публиковать!`nwindow.VR_CONFIG = { DEEPSEEK_API_KEY: $json };`n"
[System.IO.File]::WriteAllText((Join-Path $web 'config.local.js'), $text, (New-Object System.Text.UTF8Encoding $false))
Write-Host "Готово: web\config.local.js"
