@echo off
chcp 65001 >nul
rem Local server: http://localhost:8080
cd /d "%~dp0.."
where py >nul 2>nul && (py -m http.server 8080 & goto :eof)
where python >nul 2>nul && (python -m http.server 8080 & goto :eof)
where npx >nul 2>nul && (npx --yes serve -l 8080 . & goto :eof)
echo Python or Node.js not found. Install Python from python.org
pause
